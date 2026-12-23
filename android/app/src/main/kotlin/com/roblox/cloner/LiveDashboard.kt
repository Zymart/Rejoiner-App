package com.roblox.cloner

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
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
    private const val SERVICE = "com.robloxcloner.runtime.LiveSessionService"
    private const val PERMISSION = "com.roblox.cloner.permission.LIVE_SESSION"
    private const val UPGRADE = "Floating window. Update this clone in Cloner for live view."
    private const val WIDTH = 640
    private const val HEIGHT = 360
    private const val START = 1
    private const val TOUCH = 2
    private const val END = 3
    private const val READY = 10
    private const val ERROR = 11
    private const val STATUS = 12
    private const val CLOSED = 13
    private const val RESTORED = 14

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    private var engine: FlutterEngine? = null
    private var channel: MethodChannel? = null
    private val sessions = mutableMapOf<String, Session>()
    private val notices = mutableMapOf<String, String>()
    private val active = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var selected = false
    @Volatile private var generation = 0L
    private var message = ""
    private val cloneCert by lazy { app.assets.open("cloner_cert.der").use { it.readBytes() } }

    fun enabled() = selected && LicenseManager.isOwnerInSession()
    fun hosting(pkg: String) = enabled() && active.contains(pkg)

    fun attach(ctx: Context, flutter: FlutterEngine) {
        engine?.let { detach(it) }
        app = ctx.applicationContext
        engine = flutter
        channel = MethodChannel(flutter.dartExecutor.binaryMessenger, "com.roblox.cloner/live").also {
            it.setMethodCallHandler { call, result ->
                if (!LicenseManager.isOwnerInSession()) {
                    if (selected) disable(false)
                    result.success(if (call.method == "touch") null else snapshot())
                    return@setMethodCallHandler
                }
                when (call.method) {
                    "state" -> result.success(snapshot())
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
                    else -> result.notImplemented()
                }
            }
        }
    }

    fun detach(flutter: FlutterEngine) {
        if (engine !== flutter) return
        channel?.setMethodCallHandler(null)
        channel = null
        if (selected) disable(false)
        engine = null
    }

    fun revoke() {
        if (selected) main.post { if (selected && !LicenseManager.isOwnerInSession()) disable(false) }
    }

    private fun enable() {
        if (selected || !LicenseManager.isOwnerInSession()) return
        if (Build.VERSION.SDK_INT < 28 ||
            !app.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            message = "This phone cannot host private game displays. Floating windows are still active."
            publish()
            return
        }
        val version = ++generation
        message = ""
        selected = true
        RejoinerEngine.liveModeChanged(app, true)
        // Only move clones already running when Change was pressed. Never start stopped slots.
        worker.execute {
            val installed = runCatching {
                RobloxInspector.listInstalledClonesWithLiveTelemetry(app, forceMemRefresh = true)
            }.getOrDefault(emptyList())
            for (clone in installed) {
                if (version != generation || !enabled()) return@execute
                val pkg = clone["pkg"] as? String ?: continue
                val uid = supportedUid(app, pkg)
                main.post {
                    if (version != generation || !enabled() || active.contains(pkg)) return@post
                    if (uid == null) {
                        notices[pkg] = UPGRADE
                        publish()
                    } else if (clone["isRunning"] == true) {
                        open(pkg, uid, "", false)
                    }
                }
            }
        }
    }

    private fun disable(restore: Boolean) {
        generation++
        val wasLive = selected
        selected = false
        active.clear()
        notices.clear()
        message = ""
        val previous = sessions.values.toList()
        sessions.clear()
        publish()
        previous.forEach { it.close(restore) }
        if (wasLive) RejoinerEngine.liveModeChanged(app, false)
    }

    @Suppress("DEPRECATION")
    private fun supportedUid(ctx: Context, pkg: String): Int? {
        if (Build.VERSION.SDK_INT < 28) return null
        return runCatching {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            val meta = info.metaData ?: return null
            if (meta.getInt("com.robloxcloner.slot_number") !in 1..LicenseManager.getMaxClonesAllowed() ||
                meta.getInt("com.robloxcloner.live_version") != 1 ||
                !pm.hasSigningCertificate(pkg, cloneCert, PackageManager.CERT_INPUT_RAW_X509)) return null
            val service = pm.getServiceInfo(ComponentName(pkg, SERVICE), 0)
            if (!service.exported || !service.enabled || service.permission != PERMISSION) return null
            info.uid
        }.getOrNull()
    }

    /** null delegates to the existing floating launch. Never send two simultaneous launches. */
    fun launch(ctx: Context, pkg: String, uri: String): Boolean? {
        val version = generation
        if (!enabled()) return null
        val uid = supportedUid(ctx, pkg)
        if (uid == null) {
            main.post {
                if (enabled() && generation == version) {
                    notices[pkg] = UPGRADE
                    publish()
                }
            }
            return null
        }
        main.post {
            if (version == generation && enabled()) open(pkg, uid, uri, true)
        }
        return true
    }

    private fun open(pkg: String, uid: Int, uri: String, launch: Boolean) {
        val renderer = engine?.renderer ?: return
        val existing = sessions[pkg]
        if (existing != null) {
            if (uri.isNotBlank() && launch) existing.startGame(uri)
            return
        }
        val texture = runCatching {
            renderer.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
        }.getOrNull()
        if (texture == null) {
            fallback(pkg, uri, "Preview unavailable.")
            return
        }
        val session = Session(pkg, uid, texture, uri)
        sessions[pkg] = session
        active.add(pkg)
        notices.remove(pkg)
        publish()
        session.bind(launch)
    }

    private fun fallback(pkg: String, uri: String, reason: String) {
        val version = generation
        notices[pkg] = "$reason Using floating windows."
        publish()
        worker.execute {
            if (generation == version && enabled() && !hosting(pkg)) {
                runCatching { RejoinerEngine.launchFloating(app, pkg, uri) }
            }
        }
    }

    private fun snapshot(): Map<String, Any> {
        if (!LicenseManager.isOwnerInSession()) return mapOf("enabled" to false)
        val feeds = mutableMapOf<String, Map<String, Any>>()
        notices.forEach { (pkg, detail) -> feeds[pkg] = mapOf("message" to detail) }
        sessions.forEach { (pkg, s) ->
            feeds[pkg] = mapOf("textureId" to s.texture.id(), "ready" to s.ready,
                "width" to WIDTH, "height" to HEIGHT, "message" to s.detail)
        }
        return mapOf("enabled" to enabled(), "feeds" to feeds, "message" to message)
    }

    private fun publish() {
        channel?.invokeMethod("state", snapshot())
    }

    private class Session(
        val pkg: String, val uid: Int, val texture: TextureRegistry.SurfaceProducer, var uri: String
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

        fun bind(launch: Boolean) {
            shouldLaunch = launch
            bound = runCatching {
                texture.setSize(WIDTH, HEIGHT)
                val intent = Intent().setClassName(pkg, SERVICE)
                val flags = if (Build.VERSION.SDK_INT >= 34)
                    Context.BIND_AUTO_CREATE or Context.BIND_ALLOW_ACTIVITY_STARTS else Context.BIND_AUTO_CREATE
                app.bindService(intent, this, flags)
            }.getOrDefault(false)
            if (bound) main.postDelayed(timeout, 30000) else failed("Live service unavailable.")
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (sessions[pkg] !== this || !enabled()) return
            if (name.packageName != pkg || supportedUid(app, pkg) != uid) {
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
            if (remote == null) return
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, 25000)
            val sent = runCatching {
                send(START, Bundle().apply {
                    putParcelable("surface", texture.surface)
                    putInt("width", WIDTH)
                    putInt("height", HEIGHT)
                    putInt("dpi", 160)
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
            val sent = send(END, Bundle().apply { putBoolean("restore", restore) })
            if (sent && restore) main.postDelayed({ release() }, 1800) else release()
        }

        private fun release() {
            if (released) return
            released = true
            if (bound) runCatching { app.unbindService(this) }
            remote = null
            texture.release()
        }
    }
}
