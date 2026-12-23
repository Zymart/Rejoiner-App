package com.roblox.cloner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.io.File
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
        fun onResized(pkg: String, displayId: Int, width: Int, height: Int, dpi: Int)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var daemon: Messenger? = null
    @Volatile private var listener: Listener? = null
    @Volatile private var regLatch: CountDownLatch? = null
    private val starting = AtomicBoolean(false)
    @Volatile private var daemonProcess: Process? = null
    @Volatile var lastError: String = ""
        private set
    val displayIds = ConcurrentHashMap<String, Int>()
    private val snapshotLatches = ConcurrentHashMap<String, CountDownLatch>()
    private val snapshotOk = ConcurrentHashMap<String, Boolean>()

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
            RootDisplayDaemon.EV_RESIZED -> {
                val w = b.getInt("width", 0)
                val h = b.getInt("height", 0)
                val dpi = b.getInt("dpi", 133)
                if (w > 0 && h > 0) listener?.onResized(pkg, displayId, w, h, dpi)
            }
            RootDisplayDaemon.EV_SNAPSHOT -> {
                snapshotOk[pkg] = b.getBoolean("ok", false)
                snapshotLatches.remove(pkg)?.countDown()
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
        if (!RobloxInspector.isRootAvailable()) {
            lastError = "Root (su) not available."
            return false
        }
        if (!starting.compareAndSet(false, true)) {
            runCatching { regLatch?.await(25, TimeUnit.SECONDS) }
            return isConnected()
        }
        return try {
            lastError = ""
            runCatching { daemonProcess?.destroyForcibly() }
            daemonProcess = null
            // Clean up any orphaned RootDisplayDaemon from before an app update or OOM crash
            runCatching { RobloxInspector.execRoot("pkill -f com.roblox.cloner.RootDisplayDaemon >/dev/null 2>&1 || true", timeoutSec = 4L) }
            val latch = CountDownLatch(1)
            regLatch = latch
            val apkPath = ctx.applicationInfo.sourceDir.replace("'", "")
            val cmd = "APP_PROC=/system/bin/app_process; " +
                "[ -x /system/bin/app_process64 ] && APP_PROC=/system/bin/app_process64; " +
                "export CLASSPATH='$apkPath'; " +
                "exec \$APP_PROC /system/bin com.roblox.cloner.RootDisplayDaemon"
            val proc = RobloxInspector.startRootProcess(cmd)
            if (proc == null) {
                lastError = "Failed to spawn root su process."
                return false
            }
            daemonProcess = proc
            val logBuf = StringBuilder()
            Thread {
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(logBuf) {
                                if (logBuf.length > 2000) logBuf.delete(0, 1000)
                                logBuf.append(line).append(' ')
                            }
                        }
                    }
                }
                // Process exited — unblock wait immediately if it never registered
                if (!isConnected()) latch.countDown()
            }.apply {
                isDaemon = true
                start()
            }

            val ok = latch.await(25, TimeUnit.SECONDS) && isConnected()
            if (!ok) {
                val captured = synchronized(logBuf) { logBuf.toString().trim() }
                val exitCode: Int? = try {
                    proc.exitValue()
                } catch (_: IllegalThreadStateException) {
                    null
                }
                lastError = when {
                    captured.isNotBlank() -> captured.takeLast(120)
                    exitCode != null -> "Daemon exited (code=$exitCode) with no output."
                    else -> "Daemon timed out (25s) — retrying automatically."
                }
                runCatching { proc.destroyForcibly() }
                daemonProcess = null
            }
            ok
        } catch (t: Throwable) {
            lastError = t.message?.take(120) ?: "Daemon start error."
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
        surface: Surface?,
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
                if (surface != null) putParcelable("surface", surface)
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

    fun setSurface(pkg: String, surface: Surface?) {
        val target = daemon ?: return
        if (!displayIds.containsKey(pkg)) return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_SET_SURFACE).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                if (surface != null) putParcelable("surface", surface)
            }
        }
        runCatching { target.send(msg) }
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

    fun resize(pkg: String, width: Int, height: Int, dpi: Int, surface: Surface? = null) {
        val target = daemon ?: return
        if (!displayIds.containsKey(pkg)) return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_RESIZE).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putInt("width", width)
                putInt("height", height)
                putInt("dpi", dpi)
                if (surface != null) putParcelable("surface", surface)
            }
        }
        runCatching { target.send(msg) }
    }

    fun sendText(pkg: String, text: String, enter: Boolean = false) {
        val target = daemon ?: return
        if (!displayIds.containsKey(pkg)) return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_TEXT).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putString("text", text)
                putBoolean("enter", enter)
            }
        }
        runCatching { target.send(msg) }
    }

    fun sendKey(pkg: String, keyCode: Int, metaState: Int = 0, action: Int = -1) {
        val target = daemon ?: return
        if (!displayIds.containsKey(pkg)) return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_KEY).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putInt("keyCode", keyCode)
                putInt("metaState", metaState)
                putInt("action", action)
            }
        }
        runCatching { target.send(msg) }
    }

    fun captureSnapshot(ctx: Context, pkg: String): Bitmap? {
        val target = daemon ?: return null
        if (!displayIds.containsKey(pkg)) return null
        val outFile = File(ctx.cacheDir, "vcap_${System.nanoTime()}.png")
        val latch = CountDownLatch(1)
        snapshotOk.remove(pkg)
        snapshotLatches[pkg] = latch
        var pfd: ParcelFileDescriptor? = null
        return try {
            pfd = ParcelFileDescriptor.open(
                outFile,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            )
            val msg = Message.obtain(null, RootDisplayDaemon.CMD_SNAPSHOT).apply {
                replyTo = replyMessenger
                data = Bundle().apply {
                    putString("pkg", pkg)
                    putParcelable("pfd", pfd)
                }
            }
            target.send(msg)
            // Close our copy after Binder duplicates the FD
            runCatching { pfd.close() }
            pfd = null
            val finished = latch.await(2200L, TimeUnit.MILLISECONDS)
            val ok = finished && snapshotOk.remove(pkg) == true
            if (ok && outFile.exists() && outFile.length() > 512L) {
                BitmapFactory.decodeFile(outFile.absolutePath)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            snapshotLatches.remove(pkg)
            snapshotOk.remove(pkg)
            runCatching { pfd?.close() }
            runCatching { outFile.delete() }
        }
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
        runCatching { daemonProcess?.destroyForcibly() }
        daemonProcess = null
        main.removeCallbacksAndMessages(null)
    }
}
