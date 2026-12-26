package com.roblox.cloner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Private On-Demand Live Device Preview Streamer.
 * - Connects strictly to THIS dedicated license key's HMAC-authorized room on the Bot-Hosting relay.
 * - Sends 0 video frames (0 CPU / 0 bandwidth) when no viewer is watching on the website/app.
 * - Wakes up immediately when the key owner taps "Watch Live Preview" in My Device,
 *   streaming moving JPEG frames (grid 3-4 FPS / focused clone 6-7 FPS) directly to the relay
 *   with ZERO Vercel streaming cost.
 */
object LiveRelayStreamer {
    private const val MAX_OUTBOUND_QUEUE_BYTES = 262_144L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val controlExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ReLifeLiveCtrl").apply { isDaemon = true }
    }
    private val captureExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ReLifeLiveCapture").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    @Volatile private var appCtx: Context? = null
    @Volatile private var relayUrl: String = ""
    @Volatile private var deviceToken: String = ""
    @Volatile private var deviceLabel: String = "Cloud Phone"
    @Volatile private var socket: WebSocket? = null
    @Volatile private var streaming: Boolean = false
    @Volatile private var focusPkg: String = ""
    @Volatile private var reconnectAttempts: Int = 0
    private val captureRunning = AtomicBoolean(false)
    private var metadataFuture: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null

    @Synchronized
    fun configure(ctx: Context, url: String, token: String, label: String) {
        // A verification request can finish after an idle dashboard has exited.
        if (!LiveDashboard.attached() && !RejoinerEngine.isRunning()) {
            stop()
            return
        }
        val cleanUrl = url.trim().trimEnd('/')
        val cleanToken = token.trim()
        if (!cleanUrl.startsWith("wss://") || cleanToken.isBlank()) {
            stop()
            return
        }
        val unchanged = cleanUrl == relayUrl && cleanToken == deviceToken && socket != null
        appCtx = ctx.applicationContext
        relayUrl = cleanUrl
        deviceToken = cleanToken
        if (label.isNotBlank()) deviceLabel = label.trim().take(80)
        if (unchanged) return

        reconnectAttempts = 0
        disconnectSocketOnly()
        connectNow()
    }

    @Synchronized
    fun stop() {
        streaming = false
        focusPkg = ""
        relayUrl = ""
        deviceToken = ""
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        metadataFuture?.cancel(false)
        metadataFuture = null
        disconnectSocketOnly()
    }

    private fun disconnectSocketOnly() {
        val cur = socket
        socket = null
        streaming = false
        runCatching { cur?.close(1000, "Reconfiguring") }
    }

    @Synchronized
    private fun connectNow() {
        val url = relayUrl
        val token = deviceToken
        if (!url.startsWith("wss://") || token.isBlank() || !LicenseManager.isLicensedInSession()) return
        reconnectFuture?.cancel(false)
        reconnectFuture = null

        val encodedToken = runCatching { URLEncoder.encode(token, "UTF-8") }.getOrDefault(token)
        val fullUrl = "$url/ws/device?token=$encodedToken"
        val req = Request.Builder().url(fullUrl).build()

        socket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (socket !== webSocket) {
                        webSocket.close(1000, "Stale socket")
                        return
                    }
                    reconnectAttempts = 0
                    sendCloneMetadata(webSocket)
                    startMetadataHeartbeat()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (socket !== webSocket) return
                    val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                    when (msg.optString("cmd")) {
                        "start" -> {
                            focusPkg = msg.optString("focusPkg", "").trim()
                            streaming = true
                            sendCloneMetadata(webSocket)
                            ensureCaptureLoop()
                        }
                        "focus" -> {
                            focusPkg = msg.optString("focusPkg", "").trim()
                            if (streaming) ensureCaptureLoop()
                        }
                        "stop" -> {
                            streaming = false
                            focusPkg = ""
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    handleDisconnect(webSocket, code)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    handleDisconnect(webSocket, 0)
                }
            },
        )
    }

    @Synchronized
    private fun handleDisconnect(closedSocket: WebSocket, code: Int) {
        if (socket !== closedSocket) return
        socket = null
        streaming = false
        metadataFuture?.cancel(false)
        metadataFuture = null

        // Do not retry on unauthorized token (4001) or replaced session (4002)
        if (code == 4001 || code == 4002 || relayUrl.isBlank() || deviceToken.isBlank()) return
        if (!LicenseManager.isLicensedInSession()) return

        reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(6)
        val delaySec = when (reconnectAttempts) {
            1 -> 5L
            2 -> 12L
            3 -> 25L
            else -> 45L
        }
        reconnectFuture?.cancel(false)
        reconnectFuture = controlExec.schedule({ connectNow() }, delaySec, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun startMetadataHeartbeat() {
        metadataFuture?.cancel(false)
        metadataFuture = controlExec.scheduleAtFixedRate(
            {
                val ws = socket ?: return@scheduleAtFixedRate
                if (!LicenseManager.isLicensedInSession()) {
                    stop()
                    return@scheduleAtFixedRate
                }
                sendCloneMetadata(ws)
            },
            20L,
            20L,
            TimeUnit.SECONDS,
        )
    }

    private fun buildCloneInfoList(ctx: Context): List<CloneMeta> {
        val activeDisplays = RootDisplayClient.displayIds
        if (activeDisplays.isEmpty()) return emptyList()
        val installed = runCatching {
            RobloxInspector.listInstalledClones(ctx, forStatus = true)
        }.getOrDefault(emptyList())
        val list = mutableListOf<CloneMeta>()
        for ((idx, item) in installed.withIndex()) {
            val pkg = item["pkg"]?.toString().orEmpty()
            if (pkg.isBlank()) continue
            val displayId = activeDisplays[pkg]
            if (displayId == null || displayId <= 0) continue
            val slot = (item["slotIndex"] as? Number)?.toInt() ?: (idx + 1)
            val label = item["label"]?.toString()?.ifBlank { "Roblox $slot" } ?: "Roblox $slot"
            val acct = runCatching { RobloxAccountChecker.getCached(pkg) }.getOrNull()
            val username = acct?.username?.takeIf { it.isNotBlank() }.orEmpty()
            val status = when (acct?.state) {
                RobloxAccountChecker.LoginState.LOGGED_OUT -> "LOGGED OUT"
                else -> "LIVE"
            }
            list.add(CloneMeta(pkg = pkg, slot = slot, label = label, username = username, status = status))
        }
        return list.sortedBy { it.slot }
    }

    private fun sendCloneMetadata(ws: WebSocket) {
        val ctx = appCtx ?: return
        val clones = buildCloneInfoList(ctx)
        val arr = JSONArray()
        for (c in clones) {
            arr.put(
                JSONObject().apply {
                    put("pkg", c.pkg)
                    put("slot", c.slot)
                    put("label", c.label)
                    put("username", c.username)
                    put("status", c.status)
                },
            )
        }
        val payload = JSONObject().apply {
            put("type", "clones")
            put("deviceLabel", deviceLabel)
            put("clones", arr)
        }
        runCatching { ws.send(payload.toString()) }
    }

    private fun ensureCaptureLoop() {
        if (!captureRunning.compareAndSet(false, true)) return
        captureExec.execute {
            try {
                var rrIndex = 0
                var lastMetaMs = 0L
                while (streaming && socket != null && LicenseManager.isLicensedInSession()) {
                    val ws = socket ?: break
                    val ctx = appCtx ?: break

                    if (ws.queueSize() > MAX_OUTBOUND_QUEUE_BYTES) {
                        Thread.sleep(150L)
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastMetaMs >= 6000L) {
                        sendCloneMetadata(ws)
                        lastMetaMs = now
                    }

                    val activeClones = buildCloneInfoList(ctx)
                    val targetFocus = focusPkg
                    if (activeClones.isEmpty()) {
                        // No virtual clones open yet -> stream main device screen at ~2 FPS
                        val bmp = captureMainScreen(ctx)
                        if (bmp != null) {
                            sendBitmapFrame(
                                ws = ws,
                                bmp = bmp,
                                maxWidth = 420,
                                quality = 55,
                                meta = CloneMeta(
                                    pkg = "main_screen",
                                    slot = 0,
                                    label = deviceLabel,
                                    username = "",
                                    status = "DEVICE SCREEN",
                                ),
                            )
                        }
                        Thread.sleep(450L)
                        continue
                    }

                    val focusedClone = targetFocus.takeIf { it.isNotBlank() }?.let { fp ->
                        activeClones.firstOrNull { it.pkg == fp }
                    }
                    if (focusedClone != null) {
                        val t0 = System.currentTimeMillis()
                        val bmp = RootDisplayClient.captureLiveFrame(ctx, focusedClone.pkg)
                        if (bmp != null) {
                            sendBitmapFrame(ws, bmp, maxWidth = 640, quality = 66, meta = focusedClone)
                        }
                        val elapsed = System.currentTimeMillis() - t0
                        val sleepMs = (150L - elapsed).coerceIn(35L, 180L)
                        Thread.sleep(sleepMs)
                    } else {
                        val clone = activeClones[rrIndex % activeClones.size]
                        rrIndex = (rrIndex + 1) % activeClones.size
                        val t0 = System.currentTimeMillis()
                        val bmp = RootDisplayClient.captureLiveFrame(ctx, clone.pkg)
                        if (bmp != null) {
                            sendBitmapFrame(ws, bmp, maxWidth = 380, quality = 56, meta = clone)
                        }
                        val elapsed = System.currentTimeMillis() - t0
                        val targetInterval = if (activeClones.size <= 2) 220L else 170L
                        val sleepMs = (targetInterval - elapsed).coerceIn(30L, 260L)
                        Thread.sleep(sleepMs)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
                // Keep app resilient
            } finally {
                captureRunning.set(false)
            }
        }
    }

    private fun captureMainScreen(ctx: Context): Bitmap? {
        if (!RobloxInspector.isRootAvailable()) return null
        val tmp = File(ctx.cacheDir, "relife_maincap.png")
        return try {
            RobloxInspector.execRoot("screencap -p '${tmp.absolutePath}'", timeoutSec = 3L)
            if (tmp.exists() && tmp.length() > 512L) {
                BitmapFactory.decodeFile(tmp.absolutePath)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun sendBitmapFrame(
        ws: WebSocket,
        bmp: Bitmap,
        maxWidth: Int,
        quality: Int,
        meta: CloneMeta,
    ) {
        var scaled: Bitmap? = null
        try {
            val srcW = bmp.width
            val srcH = bmp.height
            if (srcW <= 0 || srcH <= 0) return
            val targetBmp = if (srcW > maxWidth) {
                val targetH = ((srcH.toLong() * maxWidth) / srcW).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, maxWidth, targetH, true).also { scaled = it }
            } else {
                bmp
            }
            val jpegOut = ByteArrayOutputStream(28_000)
            targetBmp.compress(Bitmap.CompressFormat.JPEG, quality, jpegOut)
            val jpegBytes = jpegOut.toByteArray()
            if (jpegBytes.isEmpty() || jpegBytes.size > 480_000) return

            val headerJson = JSONObject().apply {
                put("pkg", meta.pkg)
                put("slot", meta.slot)
                put("label", meta.label)
                put("username", meta.username)
                put("status", meta.status)
                put("w", targetBmp.width)
                put("h", targetBmp.height)
            }.toString().toByteArray(Charsets.UTF_8)

            val packet = ByteArray(4 + headerJson.size + jpegBytes.size)
            ByteBuffer.wrap(packet, 0, 4).putInt(headerJson.size)
            System.arraycopy(headerJson, 0, packet, 4, headerJson.size)
            System.arraycopy(jpegBytes, 0, packet, 4 + headerJson.size, jpegBytes.size)

            ws.send(packet.toByteString(0, packet.size))
        } catch (_: Throwable) {
            // Ignore transient frame encoding failures
        } finally {
            if (scaled != null && scaled !== bmp) runCatching { scaled?.recycle() }
            runCatching { bmp.recycle() }
        }
    }

    private data class CloneMeta(
        val pkg: String,
        val slot: Int,
        val label: String,
        val username: String,
        val status: String,
    )
}
