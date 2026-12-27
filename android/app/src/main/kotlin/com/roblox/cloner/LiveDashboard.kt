package com.roblox.cloner

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The clone owns its display. ReLife owns only the output texture and the authorized binding.
 * Session and Flutter operations run on the main thread. Launch requests arrive from the monitor. */
object LiveDashboard {
    private const val PREF_LIVE = "relife_live_mode"
    private const val KEY_LIVE_ENABLED = "live_enabled"
    private const val KEY_MUTED_PKGS = "muted_pkgs"
    private const val KEY_ECO_MODE = "eco_mode"
    private const val LIVE_VERSION = 3
    private const val SERVICE = "com.robloxcloner.runtime.LiveSessionService"
    private const val PERMISSION = "com.roblox.cloner.permission.LIVE_SESSION"
    private const val START = 1
    private const val TOUCH = 2
    private const val END = 3
    private const val READY = 10
    private const val ERROR = 11
    private const val STATUS = 12
    private const val CLOSED = 13
    private const val RESTORED = 14
    private const val NEED_ROOT_LAUNCH = 15

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    @Volatile private var engine: FlutterEngine? = null
    private var channel: MethodChannel? = null
    private var lowRam = false
    private val sessions = mutableMapOf<String, Session>()
    // A package being staggered must not look like a crashed clone to the monitor.
    // Per-batch identity also keeps a cancelled callback from reviving a later queue.
    private val pendingRestarts = ConcurrentHashMap<String, Any>()
    // Survive a display restart, but forget manual quality when the user stops the session.
    private val landscapeChoices = mutableMapOf<String, LiveDisplayMode>()
    private val blocked = ConcurrentHashMap.newKeySet<String>()
    private val legacy = linkedSetOf<String>()
    @Volatile private var scanning = false
    private var updating = false
    private val notices = mutableMapOf<String, String>()
    private val active = ConcurrentHashMap.newKeySet<String>()
    private val launchTimes = ConcurrentHashMap<String, Long>()
    private val muted = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var selected = false
    @Volatile private var ecoMode = false
    @Volatile private var generation = 0L
    private val multiDisplayConfigured = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var focusedPkg: String? = null
        private set
    @Volatile private var typingBarOpen = false
    private var message = ""
    private val cloneCert by lazy { app.assets.open("cloner_cert.der").use { it.readBytes() } }
    private val rootListener = object : RootDisplayClient.Listener {
        override fun onReady(pkg: String, displayId: Int) {
            sessions[pkg]?.onRootReady(displayId)
        }
        override fun onError(pkg: String, message: String) {
            sessions[pkg]?.onRootError(message)
        }
        override fun onClosed(pkg: String) {
            sessions[pkg]?.onRootClosed()
        }
        override fun onRotation(pkg: String, displayId: Int, rotation: Int) {
            sessions[pkg]?.onRootRotation(displayId, rotation)
        }
    }

    fun isPersistedEnabled(ctx: Context): Boolean = true

    fun enabled() = selected && LicenseManager.isLicensedInSession()
    fun hosting(pkg: String) = enabled() && active.contains(pkg)
    fun attached() = engine != null
    fun launchTime(pkg: String): Long = launchTimes[pkg] ?: 0L

    // Called from the main thread. Merely having the dashboard enabled is idle.
    fun hasWork(): Boolean = sessions.isNotEmpty() || pendingRestarts.isNotEmpty() || updating ||
        notices.values.any { it == "Restarting…" || it == "Relaunching…" }

    fun restartActiveSessions(): Set<String> {
        if (!enabled()) return emptySet()
        val delta = RobloxInspector.deltaPackages(app)
        val pkgs = active.filter { pkg ->
            pkg in delta && RobloxAccountChecker.getCached(pkg)?.state != RobloxAccountChecker.LoginState.LOGGED_OUT
        }.toSet()
        if (pkgs.isEmpty()) return emptySet()
        main.post {
            if (enabled()) restartMany(pkgs.toList())
        }
        return pkgs
    }

    fun stopSessionIfUnfocused(pkg: String) {
        if (!enabled()) return
        main.post {
            if (focusedPkg == pkg) return@post
            if (sessions.containsKey(pkg) || active.contains(pkg) || notices.containsKey(pkg)) {
                stopOne(pkg)
            }
        }
    }

    fun attach(ctx: Context, flutter: FlutterEngine, hostVisible: () -> Boolean) {
        engine?.let { detach(it) }
        app = ctx.applicationContext
        engine = flutter
        // Sample hardware once. Transient free-memory fluctuations must not
        // switch buffer sizes during gameplay.
        lowRam = runCatching {
            val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            LiveDisplayMode.lowRamDevice(manager.isLowRamDevice, info.totalMem)
        }.getOrDefault(false)
        val livePrefs = app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE)
        muted.clear()
        muted.addAll(livePrefs.getStringSet(KEY_MUTED_PKGS, emptySet()).orEmpty())
        ecoMode = livePrefs.getBoolean(KEY_ECO_MODE, false)
        RootDisplayClient.setListener(rootListener)
        channel = MethodChannel(flutter.dartExecutor.binaryMessenger, "com.roblox.cloner/live").also {
            // Live Dashboard is the default mode for all licensed users (Floating mode removed).
            if (!selected && LicenseManager.isLicensedInSession()) {
                main.post { if (!selected && LicenseManager.isLicensedInSession()) enable() }
            }
            it.setMethodCallHandler { call, result ->
                if (!LicenseManager.isLicensedInSession()) {
                    if (selected) disable(false)
                    when (call.method) {
                        "touch", "autoTap", "sendKey", "typing", "focus" -> result.success(null)
                        "sendText" -> result.success("unavailable")
                        else -> result.success(snapshot())
                    }
                    return@setMethodCallHandler
                }
                when (call.method) {
                    "state" -> {
                        if (!selected && LicenseManager.isLicensedInSession()) {
                            enable()
                        }
                        result.success(snapshot())
                    }
                    "upgrade" -> {
                        upgrade(call.argument<List<String>>("packages").orEmpty())
                        result.success(null)
                    }
                    "refresh" -> {
                        if (blocked.isNotEmpty()) scan(generation)
                        result.success(null)
                    }
                    "mode" -> {
                        if (call.argument<Boolean>("enabled") == true) enable() else disable(true)
                        result.success(snapshot())
                    }
                    "webPreview" -> {
                        LiveRelayStreamer.setWebPreview(enabled() && call.argument<Boolean>("enabled") == true)
                        result.success(snapshot())
                    }
                    "touch" -> {
                        if (enabled()) {
                            val pkg = call.argument<String>("pkg")
                            if (pkg != null && pkg == focusedPkg) sessions[pkg]?.touch(call.arguments as? Map<*, *>)
                        }
                        result.success(null)
                    }
                    "autoTap" -> {
                        val pkg = call.argument<String>("pkg")
                        val expanded = call.argument<Boolean>("expanded")
                        if (pkg != null && expanded != null && enabled() && hostVisible() &&
                            !updating && !typingBarOpen && focusedPkg == (if (expanded) pkg else null) &&
                            RobloxInspector.isNormalClone(pkg)) {
                            sessions[pkg]?.autoTap(call.arguments as? Map<*, *>)
                        }
                        result.success(null)
                    }
                    "restart" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        if (enabled() && pkg.isNotBlank()) restartOne(pkg)
                        result.success(null)
                    }
                    "stop" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        if (enabled() && pkg.isNotBlank()) stopOne(pkg)
                        result.success(null)
                    }
                    "restartAll" -> {
                        val pkgs = call.argument<List<String>>("packages").orEmpty()
                        if (enabled()) restartMany(pkgs)
                        result.success(null)
                    }
                    "stopAll" -> {
                        val pkgs = call.argument<List<String>>("packages").orEmpty()
                        if (enabled()) stopMany(pkgs)
                        result.success(null)
                    }
                    "mute" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val mute = call.argument<Boolean>("muted") == true
                        if (enabled() && pkg.isNotBlank()) setMutedMany(listOf(pkg), mute)
                        result.success(null)
                    }
                    "muteAll" -> {
                        val pkgs = call.argument<List<String>>("packages").orEmpty()
                        val mute = call.argument<Boolean>("muted") == true
                        if (enabled()) setMutedMany(pkgs, mute)
                        result.success(null)
                    }
                    "resize" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val w = (call.argument<Number>("width"))?.toInt() ?: 0
                        val h = (call.argument<Number>("height"))?.toInt() ?: 0
                        val dpi = (call.argument<Number>("dpi"))?.toInt() ?: LiveDisplayMode.HOME.dpi
                        if (enabled() && pkg.isNotBlank()) {
                            if (w == 0 && h == 0 && dpi == 0) sessions[pkg]?.followApp()
                            else if (LiveDisplayMode.validResize(w, h, dpi)) sessions[pkg]?.resizeDisplay(w, h, dpi)
                        }
                        result.success(null)
                    }
                    "sendText" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val text = call.argument<String>("text").orEmpty()
                        val enter = call.argument<Boolean>("enter") == true
                        val queued = acceptsInput(pkg) && RootDisplayClient.sendText(pkg, text, enter) { status ->
                            result.success(status)
                        }
                        if (!queued) result.success("unavailable")
                    }
                    "sendKey" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val code = (call.argument<Number>("keyCode"))?.toInt() ?: 0
                        if (acceptsInput(pkg) && code > 0) RootDisplayClient.sendKey(pkg, code)
                        result.success(null)
                    }
                    "focus" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val nextFocus = if (enabled() && pkg.isNotBlank()) pkg else null
                        val prevFocus = focusedPkg
                        if (prevFocus != nextFocus) {
                            typingBarOpen = false
                            if (prevFocus != null) RootDisplayClient.cancelInput(prevFocus)
                        }
                        focusedPkg = nextFocus
                        if (ecoMode && enabled()) {
                            if (prevFocus != null && prevFocus != nextFocus) {
                                sessions[prevFocus]?.enterEco()
                            }
                            if (nextFocus != null) {
                                sessions[nextFocus]?.exitEco()
                            }
                        }
                        result.success(null)
                    }
                    "typing" -> {
                        typingBarOpen = focusedPkg != null && call.argument<Boolean>("open") == true
                        result.success(null)
                    }
                    "eco" -> {
                        val enableEco = call.argument<Boolean>("enabled") == true
                        setEcoMode(enableEco)
                        result.success(snapshot())
                    }
                    else -> result.notImplemented()
                }
            }
        }
    }

    fun detach(flutter: FlutterEngine) {
        if (engine !== flutter) return
        RootDisplayClient.setListener(null)
        channel?.setMethodCallHandler(null)
        channel = null
        if (selected) disable(false)
        engine = null
    }

    fun revoke() {
        if (selected) main.post { if (selected && !LicenseManager.isLicensedInSession()) disable(false) }
    }

    fun ensureMultiDisplayEnvironmentAsync() {
        if (!RobloxInspector.isRootAvailable()) return
        if (!multiDisplayConfigured.compareAndSet(false, true)) return
        worker.execute {
            runCatching { DeviceOptimizer.enableMultiDisplaySupport() }
        }
    }

    private fun ensureMultiDisplayEnvironmentSync() {
        if (!RobloxInspector.isRootAvailable()) return
        if (!multiDisplayConfigured.compareAndSet(false, true)) return
        runCatching { DeviceOptimizer.enableMultiDisplaySupport() }
    }

    private fun cloneUnthrottlePrefix(safePkg: String): String =
        "appops set '$safePkg' RUN_IN_BACKGROUND allow >/dev/null 2>&1; " +
            "appops set '$safePkg' RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; " +
            "dumpsys deviceidle whitelist +'$safePkg' >/dev/null 2>&1; " +
            "am set-inactive '$safePkg' false >/dev/null 2>&1; " +
            "am set-standby-bucket '$safePkg' active >/dev/null 2>&1; "

    private fun enable() {
        if (selected || !LicenseManager.isLicensedInSession()) return
        if (Build.VERSION.SDK_INT < 28 ||
            (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS) &&
                !RobloxInspector.isRootAvailable())) {
            message = "This phone cannot host private game displays (requires Android 9+ or root)."
            publish()
            return
        }
        val version = ++generation
        message = ""
        selected = true
        ensureMultiDisplayEnvironmentAsync()
        app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).edit().putBoolean(KEY_LIVE_ENABLED, true).apply()
        RejoinerEngine.liveModeChanged(app, true)
        scan(version)
    }

    private data class Support(val uid: Int? = null, val reason: String = "", val legacy: Boolean = false)

    @Suppress("DEPRECATION")
    private fun support(ctx: Context, pkg: String): Support {
        if (Build.VERSION.SDK_INT < 28) return Support(reason = "Requires Android 9 or later.")
        return runCatching {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            val meta = info.metaData
            if (meta == null || !meta.containsKey("com.robloxcloner.slot_number"))
                return Support(reason = "Not a ReLife clone.")
            if (meta.getInt("com.robloxcloner.slot_number") !in 1..LicenseManager.getMaxClonesAllowed())
                return Support(reason = "Outside your clone limit.")
            if (!pm.hasSigningCertificate(pkg, cloneCert, PackageManager.CERT_INPUT_RAW_X509))
                return Support(reason = "Different clone signature. Re-clone via ReLife.")
            if (meta.getBoolean("com.robloxcloner.floating", false) ||
                meta.getInt("com.robloxcloner.live_version", 0) < LIVE_VERSION)
                return Support(reason = "Old floating clone — tap Update to switch to normal mode.", legacy = true)
            if (RobloxInspector.isRootAvailable()) Support(uid = info.uid)
            else Support(reason = "Grant root (su) for Live Dashboard.")
        }.getOrElse { Support(reason = "Could not verify this clone.") }
    }

    private fun record(pkg: String, status: Support) {
        if (status.uid == null) {
            blocked.add(pkg)
            notices[pkg] = status.reason
        } else if (blocked.remove(pkg)) {
            notices.remove(pkg)
        }
        if (status.legacy) legacy.add(pkg) else legacy.remove(pkg)
    }

    // A clone launched from the phone may already be in a fullscreen game.
    // Checking compatibility must never move it onto a private display.
    private fun scan(version: Long) {
        if (scanning || updating || !enabled()) return
        scanning = true
        publish()
        worker.execute {
            val rows = runCatching {
                RobloxInspector.listInstalledClones(app).associate { row ->
                    val pkg = row["pkg"].toString()
                    pkg to support(app, pkg)
                }
            }
            main.post {
                if (version != generation || !enabled()) return@post
                scanning = false
                rows.onFailure { message = "Unable to check clones. Reopen Live Dashboard to retry." }
                rows.onSuccess { installed ->
                    for (stale in blocked - installed.keys) {
                        blocked.remove(stale)
                        notices.remove(stale)
                        legacy.remove(stale)
                    }
                    for ((pkg, status) in installed) {
                        if (active.contains(pkg) || pendingRestarts.containsKey(pkg)) continue
                        record(pkg, status)
                    }
                    if (legacy.isEmpty()) message = ""
                }
                publish()
            }
        }
    }

    // Keep old clones off the phone display while the owner is setting up live mode.
    fun waiting(pkg: String) = enabled() && !active.contains(pkg) &&
        (scanning || blocked.contains(pkg) || pendingRestarts.containsKey(pkg))

    private fun upgrade(requested: List<String>) {
        if (updating || scanning || !enabled()) return
        val targets = requested.distinct().filter { it in legacy }
        if (targets.isEmpty()) return
        val version = generation
        updating = true
        message = "Preparing live updates…"
        publish()
        worker.execute {
            fun current() = enabled() && generation == version
            var completed = 0
            var pending = false
            var failure = ""
            for ((index, pkg) in targets.withIndex()) {
                if (!current()) break
                main.post {
                    if (current()) {
                        message = "Updating clone ${index + 1} of ${targets.size}…"
                        publish()
                    }
                }
                val result = runCatching {
                    val before = support(app, pkg)
                    if (before.legacy) {
                        pending = !ApkClonerEngine.upgradeLiveClone(app, pkg, ::current)
                    }
                    if (!pending) {
                        var status = support(app, pkg)
                        for (attempt in 1..10) {
                            if (status.uid != null || !current()) break
                            Thread.sleep(250)
                            status = support(app, pkg)
                        }
                        check(status.uid != null) { "Recheck the installed clone." }
                    }
                }
                if (pending) break
                val error = result.exceptionOrNull()
                if (error == null) completed++ else failure = error.message?.take(100) ?: "Update failed."
                val status = support(app, pkg)
                main.post {
                    if (!current()) return@post
                    record(pkg, status)
                    if (error != null && status.legacy) notices[pkg] = "Retry update"
                    publish()
                }
                if (error != null && failure.contains("storage", ignoreCase = true)) break
            }
            main.post {
                if (!current()) return@post
                updating = false
                message = when {
                    pending -> "Confirm the Android update. Return here for the next clone."
                    failure.isNotBlank() -> "Updated $completed of ${targets.size}. $failure"
                    else -> "Live update complete. Tap a card to open it."
                }
                publish()
            }
        }
    }

    private fun disable(restore: Boolean) {
        generation++
        val wasLive = selected
        LiveRelayStreamer.setWebPreview(false)
        selected = false
        focusedPkg = null
        typingBarOpen = false
        if (restore) {
            app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).edit().putBoolean(KEY_LIVE_ENABLED, false).apply()
        }
        active.clear()
        launchTimes.clear()
        pendingRestarts.clear()
        blocked.clear()
        legacy.clear()
        scanning = false
        updating = false
        notices.clear()
        message = ""
        val previous = sessions.values.toList()
        sessions.clear()
        landscapeChoices.clear()
        publish()
        previous.forEach { it.close(restore) }
        if (previous.any { it.rootMode } || RootDisplayClient.isConnected()) {
            RootDisplayClient.stopAll()
        }
        if (wasLive) RejoinerEngine.liveModeChanged(app, false)
    }

    /** Only delegate to floating launches outside live mode. A missing runtime needs owner action. */
    fun launch(ctx: Context, pkg: String, uri: String): Boolean? {
        val version = generation
        if (!enabled()) return null
        val status = support(ctx, pkg)
        val uid = status.uid
        if (uid == null) {
            main.post {
                if (enabled() && generation == version) {
                    record(pkg, status)
                    publish()
                }
            }
            return false
        }
        // loadConfig may need the backup vault, so read it on the launch worker.
        val optimized = RejoinerEngine.loadConfig(ctx).fpsOptimization
        main.post {
            if (version == generation && enabled()) open(pkg, uid, uri, optimized)
        }
        return true
    }

    // Cleanly tears down a stale/black/crashed VirtualDisplay session, stops the clone, and opens a fresh display.
    fun relaunchFresh(ctx: Context, pkg: String, uri: String): Boolean? {
        val version = generation
        if (!enabled()) return null
        val status = support(ctx, pkg)
        val uid = status.uid
        if (uid == null) {
            main.post {
                if (enabled() && generation == version) {
                    record(pkg, status)
                    publish()
                }
            }
            return false
        }
        main.post {
            if (version != generation || !enabled()) return@post
            val token = Any()
            pendingRestarts[pkg] = token
            val prev = sessions.remove(pkg)
            active.remove(pkg)
            notices[pkg] = "Relaunching…"
            prev?.close(false)
            publish()
            worker.execute {
                RobloxInspector.stopPackage(pkg)
                runCatching { Thread.sleep(450) }
                val optimized = RejoinerEngine.loadConfig(app).fpsOptimization
                main.post {
                    val stillMine = pendingRestarts.remove(pkg, token)
                    if (stillMine && version == generation && enabled() && notices[pkg] == "Relaunching…") {
                        notices.remove(pkg)
                        open(pkg, uid, uri, optimized)
                    }
                }
            }
        }
        return true
    }

    fun dispatchHardwareKey(event: android.view.KeyEvent): Boolean {
        if (typingBarOpen) return false
        val pkg = focusedPkg ?: return false
        if (!acceptsInput(pkg)) return false
        val code = event.keyCode
        // Never swallow Android system navigation/volume/power keys
        if (code == android.view.KeyEvent.KEYCODE_BACK ||
            code == android.view.KeyEvent.KEYCODE_HOME ||
            code == android.view.KeyEvent.KEYCODE_APP_SWITCH ||
            code == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
            code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN ||
            code == android.view.KeyEvent.KEYCODE_VOLUME_MUTE ||
            code == android.view.KeyEvent.KEYCODE_POWER
        ) return false
        if (event.action == android.view.KeyEvent.ACTION_MULTIPLE) {
            val chars = event.characters
            if (!chars.isNullOrEmpty()) {
                return RootDisplayClient.sendText(pkg, chars, false)
            }
            return false
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN || event.action == android.view.KeyEvent.ACTION_UP) {
            return RootDisplayClient.sendKey(pkg, code, event.metaState, event.action)
        }
        return false
    }

    private fun acceptsInput(pkg: String): Boolean =
        enabled() && focusedPkg == pkg && sessions[pkg]?.ready == true &&
            (RootDisplayClient.displayIds[pkg] ?: -1) > 0

    private fun setMutedMany(requested: List<String>, mute: Boolean) {
        val targets = requested.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (targets.isEmpty()) return
        if (mute) muted.addAll(targets) else muted.removeAll(targets.toSet())
        app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_MUTED_PKGS, muted.toSet()).apply()
        publish()
        worker.execute {
            if (!RobloxInspector.isRootAvailable()) return@execute
            val opMode = if (mute) "ignore" else "allow"
            val cmd = targets.joinToString("; ") { p ->
                val safe = p.replace("'", "")
                "appops set '$safe' PLAY_AUDIO $opMode >/dev/null 2>&1; cmd appops set '$safe' PLAY_AUDIO $opMode >/dev/null 2>&1"
            }
            RobloxInspector.execRoot(cmd, timeoutSec = 8L)
        }
    }

    private fun stopOne(pkg: String) {
        pendingRestarts.remove(pkg)
        val prev = sessions.remove(pkg)
        landscapeChoices.remove(pkg)
        active.remove(pkg)
        notices.remove(pkg)
        publish()
        prev?.close(false)
        worker.execute {
            RobloxInspector.stopPackage(pkg)
        }
    }

    private fun stopMany(requested: List<String>) {
        val targets = (requested.ifEmpty {
            sessions.keys + notices.filterValues { it == "Restarting…" }.keys
        }).distinct()
        for (pkg in targets) {
            pendingRestarts.remove(pkg)
            val prev = sessions.remove(pkg)
            landscapeChoices.remove(pkg)
            active.remove(pkg)
            notices.remove(pkg)
            prev?.close(false)
        }
        publish()
        worker.execute {
            for (pkg in targets) {
                RobloxInspector.stopPackage(pkg)
            }
        }
    }

    /**
     * Synchronously closes all active Live Dashboard VirtualDisplay sessions so a manual
     * Rejoiner Start can close every running clone instance and rejoin all slots fresh.
     */
    fun stopAllSessionsForFreshStart(): List<String> {
        if (!enabled()) return emptyList()
        val closed = mutableListOf<String>()
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                focusedPkg = null
                typingBarOpen = false
                val targets = (sessions.keys + notices.keys + active).distinct()
                pendingRestarts.clear()
                launchTimes.clear()
                closed.addAll(targets)
                var hadRoot = false
                for (pkg in targets) {
                    val prev = sessions.remove(pkg)
                    if (prev?.rootMode == true) hadRoot = true
                    landscapeChoices.remove(pkg)
                    active.remove(pkg)
                    notices.remove(pkg)
                    prev?.close(false)
                }
                if (hadRoot || RootDisplayClient.isConnected()) {
                    RootDisplayClient.stopAll()
                }
                publish()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(2L, java.util.concurrent.TimeUnit.SECONDS) }
        return closed
    }

    private fun restartOne(pkg: String) {
        if (pendingRestarts.containsKey(pkg)) return
        val version = generation
        val prev = sessions.remove(pkg)
        val savedUri = prev?.uri.orEmpty()
        active.remove(pkg)
        notices[pkg] = "Restarting…"
        publish()
        prev?.close(false)
        worker.execute {
            RobloxInspector.stopPackage(pkg)
            runCatching { Thread.sleep(350) }
            val status = support(app, pkg)
            val uid = status.uid
            val optimized = RejoinerEngine.loadConfig(app).fpsOptimization
            main.post {
                if (version != generation || !enabled() || notices[pkg] != "Restarting…") return@post
                if (uid == null) {
                    record(pkg, status)
                    publish()
                } else {
                    notices.remove(pkg)
                    open(pkg, uid, savedUri, optimized)
                }
            }
        }
    }

    private fun restartMany(requested: List<String>) {
        val version = generation
        val batch = Any()
        val targets = (requested.ifEmpty { sessions.keys.toList() }).distinct()
            .filter { pendingRestarts.putIfAbsent(it, batch) == null }
        if (targets.isEmpty()) return
        val useStagger = lowRam
        val savedUris = mutableMapOf<String, String>()
        for (pkg in targets) {
            val prev = sessions.remove(pkg)
            savedUris[pkg] = prev?.uri.orEmpty()
            active.remove(pkg)
            notices[pkg] = "Restarting…"
            prev?.close(false)
        }
        publish()
        worker.execute {
            for (pkg in targets) {
                if (version != generation || !enabled()) return@execute
                if (pendingRestarts[pkg] === batch) RobloxInspector.stopPackage(pkg)
            }
            val config = RejoinerEngine.loadConfig(app)
            val optimized = config.fpsOptimization
            val gapMs = LiveDisplayMode.restartDelayMs(useStagger, config.staggerDelaySec)
            // The same worker opens surfaces and launches activities. Sleeping in a
            // loop here used to queue all the expensive starts behind the last delay.
            fun restartNext(startIndex: Int) {
                if (version != generation || !enabled()) return
                val index = (startIndex until targets.size)
                    .firstOrNull { pendingRestarts[targets[it]] === batch } ?: return
                val pkg = targets[index]
                worker.execute {
                    val status = support(app, pkg)
                    main.post {
                        if (version != generation || !enabled()) return@post
                        var delayMs = 0L
                        if (pendingRestarts.remove(pkg, batch) && notices[pkg] == "Restarting…") {
                            val uid = status.uid
                            if (uid == null) {
                                record(pkg, status)
                                publish()
                            } else {
                                notices.remove(pkg)
                                open(pkg, uid, savedUris[pkg].orEmpty(), optimized)
                                delayMs = gapMs
                            }
                        }
                        if (index + 1 < targets.size) {
                            main.postDelayed({ restartNext(index + 1) }, delayMs)
                        }
                    }
                }
            }
            main.postDelayed({ restartNext(0) }, 450L)
        }
    }

    private fun isHeadlessClone(pkg: String): Boolean = pkg.startsWith("com.roblox.live") || runCatching {
        app.packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            .metaData?.getBoolean("com.robloxcloner.headless", false) == true
    }.getOrDefault(false)

    private fun resolveEntryComponent(pkg: String, uri: String): String {
        val pm = app.packageManager
        if (uri.isNotBlank()) {
            runCatching {
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg)
                pm.resolveActivity(view, 0)?.activityInfo?.let {
                    return "${it.packageName}/${it.name}"
                }
            }
            return "$pkg/com.roblox.client.ActivityProtocolLaunch"
        }
        runCatching {
            pm.getLaunchIntentForPackage(pkg)?.component?.let {
                return it.flattenToShortString()
            }
        }
        runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_DEFAULT).setPackage(pkg)
            pm.queryIntentActivities(mainIntent, 0).firstOrNull()?.activityInfo?.let {
                return "${it.packageName}/${it.name}"
            }
        }
        for (cls in listOf("com.roblox.client.startup.ActivitySplash", "com.roblox.client.ActivityNativeMain")) {
            runCatching {
                pm.getActivityInfo(ComponentName(pkg, cls), 0)
                return "$pkg/$cls"
            }
        }
        runCatching {
            val acts = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities.orEmpty()
            val match = acts.firstOrNull {
                it.name.contains("ActivitySplash", true) || it.name.contains("ActivityNativeMain", true)
            } ?: acts.firstOrNull { it.exported }
            if (match != null) return "$pkg/${match.name}"
        }
        return ""
    }

    private fun open(pkg: String, uid: Int, uri: String, optimized: Boolean) {
        if (pendingRestarts.containsKey(pkg)) return
        val renderer = engine?.renderer ?: return
        val existing = sessions[pkg]
        if (existing != null) {
            existing.optimized = optimized
            if (uri.isNotBlank()) existing.startGame(uri)
            return
        }
        val useRoot = RobloxInspector.isRootAvailable()
        if (!useRoot) {
            fallback(pkg, uri, "Grant root (su) for Live Dashboard.")
            return
        }
        val texture = runCatching {
            renderer.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
        }.getOrNull()
        if (texture == null) {
            fallback(pkg, uri, "Preview unavailable.")
            return
        }
        val session = Session(
            pkg, uid, texture, uri,
            rootMode = useRoot,
            optimized = optimized,
            isEco = ecoMode && focusedPkg != pkg
        )
        sessions[pkg] = session
        launchTimes[pkg] = System.currentTimeMillis()
        active.add(pkg)
        blocked.remove(pkg)
        legacy.remove(pkg)
        notices.remove(pkg)
        publish()
        if (useRoot) session.startRoot(true) else session.bind(true)
    }

    private fun fallback(pkg: String, uri: String, reason: String) {
        // In Live Dashboard mode, NEVER silently pop a floating window onto the phone screen!
        // Keep the real error visible on the card, and do NOT mark blocked so the user can tap to retry.
        notices[pkg] = reason.ifBlank { "Live display failed." }
        publish()
    }

    private fun setEcoMode(enable: Boolean) {
        ecoMode = enable
        app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ECO_MODE, enable).apply()
        sessions.forEach { (pkg, s) ->
            if (enable) {
                if (pkg != focusedPkg) s.enterEco()
            } else {
                s.exitEco()
            }
        }
        publish()
    }

    private fun snapshot(): Map<String, Any> {
        if (!LicenseManager.isLicensedInSession()) return mapOf("enabled" to false)
        val feeds = mutableMapOf<String, Map<String, Any>>()
        notices.forEach { (pkg, detail) -> feeds[pkg] = mapOf("message" to detail,
            "restarting" to (pendingRestarts.containsKey(pkg) || detail == "Restarting…" || detail == "Relaunching…"),
            "blocked" to (pkg in blocked), "needsUpdate" to (pkg in legacy)) }
        sessions.forEach { (pkg, s) ->
            feeds[pkg] = mapOf("textureId" to s.texture.id(), "ready" to s.ready,
                "width" to s.logicalWidth, "height" to s.logicalHeight, "textureTurns" to s.textureTurns,
                "orientationLocked" to s.orientationLocked, "message" to s.detail, "isEco" to s.isEco)
        }
        return mapOf("enabled" to enabled(), "feeds" to feeds, "message" to message,
            "updating" to updating, "scanning" to scanning, "muted" to muted.toList(),
            "webPreview" to LiveRelayStreamer.webPreviewEnabled(), "ecoMode" to ecoMode)
    }

    private fun publish() {
        channel?.invokeMethod("state", snapshot())
    }

    private class Session(
        val pkg: String,
        val uid: Int,
        var texture: TextureRegistry.SurfaceProducer,
        var uri: String,
        val rootMode: Boolean,
        var optimized: Boolean,
        var isEco: Boolean
    ) : ServiceConnection {
        private var textureW = 0
        private var textureH = 0
        private var rotation = 0
        private var manualMode: LiveDisplayMode? = null
        val orientationLocked get() = manualMode != null
        private val fullMode get() = manualMode ?: LiveDisplayMode.automatic(
            uri.isNotBlank(), optimized, app.resources.displayMetrics.densityDpi, landscapeChoices[pkg], rotation, lowRam
        )
        private var mode = fullMode.render(isEco)
        private val width get() = mode.width
        private val height get() = mode.height
        private val dpi get() = mode.dpi
        val logicalWidth get() = mode.logicalWidth(rotation)
        val logicalHeight get() = mode.logicalHeight(rotation)
        val textureTurns get() = LiveDisplayMode.textureTurns(rotation)
        var ready = false
        var detail = "Opening game…"
        private var remote: Messenger? = null
        private var bound = false
        private var released = false
        private var shouldLaunch = true
        private val timeout = Runnable { failed("Live view timed out.") }
        private val settleRotation = Runnable {
            if (!released && sessions[pkg] === this && ready && !mode.matches(fullMode.render(isEco))) {
                applyResize()
            }
        }
        private val reply = Messenger(Handler(Looper.getMainLooper()) { event ->
            if (event.sendingUid == uid && !released) {
                if (event.what == RESTORED && sessions[pkg] !== this) release()
                else if (sessions[pkg] === this && enabled()) {
                    when (event.what) {
                        READY -> {
                            main.removeCallbacks(timeout)
                            if (!ready && shouldLaunch) launchTimes[pkg] = System.currentTimeMillis()
                            ready = true
                            detail = ""
                            publish()
                        }
                        ERROR -> failed(event.data.getString("message").orEmpty().take(120))
                        NEED_ROOT_LAUNCH -> {
                            val dId = event.data.getInt("displayId", -1)
                            val comp = event.data.getString("component").orEmpty().replace("'", "")
                            val deepUri = event.data.getString("uri").orEmpty().replace("'", "")
                            if (dId > 0 && comp.isNotBlank()) {
                                detail = "Starting on display #$dId…"
                                publish()
                                val wmPrefix = windowSetup(dId)
                                worker.execute {
                                    if (!RobloxInspector.isRootAvailable()) {
                                        main.post { failed("Android blocked private display launch (grant root su).") }
                                        return@execute
                                    }
                                    ensureMultiDisplayEnvironmentSync()
                                    val safePkg = pkg.replace("'", "")
                                    val unthrottle = cloneUnthrottlePrefix(safePkg)
                                    val cmd = if (deepUri.isNotBlank()) {
                                        "am start --display $dId -n '$comp' -a android.intent.action.VIEW -d '$deepUri' -f 0x10800000 2>&1"
                                    } else {
                                        "am start --display $dId -n '$comp' -f 0x10800000 2>&1"
                                    }
                                    val out = RobloxInspector.execRoot(unthrottle + wmPrefix + cmd, timeoutSec = 15L)
                                    if (out.contains("Error", true) || out.contains("Exception", true)) {
                                        main.post { failed("Display #$dId launch failed: ${out.take(80)}") }
                                    }
                                }
                            } else {
                                failed("Invalid private display launch request.")
                            }
                        }
                        STATUS -> {
                            detail = event.data.getString("message").orEmpty().take(120)
                            publish()
                        }
                        CLOSED -> disconnected()
                    }
                }
            }
            true
        })

        fun onRootReady(displayId: Int) {
            if (sessions[pkg] !== this || released) return
            main.removeCallbacks(timeout)
            val first = !ready
            ready = true
            detail = ""
            // A join or Eco change can arrive while CMD_OPEN is still in flight.
            val resized = applySurface()
            if (released) return
            if (first || resized) publish()
            if (shouldLaunch && displayId > 0) {
                shouldLaunch = false
                val link = uri
                val setup = windowSetup(displayId)
                worker.execute {
                    if (RootDisplayClient.displayIds[pkg] != displayId) return@execute
                    ensureMultiDisplayEnvironmentSync()
                    val comp = resolveEntryComponent(pkg, link).replace("'", "")
                    val safePkg = pkg.replace("'", "")
                    val safeUri = link.replace("'", "")
                    val cmd = when {
                        safeUri.isNotBlank() -> {
                            val target = comp.ifBlank { "$safePkg/com.roblox.client.ActivityProtocolLaunch" }
                            "am start --display $displayId -n '$target' -a android.intent.action.VIEW -d '$safeUri' -f 0x10800000 2>&1"
                        }
                        comp.isNotBlank() -> {
                            "am start --display $displayId -n '$comp' -f 0x10800000 2>&1"
                        }
                        else -> {
                            "am start --display $displayId -p '$safePkg' -a android.intent.action.MAIN -f 0x10800000 2>&1"
                        }
                    }
                    val unthrottlePrefix = cloneUnthrottlePrefix(safePkg)
                    val mutePrefix = if (muted.contains(pkg)) {
                        "appops set '$safePkg' PLAY_AUDIO ignore >/dev/null 2>&1; "
                    } else ""
                    // A launch can wait behind display setup or other slots. Start the
                    // loading window when this session actually asks Android to open.
                    val dispatched = System.currentTimeMillis()
                    main.post {
                        if (sessions[pkg] === this && !released) launchTimes[pkg] = dispatched
                    }
                    var out = RobloxInspector.execRoot(unthrottlePrefix + mutePrefix + setup + cmd, timeoutSec = 15L)
                    // If Android reports "Warning: Activity not started" or a transient launch error right after
                    // stopPackage/recreate, retry once cleanly with `-S` onto the new displayId before failing!
                    val needsForceRetry = out.contains("Warning: Activity not started", true) ||
                        out.contains("current task has been brought to the front", true) ||
                        out.contains("Error:", true) ||
                        out.contains("Exception", true)
                    if (needsForceRetry) {
                        runCatching { Thread.sleep(600L) }
                        val forceCmd = cmd.replaceFirst("am start ", "am start -S ")
                        if (RootDisplayClient.displayIds[pkg] != displayId) return@execute
                        out = RobloxInspector.execRoot(unthrottlePrefix + mutePrefix + setup + forceCmd, timeoutSec = 15L)
                    }
                    if (out.contains("Error:", true) || out.contains("Exception", true) || out.contains("unable to resolve", true)) {
                        main.post { failed("am start #$displayId: ${out.take(90)}") }
                    }
                }
            }
        }

        fun onRootError(msg: String) {
            if (sessions[pkg] !== this || released) return
            failed(msg.take(120))
        }

        fun onRootClosed() {
            if (sessions[pkg] !== this || released) return
            disconnected()
        }

        fun onRootRotation(displayId: Int, next: Int) {
            if (sessions[pkg] !== this || released || !ready || rotation == next ||
                RootDisplayClient.displayIds[pkg] != displayId) return
            rotation = next
            nextAutoTapMs = android.os.SystemClock.uptimeMillis() + 400L
            // Rotate the existing full-frame buffer immediately. Changing density
            // and replacing the producer during Android's rotation transaction
            // can leave a small game surface inside the old lobby viewport.
            main.removeCallbacks(settleRotation)
            publish()
            if (!mode.matches(fullMode.render(isEco))) {
                // Coalesce intermediate angles while the new activity opens.
                main.postDelayed(settleRotation, 600L)
            }
        }

        fun enterEco() {
            if (!rootMode || released || sessions[pkg] !== this || isEco) return
            isEco = true
            applyResize()
        }

        fun exitEco() {
            if (!rootMode || released || sessions[pkg] !== this || !isEco) return
            isEco = false
            applyResize()
        }

        fun resizeDisplay(w: Int, h: Int, newDpi: Int) {
            if (!rootMode || released || sessions[pkg] !== this) return
            val request = LiveDisplayMode(w, h, newDpi)
            val switchOrientation = (w > h) != (logicalWidth > logicalHeight)
            if (switchOrientation) {
                manualMode = if (w > h) LiveDisplayMode.game(optimized, landscapeChoices[pkg], lowRam) else request
            } else {
                if (w > h) landscapeChoices[pkg] = request
                // Selecting a quality preset must never stop the rotation listener.
                if (orientationLocked) manualMode = request
            }
            applyResize(updatePolicy = switchOrientation)
        }

        fun followApp() {
            if (!rootMode || released || sessions[pkg] !== this || !orientationLocked) return
            manualMode = null
            applyResize(updatePolicy = true)
        }

        // Under Skia (EnableImpeller=false), resizing an existing SurfaceProducer in place can leave
        // the underlying SurfaceTexture BufferQueue at its initial 1080x1920 size, shrinking resized
        // games (e.g. 360x640) into the top-left 1/3 corner. Allocate a fresh SurfaceProducer whenever
        // the buffer dimensions change so SurfaceFlinger and Flutter always share an exact-size buffer.
        private fun surfaceFor(targetW: Int, targetH: Int): android.view.Surface? {
            if (textureW == 0 && textureH == 0) {
                return runCatching {
                    texture.setSize(targetW, targetH)
                    textureW = targetW
                    textureH = targetH
                    texture.surface
                }.getOrNull()
            }
            if (textureW == targetW && textureH == targetH) {
                return runCatching { texture.surface }.getOrNull()
            }
            val renderer = engine?.renderer ?: return null
            val nextTexture = runCatching {
                renderer.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
            }.getOrNull() ?: return null
            val freshSurface = runCatching {
                nextTexture.setSize(targetW, targetH)
                nextTexture.surface
            }.getOrNull()
            if (freshSurface == null) {
                runCatching { nextTexture.release() }
                return null
            }
            val previousTexture = texture
            texture = nextTexture
            textureW = targetW
            textureH = targetH
            main.postDelayed({ runCatching { previousTexture.release() } }, 500L)
            return freshSurface
        }

        private fun applySurface(): Boolean {
            main.removeCallbacks(settleRotation)
            val next = fullMode.render(isEco)
            if (mode.matches(next)) return false
            val freshSurface = surfaceFor(next.width, next.height) ?: run {
                failed("Preview surface unavailable.")
                return false
            }
            mode = next
            nextAutoTapMs = android.os.SystemClock.uptimeMillis() + 400L
            RootDisplayClient.resize(pkg, width, height, dpi, freshSurface)
            return true
        }

        // VirtualDisplay.resize controls the natural buffer size and density.
        // A forced wm size would outlive that resize and desync the touch map.
        private fun windowSetup(displayId: Int): String {
            require(displayId > 0)
            val lock = if (orientationLocked) "enabled" else "disabled"
            val command = if (Build.VERSION.SDK_INT <= 30) "set-fix-to-user-rotation" else "fixed-to-user-rotation"
            return "wm set-ignore-orientation-request -d $displayId $orientationLocked >/dev/null 2>&1 || true; " +
                "wm $command -d $displayId $lock >/dev/null 2>&1 || true; "
        }

        private fun applyResize(updatePolicy: Boolean = false) {
            if (!ready) return
            val displayId = RootDisplayClient.displayIds[pkg]?.takeIf { it > 0 } ?: return
            applySurface()
            if (released) return
            if (updatePolicy) {
                val setup = windowSetup(displayId)
                worker.execute {
                    if (RootDisplayClient.displayIds[pkg] == displayId) {
                        RobloxInspector.execRoot(setup, timeoutSec = 4L)
                    }
                }
            }
            publish()
        }

        fun startRoot(launch: Boolean) {
            main.removeCallbacks(settleRotation)
            ready = false
            shouldLaunch = launch
            mode = fullMode.render(isEco)
            detail = "Starting private display…"
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 25000)
            val surface = surfaceFor(width, height)
            if (surface == null) {
                failed("Preview surface unavailable.")
                return
            }
            val link = uri
            val w = width
            val h = height
            val d = dpi
            publish()
            worker.execute {
                val comp = resolveEntryComponent(pkg, link)
                val ok = RootDisplayClient.open(app, pkg, comp, link, surface, w, h, d, launch)
                if (!ok) {
                    val reason = RootDisplayClient.lastError.ifBlank {
                        "Root display daemon failed to start. Check su & relife_vdisp.log."
                    }
                    main.post { failed(reason) }
                }
            }
        }

        fun bind(launch: Boolean) {
            shouldLaunch = launch
            bound = runCatching {
                texture.setSize(width, height)
                val intent = Intent().setClassName(pkg, SERVICE)
                val flags = if (Build.VERSION.SDK_INT >= 34)
                    Context.BIND_AUTO_CREATE or Context.BIND_ALLOW_ACTIVITY_STARTS else Context.BIND_AUTO_CREATE
                app.bindService(intent, this, flags)
            }.getOrDefault(false)
            if (bound) main.postDelayed(timeout, 30000) else failed("Live service unavailable.")
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (sessions[pkg] !== this || !enabled()) return
            if (name.packageName != pkg || support(app, pkg).uid != uid) {
                failed("Clone changed.")
                return
            }
            remote = Messenger(binder)
            startGame(uri, shouldLaunch)
        }

        override fun onNullBinding(name: ComponentName) = failed("No live connection.")
        override fun onBindingDied(name: ComponentName) = disconnected()
        override fun onServiceDisconnected(name: ComponentName) = disconnected()

        private fun send(code: Int, data: Bundle): Boolean {
            val service = remote ?: return false
            return runCatching {
                service.send(Message.obtain(null, code).also { it.replyTo = reply; it.data = data })
                true
            }.getOrDefault(false)
        }

        fun startGame(link: String, launch: Boolean = true) {
            uri = link
            shouldLaunch = launch
            if (rootMode) {
                // Joining a new experience always hands orientation back to it.
                if (link.isNotBlank() && orientationLocked) {
                    manualMode = null
                    if (ready) publish()
                }
                // An outstanding open will pick up the newest URI in onRootReady.
                if (!ready) return
                val displayId = RootDisplayClient.displayIds[pkg]
                if (displayId != null && displayId > 0 && RootDisplayClient.isConnected()) {
                    onRootReady(displayId)
                } else {
                    startRoot(launch)
                }
                return
            }
            if (remote == null) return
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 25000)
            val sent = runCatching {
                send(START, Bundle().apply {
                    putParcelable("surface", texture.surface)
                    putInt("width", width)
                    putInt("height", height)
                    putInt("dpi", dpi)
                    putString("uri", link)
                    putBoolean("launch", launch)
                })
            }.getOrDefault(false)
            if (!sent) failed("Display connection failed.")
        }

        private var nextAutoTapMs = 0L

        // No native timer. One visible marker requests one complete tap on its
        // current private display. Drop old requests across rotation or restart.
        fun autoTap(args: Map<*, *>?) {
            if (!ready || released || !rootMode || args == null ||
                (RootDisplayClient.displayIds[pkg] ?: -1) <= 0 ||
                (args["textureId"] as? Number)?.toLong() != texture.id() ||
                args["textureTurns"] != textureTurns ||
                args["width"] != logicalWidth || args["height"] != logicalHeight) return
            val x = (args["x"] as? Number)?.toFloat() ?: return
            val y = (args["y"] as? Number)?.toFloat() ?: return
            if (x !in 0f..1f || y !in 0f..1f) return
            val now = android.os.SystemClock.uptimeMillis()
            if (now < nextAutoTapMs) return
            nextAutoTapMs = now + 250L
            RootDisplayClient.touch(pkg, "down", Int.MAX_VALUE, x, y)
            RootDisplayClient.touch(pkg, "up", Int.MAX_VALUE, x, y)
        }

        fun touch(args: Map<*, *>?) {
            if (!ready || args == null) return
            val action = args["action"] as? String ?: return
            if (action != "down" && action != "move" && action != "up" && action != "cancel") return
            val pointer = (args["pointer"] as? Number)?.toInt() ?: return
            val x = (args["x"] as? Number)?.toFloat() ?: return
            val y = (args["y"] as? Number)?.toFloat() ?: return
            if (!x.isFinite() || !y.isFinite()) return
            if (rootMode) {
                RootDisplayClient.touch(pkg, action, pointer, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                return
            }
            send(TOUCH, Bundle().apply {
                putString("action", action)
                putInt("pointer", pointer)
                putFloat("x", x.coerceIn(0f, 1f))
                putFloat("y", y.coerceIn(0f, 1f))
            })
        }

        private fun failed(reason: String) {
            if (sessions[pkg] !== this) return
            disconnected()
            if (enabled()) fallback(pkg, uri, reason)
        }

        private fun disconnected() {
            if (sessions[pkg] !== this) return
            sessions.remove(pkg)
            active.remove(pkg)
            publish()
            close(false)
        }

        fun close(restore: Boolean) {
            if (sessions[pkg] == null || sessions[pkg] === this) launchTimes.remove(pkg)
            main.removeCallbacks(timeout)
            if (rootMode) {
                RootDisplayClient.close(pkg, killApp = false)
                release()
                return
            }
            val sent = send(END, Bundle().apply { putBoolean("restore", restore) })
            if (sent && restore) main.postDelayed({ release() }, 1800) else release()
        }

        private fun release() {
            if (released) return
            released = true
            main.removeCallbacks(settleRotation)
            if (bound) runCatching { app.unbindService(this) }
            remote = null
            texture.release()
        }
    }
}
