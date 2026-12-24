package com.roblox.cloner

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
    private const val LIVE_VERSION = 2
    private const val SERVICE = "com.robloxcloner.runtime.LiveSessionService"
    private const val PERMISSION = "com.roblox.cloner.permission.LIVE_SESSION"
    // Portrait: 720x1280 @ 213dpi (standard TVDPI -> 540x960dp crisp zoomed-out phone scale!)
    // Landscape: 1280x720 @ 160dpi (standard MDPI -> 1280x720dp full tablet landscape, never zoomed in!)
    private const val LAND_WIDTH = 1280
    private const val LAND_HEIGHT = 720
    private const val LAND_DPI = 160
    private const val PORT_WIDTH = 720
    private const val PORT_HEIGHT = 1280
    private const val PORT_DPI = 213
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
    private var engine: FlutterEngine? = null
    private var channel: MethodChannel? = null
    private val sessions = mutableMapOf<String, Session>()
    private val blocked = ConcurrentHashMap.newKeySet<String>()
    private val legacy = linkedSetOf<String>()
    @Volatile private var scanning = false
    private var updating = false
    private val notices = mutableMapOf<String, String>()
    private val active = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var selected = false
    @Volatile private var generation = 0L
    @Volatile var focusedPkg: String? = null
        private set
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
        override fun onResized(pkg: String, displayId: Int, width: Int, height: Int, dpi: Int) {
            sessions[pkg]?.onRootResized(displayId, width, height, dpi)
        }
    }

    fun isPersistedEnabled(ctx: Context): Boolean = runCatching {
        val prefs = ctx.applicationContext.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_LIVE_ENABLED)) {
            prefs.getBoolean(KEY_LIVE_ENABLED, false)
        } else {
            val fromVault = LicenseManager.readVaultValue("liveEnabled") == "true"
            if (fromVault) prefs.edit().putBoolean(KEY_LIVE_ENABLED, true).apply()
            fromVault
        }
    }.getOrDefault(false)

    fun ensureInitializedForService(ctx: Context) {
        val appCtx = ctx.applicationContext
        if (!::app.isInitialized) app = appCtx
        RootDisplayClient.setListener(rootListener)
        if (!selected && isPersistedEnabled(appCtx)) {
            selected = true
        }
    }

    fun enabled(): Boolean {
        if (!selected) return false
        if (LicenseManager.isOwnerInSession()) return true
        // Preserve persisted owner Live Mode across cold background RejoinerService restarts
        // (before MainActivity opens and runs verify) so overnight Rejoiner NEVER falls back to Floating Mode!
        return !LicenseManager.hasActiveSession() && ::app.isInitialized && isPersistedEnabled(app)
    }
    fun hosting(pkg: String) = enabled() && active.contains(pkg)

    fun attach(ctx: Context, flutter: FlutterEngine) {
        if (engine != null && engine !== flutter) detach(engine!!)
        app = ctx.applicationContext
        engine = flutter
        RootDisplayClient.setListener(rootListener)
        // Re-attach live Flutter textures to any VirtualDisplays that stayed alive in the background!
        if (selected && sessions.isNotEmpty()) {
            val renderer = flutter.renderer
            sessions.values.forEach { it.reattachSurface(renderer) }
        }
        channel = MethodChannel(flutter.dartExecutor.binaryMessenger, "com.roblox.cloner/live").also {
            // Restore persisted Live Dashboard choice so reopening/updating ReLife never resets to floating mode.
            if (!selected && LicenseManager.isOwnerInSession() &&
                app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).getBoolean(KEY_LIVE_ENABLED, false)) {
                main.post { if (!selected && LicenseManager.isOwnerInSession()) enable() }
            }
            it.setMethodCallHandler { call, result ->
                if (!LicenseManager.isOwnerInSession()) {
                    if (selected) disable(false)
                    result.success(if (call.method == "touch") null else snapshot())
                    return@setMethodCallHandler
                }
                when (call.method) {
                    "state" -> {
                        if (!selected && app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).getBoolean(KEY_LIVE_ENABLED, false)) {
                            enable()
                        }
                        result.success(snapshot())
                    }
                    "upgrade" -> {
                        upgrade(call.argument<List<String>>("packages").orEmpty())
                        result.success(null)
                    }
                    "refresh" -> {
                        if (blocked.isNotEmpty()) scan(generation, moveRunning = false)
                        result.success(null)
                    }
                    "mode" -> {
                        if (call.argument<Boolean>("enabled") == true) enable() else disable(true)
                        result.success(snapshot())
                    }
                    "touch" -> {
                        if (enabled()) {
                            val pkg = call.argument<String>("pkg")
                            if (pkg != null) sessions[pkg]?.touch(call.arguments as? Map<*, *>)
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
                    "resize" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val w = (call.argument<Number>("width"))?.toInt() ?: 0
                        val h = (call.argument<Number>("height"))?.toInt() ?: 0
                        val dpi = (call.argument<Number>("dpi"))?.toInt() ?: PORT_DPI
                        if (enabled() && pkg.isNotBlank() && w >= 320 && h >= 320) {
                            sessions[pkg]?.resizeDisplay(w, h, dpi)
                        }
                        result.success(null)
                    }
                    "sendText" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val text = call.argument<String>("text").orEmpty()
                        val enter = call.argument<Boolean>("enter") == true
                        if (enabled() && pkg.isNotBlank()) sendTextToDisplay(pkg, text, enter)
                        result.success(null)
                    }
                    "sendKey" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        val code = (call.argument<Number>("keyCode"))?.toInt() ?: 0
                        if (enabled() && pkg.isNotBlank() && code > 0) sendKeyToDisplay(pkg, code)
                        result.success(null)
                    }
                    "focus" -> {
                        val pkg = call.argument<String>("pkg").orEmpty()
                        focusedPkg = if (enabled() && pkg.isNotBlank()) pkg else null
                        result.success(null)
                    }
                    else -> result.notImplemented()
                }
            }
        }
    }

    fun detach(flutter: FlutterEngine) {
        if (engine !== flutter) return
        channel?.setMethodCallHandler(null)
        channel = null
        focusedPkg = null
        engine = null
        // NEVER kill RootDisplayDaemon or flip Live Mode off when MainActivity closes/destroys!
        // Detach only the Flutter preview surfaces so VirtualDisplays keep running Roblox headless 24/7.
        sessions.values.forEach { it.detachSurface() }
    }

    fun revoke() {
        if (selected) main.post { if (selected && !LicenseManager.isOwnerInSession()) disable(false) }
    }

    private fun enable() {
        if (selected || !LicenseManager.isOwnerInSession()) return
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
        app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).edit().putBoolean(KEY_LIVE_ENABLED, true).apply()
        LicenseManager.writeVaultField("liveEnabled", "true")
        RejoinerEngine.liveModeChanged(app, true)
        worker.execute { ensureCleanLiveDisplaySettings() }
        scan(version, moveRunning = true)
    }

    @Volatile private var cleanedLiveSettings = false

    /**
     * MUST run BEFORE creating any VirtualDisplay!
     * Disables Android Desktop Mode / Freeform on secondary displays (and resets display 0 ONLY
     * if stuck in Floating Mode's 720dp tablet override — never resetting VirtualDisplay DPI!).
     */
    private fun ensureCleanLiveDisplaySettings() {
        if (cleanedLiveSettings || !RobloxInspector.isRootAvailable()) return
        cleanedLiveSettings = true
        RobloxInspector.execRoot(
            "settings put global force_desktop_mode_on_external_displays 0 >/dev/null 2>&1; " +
                "settings put global enable_freeform_support 0 >/dev/null 2>&1; " +
                "wm density reset -d 0 >/dev/null 2>&1 || true; " +
                "settings delete secure display_density_forced >/dev/null 2>&1; " +
                "settings delete global display_density_forced >/dev/null 2>&1",
            timeoutSec = 6L
        )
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
                return Support(reason = "Different clone signature. Use floating windows.")
            if (RobloxInspector.isRootAvailable()) Support(uid = info.uid)
            else Support(reason = "Grant root (su) for Live Dashboard clones.")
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

    private fun scan(version: Long, moveRunning: Boolean) {
        if (scanning || updating || !enabled()) return
        scanning = true
        publish()
        worker.execute {
            val rows = runCatching {
                val all = RobloxInspector.listInstalledClonesWithLiveTelemetry(app, forceMemRefresh = moveRunning)
                val standard = all.filterNot { row -> row["isHeadless"] == true || row["pkg"].toString().startsWith("com.roblox.live") }
                // Prefer standard com.roblox.clien* clones in Live Dashboard so 1 set of clones works in BOTH modes!
                // Fall back to com.roblox.live* if the user only installed hidden live clones.
                val chosen = standard.ifEmpty { all }
                chosen.associate { row ->
                    val pkg = row["pkg"].toString()
                    pkg to (support(app, pkg) to (row["isRunning"] == true))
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
                    for ((pkg, pair) in installed) {
                        if (active.contains(pkg)) continue
                        val (status, running) = pair
                        record(pkg, status)
                        if (moveRunning && running && status.uid != null) open(pkg, status.uid, "", true)
                    }
                    if (legacy.isEmpty()) message = ""
                }
                publish()
            }
        }
    }

    // Keep old clones off the phone display while the owner is setting up live mode.
    fun waiting(pkg: String) = enabled() && !active.contains(pkg) && (scanning || blocked.contains(pkg))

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
        selected = false
        focusedPkg = null
        if (restore) {
            app.getSharedPreferences(PREF_LIVE, Context.MODE_PRIVATE).edit().putBoolean(KEY_LIVE_ENABLED, false).apply()
            LicenseManager.writeVaultField("liveEnabled", "false")
        }
        active.clear()
        blocked.clear()
        legacy.clear()
        scanning = false
        updating = false
        notices.clear()
        message = ""
        val previous = sessions.values.toList()
        sessions.clear()
        publish()
        previous.forEach { it.close(restore) }
        if (previous.any { it.rootMode } || RootDisplayClient.isConnected()) {
            RootDisplayClient.stopAll()
        }
        if (wasLive) RejoinerEngine.liveModeChanged(app, false)
    }

    /** Only delegate to floating launches outside live mode. A missing runtime needs owner action. */
    fun launch(ctx: Context, pkg: String, uri: String): Boolean? {
        ensureInitializedForService(ctx)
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
            if (version == generation && enabled()) open(pkg, uid, uri, true)
        }
        return true
    }

    fun dispatchHardwareKey(event: android.view.KeyEvent): Boolean {
        val pkg = focusedPkg ?: return false
        if (!enabled() || !RootDisplayClient.displayIds.containsKey(pkg)) return false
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
                RootDisplayClient.sendText(pkg, chars, false)
                return true
            }
            return false
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN || event.action == android.view.KeyEvent.ACTION_UP) {
            RootDisplayClient.sendKey(pkg, code, event.metaState, event.action)
            return true
        }
        return false
    }

    private fun sendTextToDisplay(pkg: String, text: String, pressEnter: Boolean) {
        if (!RootDisplayClient.displayIds.containsKey(pkg)) return
        // Inject directly via IInputManager KeyEvents (works across Android 9-15, zero shell lag!)
        RootDisplayClient.sendText(pkg, text, pressEnter)
    }

    private fun sendKeyToDisplay(pkg: String, keyCode: Int) {
        if (!RootDisplayClient.displayIds.containsKey(pkg)) return
        RootDisplayClient.sendKey(pkg, keyCode, 0, -1)
    }

    private fun stopOne(pkg: String) {
        val prev = sessions.remove(pkg)
        active.remove(pkg)
        notices.remove(pkg)
        publish()
        prev?.close(false)
        worker.execute {
            RobloxInspector.stopPackage(pkg)
        }
    }

    private fun stopMany(requested: List<String>) {
        val targets = (requested.ifEmpty { sessions.keys.toList() }).distinct()
        for (pkg in targets) {
            val prev = sessions.remove(pkg)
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

    private fun restartOne(pkg: String) {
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
            main.post {
                if (version != generation || !enabled()) return@post
                if (uid == null) {
                    record(pkg, status)
                    publish()
                } else {
                    notices.remove(pkg)
                    open(pkg, uid, savedUri, true)
                }
            }
        }
    }

    private fun restartMany(requested: List<String>) {
        val version = generation
        val targets = (requested.ifEmpty { sessions.keys.toList() }).distinct()
        if (targets.isEmpty()) return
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
                RobloxInspector.stopPackage(pkg)
            }
            runCatching { Thread.sleep(450) }
            for ((idx, pkg) in targets.withIndex()) {
                if (version != generation || !enabled()) return@execute
                val status = support(app, pkg)
                val uid = status.uid
                main.post {
                    if (version != generation || !enabled()) return@post
                    if (uid == null) {
                        record(pkg, status)
                        publish()
                    } else {
                        notices.remove(pkg)
                        open(pkg, uid, savedUris[pkg].orEmpty(), true)
                    }
                }
                if (idx + 1 < targets.size) {
                    runCatching { Thread.sleep(600) }
                }
            }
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

    private fun open(pkg: String, uid: Int, uri: String, launch: Boolean) {
        val renderer = engine?.renderer
        val existing = sessions[pkg]
        if (existing != null) {
            if (renderer != null && existing.texture == null) {
                existing.reattachSurface(renderer)
            }
            if (launch) existing.startGame(uri)
            return
        }
        val headless = isHeadlessClone(pkg)
        val useRoot = RobloxInspector.isRootAvailable()
        if (headless && !useRoot) {
            fallback(pkg, uri, "Grant root (su) for Live In-App clones.")
            return
        }
        val texture = if (renderer != null) {
            runCatching {
                renderer.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
            }.getOrNull()
        } else {
            null
        }
        if (texture == null && (!useRoot || renderer != null)) {
            fallback(pkg, uri, "Preview unavailable.")
            return
        }
        val isGameJoin = uri.isNotBlank()
        val initW = if (isGameJoin) LAND_WIDTH else PORT_WIDTH
        val initH = if (isGameJoin) LAND_HEIGHT else PORT_HEIGHT
        val initDpi = if (isGameJoin) LAND_DPI else PORT_DPI
        val session = Session(pkg, uid, texture, uri, rootMode = useRoot, width = initW, height = initH, dpi = initDpi)
        sessions[pkg] = session
        active.add(pkg)
        blocked.remove(pkg)
        legacy.remove(pkg)
        notices.remove(pkg)
        publish()
        if (useRoot) session.startRoot(launch) else session.bind(launch)
    }

    private fun fallback(pkg: String, uri: String, reason: String) {
        // In Live Dashboard mode, NEVER silently pop a floating window onto the phone screen!
        // Keep the real error visible on the card, and do NOT mark blocked so the user can tap to retry.
        notices[pkg] = reason.ifBlank { "Live display failed." }
        publish()
    }

    private fun snapshot(): Map<String, Any> {
        if (!LicenseManager.isOwnerInSession()) return mapOf("enabled" to false)
        val feeds = mutableMapOf<String, Map<String, Any>>()
        notices.forEach { (pkg, detail) -> feeds[pkg] = mapOf("message" to detail,
            "blocked" to (pkg in blocked), "needsUpdate" to (pkg in legacy)) }
        sessions.forEach { (pkg, s) ->
            feeds[pkg] = mapOf("textureId" to (s.texture?.id() ?: -1L), "ready" to (s.ready && s.texture != null),
                "width" to s.width, "height" to s.height, "message" to s.detail)
        }
        return mapOf("enabled" to enabled(), "feeds" to feeds, "message" to message,
            "updating" to updating, "scanning" to scanning)
    }

    private fun publish() {
        channel?.invokeMethod("state", snapshot())
    }

    private class Session(
        val pkg: String,
        val uid: Int,
        var texture: TextureRegistry.SurfaceProducer?,
        var uri: String,
        val rootMode: Boolean = false,
        var width: Int = PORT_WIDTH,
        var height: Int = PORT_HEIGHT,
        var dpi: Int = PORT_DPI
    ) : ServiceConnection {
        var ready = false
        var detail = "Opening game…"
        private var remote: Messenger? = null
        private var bound = false
        private var released = false
        private var shouldLaunch = true
        private val timeout = Runnable { failed("Live view timed out.") }
        private val reply = Messenger(Handler(Looper.getMainLooper()) { event ->
            if (event.sendingUid == uid && !released) {
                if (event.what == RESTORED && sessions[pkg] !== this) release()
                else if (sessions[pkg] === this && enabled()) {
                    when (event.what) {
                        READY -> {
                            main.removeCallbacks(timeout)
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
                                worker.execute {
                                    if (!RobloxInspector.isRootAvailable()) {
                                        main.post { failed("Android blocked private display launch (grant root su).") }
                                        return@execute
                                    }
                                    val cmd = if (deepUri.isNotBlank()) {
                                        "am start --display $dId -n '$comp' -a android.intent.action.VIEW -d '$deepUri' -f 0x10000000 2>&1"
                                    } else {
                                        "am start --display $dId -n '$comp' -f 0x10000000 2>&1"
                                    }
                                    val wmPrefix = "wm set-ignore-orientation-request -d $dId true >/dev/null 2>&1; " +
                                        "wm fixed-to-user-rotation -d $dId enabled >/dev/null 2>&1; "
                                    val out = RobloxInspector.execRoot(wmPrefix + cmd, timeoutSec = 15L)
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
            ready = true
            detail = ""
            publish()
            if (shouldLaunch && displayId > 0) {
                val link = uri
                worker.execute {
                    runCatching { HiddenDeltaSharedStorage.ensureSharedMounts(app, listOf(pkg)) }
                    val comp = resolveEntryComponent(pkg, link).replace("'", "")
                    val safePkg = pkg.replace("'", "")
                    val safeUri = link.replace("'", "")
                    val cmd = when {
                        safeUri.isNotBlank() -> {
                            val target = comp.ifBlank { "$safePkg/com.roblox.client.ActivityProtocolLaunch" }
                            "am start --display $displayId --windowingMode 1 -n '$target' -a android.intent.action.VIEW -d '$safeUri' -f 0x10000000 2>&1"
                        }
                        comp.isNotBlank() -> {
                            "am start --display $displayId --windowingMode 1 -n '$comp' -f 0x10000000 2>&1"
                        }
                        else -> {
                            "am start --display $displayId --windowingMode 1 -p '$safePkg' -a android.intent.action.MAIN -f 0x10000000 2>&1"
                        }
                    }
                    val wmPrefix = "settings put global force_desktop_mode_on_external_displays 0 >/dev/null 2>&1; " +
                        "settings put global enable_freeform_support 0 >/dev/null 2>&1; " +
                        "wm density $dpi -d $displayId >/dev/null 2>&1; " +
                        "wm set-ignore-orientation-request -d $displayId true >/dev/null 2>&1; " +
                        "wm fixed-to-user-rotation -d $displayId enabled >/dev/null 2>&1; "
                    var effectiveCmd = cmd
                    var out = RobloxInspector.execRoot(wmPrefix + effectiveCmd, timeoutSec = 15L)
                    if (out.contains("Unknown option", true) && out.contains("windowingMode", true)) {
                        effectiveCmd = effectiveCmd.replace("--windowingMode 1 ", "")
                        out = RobloxInspector.execRoot(wmPrefix + effectiveCmd, timeoutSec = 15L)
                    }
                    // After a ReLife reinstall/update, the old VirtualDisplay was destroyed so Android may print
                    // "Warning: Activity not started..." leaving the new VirtualDisplay solid black.
                    // Relaunch cleanly with `-S` onto the new displayId so it always renders!
                    if (out.contains("Warning: Activity not started", true) ||
                        out.contains("current task has been brought to the front", true)
                    ) {
                        val forceCmd = effectiveCmd.replaceFirst("am start ", "am start -S ")
                        out = RobloxInspector.execRoot(wmPrefix + forceCmd, timeoutSec = 15L)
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

        fun onRootResized(displayId: Int, w: Int, h: Int, newDpi: Int) {
            if (sessions[pkg] !== this || released) return
            resizeDisplay(w, h, newDpi)
        }

        fun detachSurface() {
            if (!rootMode || released) return
            RootDisplayClient.setSurface(pkg, null)
            runCatching { texture?.release() }
            texture = null
        }

        fun reattachSurface(renderer: TextureRegistry) {
            if (!rootMode || released || sessions[pkg] !== this) return
            runCatching { texture?.release() }
            val next = runCatching {
                renderer.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
            }.getOrNull() ?: return
            texture = next
            val freshSurface = runCatching {
                next.setSize(width, height)
                next.surface
            }.getOrNull()
            if (freshSurface != null) {
                RootDisplayClient.setSurface(pkg, freshSurface)
            }
            publish()
        }

        fun resizeDisplay(w: Int, h: Int, newDpi: Int) {
            if (!rootMode || released || sessions[pkg] !== this) return
            width = w
            height = h
            dpi = newDpi
            val freshSurface = runCatching {
                texture?.setSize(w, h)
                texture?.surface
            }.getOrNull()
            RootDisplayClient.resize(pkg, w, h, newDpi, freshSurface)
            val dId = RootDisplayClient.displayIds[pkg]
            if (dId != null && dId > 0) {
                worker.execute {
                    RobloxInspector.execRoot("wm density $newDpi -d $dId >/dev/null 2>&1", timeoutSec = 4L)
                }
            }
            publish()
        }

        fun startRoot(launch: Boolean) {
            shouldLaunch = launch
            detail = "Starting private display…"
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 35000)
            val surface = runCatching {
                texture?.setSize(width, height)
                texture?.surface
            }.getOrNull()
            if (texture != null && surface == null) {
                failed("Preview surface unavailable.")
                return
            }
            val link = uri
            val w = width
            val h = height
            val d = dpi
            publish()
            worker.execute {
                ensureCleanLiveDisplaySettings()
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
            val tex = texture ?: run {
                failed("Preview surface unavailable.")
                return
            }
            bound = runCatching {
                tex.setSize(width, height)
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
                if (link.isNotBlank() && width < height) {
                    resizeDisplay(LAND_WIDTH, LAND_HEIGHT, LAND_DPI)
                }
                startRoot(launch)
                return
            }
            if (remote == null) return
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 25000)
            val sent = runCatching {
                val tex = texture ?: return
                send(START, Bundle().apply {
                    putParcelable("surface", tex.surface)
                    putInt("width", width)
                    putInt("height", height)
                    putInt("dpi", dpi)
                    putString("uri", link)
                    putBoolean("launch", launch)
                })
            }.getOrDefault(false)
            if (!sent) failed("Display connection failed.")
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
            if (bound) runCatching { app.unbindService(this) }
            remote = null
            runCatching { texture?.release() }
            texture = null
        }
    }
}
