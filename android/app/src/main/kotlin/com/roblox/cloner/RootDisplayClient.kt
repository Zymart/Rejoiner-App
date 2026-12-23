package com.roblox.cloner

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.view.Surface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kotlin host client communicating with the root-privileged `RootDisplayDaemon` (`app_process`).
 * Receives zero-copy Surface updates, per-display touch injection, and clean shutdown.
 */
object RootDisplayClient {
    interface Listener {
        fun onReady(pkg: String, displayId: Int)
        fun onError(pkg: String, message: String)
        fun onClosed(pkg: String)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var daemon: Messenger? = null
    @Volatile private var listener: Listener? = null
    @Volatile private var regLatch: CountDownLatch? = null
    private val starting = AtomicBoolean(false)
    val displayIds = ConcurrentHashMap<String, Int>()

    private val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val b = msg.data
        val pkg = b.getString("pkg").orEmpty()
        val displayId = b.getInt("displayId", -1)
        val detail = b.getString("message").orEmpty()
        when (msg.what) {
            RootDisplayDaemon.EV_READY -> {
                if (displayId > 0) displayIds[pkg] = displayId
                listener?.onReady(pkg, displayId)
            }
            RootDisplayDaemon.EV_ERROR -> {
                displayIds.remove(pkg)
                listener?.onError(pkg, detail.ifBlank { "Root display launch failed." })
            }
            RootDisplayDaemon.EV_CLOSED -> {
                displayIds.remove(pkg)
                listener?.onClosed(pkg)
            }
        }
        true
    })

    fun setListener(l: Listener?) {
        listener = l
    }

    @JvmStatic
    fun onDaemonRegistered(m: Messenger) {
        daemon = m
        regLatch?.countDown()
    }

    fun isConnected(): Boolean = daemon?.binder?.isBinderAlive == true

    fun ensureStarted(ctx: Context): Boolean {
        if (isConnected()) return true
        if (!RobloxInspector.isRootAvailable()) return false
        if (!starting.compareAndSet(false, true)) {
            runCatching { regLatch?.await(5, TimeUnit.SECONDS) }
            return isConnected()
        }
        return try {
            val latch = CountDownLatch(1)
            regLatch = latch
            val apkPath = ctx.applicationInfo.sourceDir.replace("'", "")
            val cmd = "pkill -f 'com\\.roblox\\.cloner\\.[R]ootDisplayDaemon' >/dev/null 2>&1; " +
                "(nohup env CLASSPATH='$apkPath' app_process /system/bin com.roblox.cloner.RootDisplayDaemon </dev/null >/data/local/tmp/relife_vdisp.log 2>&1 &)"
            RobloxInspector.execRoot(cmd, timeoutSec = 8L)
            latch.await(6, TimeUnit.SECONDS)
            isConnected()
        } catch (_: Throwable) {
            false
        } finally {
            starting.set(false)
        }
    }

    fun open(
        ctx: Context,
        pkg: String,
        component: String,
        uri: String,
        surface: Surface,
        width: Int,
        height: Int,
        dpi: Int,
        launch: Boolean
    ): Boolean {
        if (!ensureStarted(ctx)) return false
        val target = daemon ?: return false
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_OPEN).apply {
            replyTo = replyMessenger
            data = Bundle().apply {
                putString("pkg", pkg)
                putString("component", component)
                putString("uri", uri)
                putParcelable("surface", surface)
                putInt("width", width)
                putInt("height", height)
                putInt("dpi", dpi)
                putBoolean("launch", launch)
            }
        }
        return runCatching {
            target.send(msg)
            true
        }.getOrElse {
            daemon = null
            false
        }
    }

    fun touch(pkg: String, action: String, pointer: Int, x: Float, y: Float) {
        val target = daemon ?: return
        if (!displayIds.containsKey(pkg)) return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_TOUCH).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putString("action", action)
                putInt("pointer", pointer)
                putFloat("x", x)
                putFloat("y", y)
            }
        }
        runCatching { target.send(msg) }
    }

    fun close(pkg: String, killApp: Boolean) {
        displayIds.remove(pkg)
        val target = daemon ?: return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_CLOSE).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putBoolean("killApp", killApp)
            }
        }
        runCatching { target.send(msg) }
    }

    fun stopAll() {
        displayIds.clear()
        val target = daemon
        daemon = null
        if (target != null) {
            runCatching { target.send(Message.obtain(null, RootDisplayDaemon.CMD_STOP_ALL)) }
        }
        main.removeCallbacksAndMessages(null)
    }
}
