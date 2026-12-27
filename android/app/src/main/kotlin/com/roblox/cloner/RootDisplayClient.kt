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
        fun onRotation(pkg: String, displayId: Int, rotation: Int)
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
                val cur = displayIds[pkg]
                if (displayId <= 0 || cur == null || cur == displayId) {
                    displayIds.remove(pkg)
                    listener?.onError(pkg, detail.ifBlank { "Root display launch failed." })
                }
            }
            RootDisplayDaemon.EV_CLOSED -> {
                val cur = displayIds[pkg]
                if (cur != null && (displayId <= 0 || cur == displayId)) {
                    displayIds.remove(pkg)
                    listener?.onClosed(pkg)
                }
            }
            RootDisplayDaemon.EV_ROTATION -> {
                val rotation = b.getInt("rotation", -1)
                if (rotation in 0..3 && displayIds[pkg] == displayId) {
                    listener?.onRotation(pkg, displayId, rotation)
                }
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
            runCatching { regLatch?.await(12, TimeUnit.SECONDS) }
            return isConnected()
        }
        return try {
            lastError = ""
            runCatching { daemonProcess?.destroyForcibly() }
            daemonProcess = null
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

            val ok = latch.await(12, TimeUnit.SECONDS) && isConnected()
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
                    else -> "Daemon alive (no output) — did not register in 12s."
                }
                if (exitCode != null) daemonProcess = null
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
        val displayId = displayIds[pkg]?.takeIf { it > 0 } ?: return
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_TOUCH).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putInt("displayId", displayId)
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

    fun cancelInput(pkg: String) {
        touch(pkg, "cancel", 0, 0f, 0f)
    }

    fun sendText(pkg: String, text: String, enter: Boolean, complete: ((String) -> Unit)? = null): Boolean {
        val target = daemon ?: return false
        val displayId = displayIds[pkg]?.takeIf { it > 0 } ?: return false
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_TEXT).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putInt("displayId", displayId)
                putString("text", text)
                putBoolean("enter", enter)
            }
        }
        // A per-request reply prevents a late acknowledgement from clearing the next draft.
        val finished = AtomicBoolean(false)
        val timeout = Runnable {
            if (finished.compareAndSet(false, true)) complete?.invoke("timeout")
        }
        if (complete != null) {
            msg.replyTo = Messenger(Handler(Looper.getMainLooper()) { reply ->
                if (reply.what == RootDisplayDaemon.EV_TEXT_RESULT &&
                    reply.data.getInt("displayId") == displayId && reply.data.getString("pkg") == pkg &&
                    finished.compareAndSet(false, true)) {
                    main.removeCallbacks(timeout)
                    complete(reply.data.getString("message") ?: "unavailable")
                }
                true
            })
        }
        return runCatching {
            target.send(msg)
            if (complete != null) main.postDelayed(timeout, 4000)
            true
        }.getOrDefault(false)
    }

    fun sendKey(pkg: String, keyCode: Int, metaState: Int = 0, action: Int = -1): Boolean {
        val target = daemon ?: return false
        val displayId = displayIds[pkg]?.takeIf { it > 0 } ?: return false
        val msg = Message.obtain(null, RootDisplayDaemon.CMD_KEY).apply {
            data = Bundle().apply {
                putString("pkg", pkg)
                putInt("displayId", displayId)
                putInt("keyCode", keyCode)
                putInt("metaState", metaState)
                putInt("action", action)
            }
        }
        return runCatching { target.send(msg); true }.getOrDefault(false)
    }

    private val clipboardReqSeq = java.util.concurrent.atomic.AtomicInteger(1)

    /**
     * Reads the system clipboard through the UID-1000 RootDisplayDaemon via reflected
     * `IClipboard.getPrimaryClip` (version-safe across Android 9–15, never calls `clearPrimaryClip`).
     */
    fun readClipboard(ctx: Context? = null): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return ""
        val target = daemon ?: if (ctx != null && ensureStarted(ctx)) daemon else null
        target ?: return ""
        val reqId = clipboardReqSeq.incrementAndGet()
        val latch = CountDownLatch(1)
        var out = ""
        val response = Messenger(Handler(Looper.getMainLooper()) { reply ->
            if (reply.what == RootDisplayDaemon.EV_CLIPBOARD_RESULT &&
                reply.data.getInt("displayId", -1) == reqId
            ) {
                out = reply.data.getString("message").orEmpty().trim()
                latch.countDown()
            }
            true
        })
        return try {
            val msg = Message.obtain(null, RootDisplayDaemon.CMD_READ_CLIPBOARD).apply {
                replyTo = response
                data = Bundle().apply {
                    putInt("requestId", reqId)
                }
            }
            target.send(msg)
            latch.await(1500L, TimeUnit.MILLISECONDS)
            out
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun clearClipboard() {
        val target = daemon ?: return
        runCatching { target.send(Message.obtain(null, RootDisplayDaemon.CMD_CLEAR_CLIPBOARD)) }
    }

    fun captureSnapshot(ctx: Context, pkg: String): Bitmap? {
        // Results are delivered on the main looper. Never wait for one from that looper.
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val target = daemon ?: return null
        val displayId = displayIds[pkg]?.takeIf { it > 0 } ?: return null
        fun canCapture() = LiveDashboard.focusedPkg != pkg && daemon === target && displayIds[pkg] == displayId
        if (!canCapture()) return null
        val latch = CountDownLatch(1)
        if (snapshotLatches.putIfAbsent(pkg, latch) != null) return null
        var file: File? = null
        return try {
            // A late result after a timeout belongs only to this request, never the next one.
            val ok = AtomicBoolean(false)
            val response = Messenger(Handler(Looper.getMainLooper()) { result ->
                if (result.what == RootDisplayDaemon.EV_SNAPSHOT && result.data.getString("pkg") == pkg) {
                    ok.set(result.data.getBoolean("ok", false))
                    latch.countDown()
                }
                true
            })
            val outFile = File.createTempFile("vcap_", ".png", ctx.cacheDir)
            file = outFile
            ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_WRITE_ONLY).use { pfd ->
                if (!canCapture()) return null
                val msg = Message.obtain(null, RootDisplayDaemon.CMD_SNAPSHOT).apply {
                    replyTo = response
                    data = Bundle().apply {
                        putString("pkg", pkg)
                        putInt("displayId", displayId)
                        putParcelable("pfd", pfd)
                    }
                }
                target.send(msg)
            }
            if (!latch.await(2200L, TimeUnit.MILLISECONDS) || !ok.get() || !canCapture() || outFile.length() <= 512L) {
                return null
            }
            val bitmap = BitmapFactory.decodeFile(outFile.absolutePath) ?: return null
            if (canCapture()) bitmap else {
                bitmap.recycle()
                null
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { file?.delete() }
            snapshotLatches.remove(pkg, latch)
        }
    }

    /**
     * Captures a live frame from any active virtual display (including focused clones)
     * for the on-demand remote Live Preview streamer. Runs strictly off the main thread.
     */
    fun captureLiveFrame(ctx: Context, pkg: String): Bitmap? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val target = daemon ?: return null
        val displayId = displayIds[pkg]?.takeIf { it > 0 } ?: return null
        val latch = CountDownLatch(1)
        if (snapshotLatches.putIfAbsent(pkg, latch) != null) return null
        var file: File? = null
        return try {
            val ok = AtomicBoolean(false)
            val response = Messenger(Handler(Looper.getMainLooper()) { result ->
                if (result.what == RootDisplayDaemon.EV_SNAPSHOT && result.data.getString("pkg") == pkg) {
                    ok.set(result.data.getBoolean("ok", false))
                    latch.countDown()
                }
                true
            })
            val outFile = File.createTempFile("lframe_", ".png", ctx.cacheDir)
            file = outFile
            ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_WRITE_ONLY).use { pfd ->
                if (daemon !== target || displayIds[pkg] != displayId) return null
                val msg = Message.obtain(null, RootDisplayDaemon.CMD_SNAPSHOT).apply {
                    replyTo = response
                    data = Bundle().apply {
                        putString("pkg", pkg)
                        putInt("displayId", displayId)
                        putParcelable("pfd", pfd)
                    }
                }
                target.send(msg)
            }
            if (!latch.await(1500L, TimeUnit.MILLISECONDS) || !ok.get() || outFile.length() <= 512L) {
                return null
            }
            BitmapFactory.decodeFile(outFile.absolutePath)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { file?.delete() }
            snapshotLatches.remove(pkg, latch)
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
