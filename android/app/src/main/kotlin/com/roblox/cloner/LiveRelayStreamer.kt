package com.roblox.cloner

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Each request has an identity, even if a viewer reopens the same clone.
 * A slow capture cannot keep an old request alive or overlap its replacement. */
internal class PreviewWorker<T : Any>(
    private val schedule: (Long, () -> Unit) -> Unit,
    private val capture: (T) -> Long,
) {
    @Volatile var current: T? = null
        private set

    fun start(request: T) {
        current = request
        enqueue(request, 0)
    }

    fun stop() {
        current = null
    }

    private fun enqueue(request: T, delayMs: Long) {
        schedule(delayMs) {
            if (current !== request) return@schedule
            val next = try {
                capture(request)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@schedule
            } catch (_: Exception) {
                // One transient capture or encoding failure must not end a watch.
                1000L
            }
            if (current === request) enqueue(request, next)
        }
    }
}

/**
 * Private On-Demand Live Device Preview Streamer.
 * - Nothing connects until the user enables website preview for this app session.
 * - With no WebSocket relay, poll the verified website for the current viewer.
 * - Only the current authorized viewer can request frames from hosted clone displays.
 * - There is no screen capture or clone polling while no viewer is connected.
 */
object LiveRelayStreamer {
    private const val MAX_OUTBOUND_QUEUE_BYTES = 262_144L
    private const val HTTPS_PATH = "/api/live-preview"
    // Leave room under 128 KiB for metadata normalization by the website.
    private const val MAX_PACKET_BYTES = 128 * 1024 - 256

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
    private val httpsClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .callTimeout(9, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private val controlExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ReLifeLiveCtrl").apply { isDaemon = true }
    }
    private val captureExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ReLifeLiveCapture").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    @Volatile private var appCtx: Context? = null
    @Volatile private var grant: Grant? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var optedIn = false
    private var reconnectAttempts: Int = 0
    private val captureWorker = PreviewWorker<Watch>(
        schedule = { delay, task -> captureExec.schedule({ task() }, delay, TimeUnit.MILLISECONDS) },
        capture = { watch -> captureNext(watch) },
    )
    private val httpsWorker = PreviewWorker<HttpsSession>(
        schedule = { delay, task -> captureExec.schedule({ task() }, delay, TimeUnit.MILLISECONDS) },
        capture = { session -> httpsNext(session) },
    )
    private var heartbeat: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null
    // The capture thread also enforces this limit across a grant refresh.
    private var earliestFrameMs = 0L

    internal class Grant private constructor(val url: String, val token: String, val label: String) {
        val https get() = url.startsWith("https://")

        companion object {
            fun from(url: String, token: String, label: String, baseUrl: String = ""): Grant? {
                if (token.isBlank()) return null
                val endpoint = if (url == HTTPS_PATH) {
                    // Only the exact relative endpoint may receive this bearer token.
                    val site = baseUrl.toHttpUrlOrNull() ?: return null
                    if (!site.isHttps || site.username.isNotEmpty() || site.password.isNotEmpty()) return null
                    site.resolve(HTTPS_PATH)?.toString() ?: return null
                } else {
                    url.trim().trimEnd('/').takeIf { it.startsWith("wss://") } ?: return null
                }
                return Grant(endpoint, token.trim(), label.trim().take(80).ifBlank { "Cloud Phone" })
            }
        }
    }

    @Synchronized
    internal fun configure(ctx: Context, next: Grant) {
        if (!hostActive()) {
            stop()
            return
        }
        // LicenseManager stops the old room before changing keys. A routine
        // token refresh for this same license needn't disconnect a live socket.
        val reuse = grant?.url == next.url &&
            (socket != null || (httpsWorker.current != null && grant?.token == next.token))
        appCtx = ctx.applicationContext
        grant = next
        if (reuse) return
        if (optedIn) startTransport()
    }

    @Synchronized
    fun setWebPreview(enabled: Boolean): Boolean {
        if (!enabled || grant == null || !hostActive()) {
            optedIn = false
            disconnect()
            return false
        }
        if (!optedIn) {
            optedIn = true
            startTransport()
        }
        return webPreviewEnabled()
    }

    fun webPreviewEnabled() = optedIn && hostActive() && grant != null

    private fun startTransport() {
        val next = grant ?: return
        reconnectAttempts = 0
        disconnect()
        if (next.https) {
            httpsWorker.start(HttpsSession(next))
            return
        }
        // Even the first OkHttp/TLS initialization stays off Flutter's main
        // thread and outside the result of the license check.
        reconnectFuture = controlExec.schedule({ connectNow() }, 0L, TimeUnit.MILLISECONDS)
    }

    private fun hostActive() = LicenseManager.isLicensedInSession() && LiveDashboard.attached()
    private fun available() = webPreviewEnabled()

    @Synchronized
    fun stop() {
        optedIn = false
        grant = null
        appCtx = null
        disconnect()
    }

    private fun disconnect() {
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        heartbeat?.cancel(false)
        heartbeat = null
        captureWorker.stop()
        httpsWorker.current?.call?.cancel()
        httpsWorker.stop()
        val cur = socket
        socket = null
        // Cancel drops queued frames when the host or license changes.
        runCatching { cur?.cancel() }
    }

    @Synchronized
    private fun connectNow() {
        val current = grant ?: return
        if (current.https || socket != null || !available()) return
        reconnectFuture?.cancel(false)
        reconnectFuture = null

        val encodedToken = URLEncoder.encode(current.token, "UTF-8")
        val fullUrl = "${current.url}/ws/device?token=$encodedToken"
        val req = runCatching { Request.Builder().url(fullUrl).build() }.getOrNull() ?: return

        socket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    started(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                    receive(webSocket, msg)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    handleDisconnect(webSocket, code)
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
        disconnect()

        // Do not retry on unauthorized token (4001) or replaced session (4002)
        if (code == 4001 || code == 4002 || grant == null || !available()) return stop()

        reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(6)
        val delaySec = when (reconnectAttempts) {
            1 -> 5L
            2 -> 12L
            3 -> 25L
            else -> 45L
        }
        reconnectFuture = controlExec.schedule({ connectNow() }, delaySec, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun started(ws: WebSocket) {
        if (socket !== ws || !available()) {
            ws.close(1000, "No active session")
            return
        }
        reconnectAttempts = 0
        heartbeat?.cancel(false)
        heartbeat = controlExec.scheduleAtFixedRate({
            synchronized(this) {
                if (socket === ws && !available()) stop()
            }
        }, 20L, 20L, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun receive(ws: WebSocket, msg: JSONObject) {
        if (socket !== ws) return
        if (!available()) return stop()
        val command = msg.optString("cmd")
        if (command == "stop") return captureWorker.stop()
        if (command != "start" && command != "focus") return
        if (msg.optInt("viewers", 0) <= 0) return captureWorker.stop()
        if (command == "focus" && captureWorker.current?.socket !== ws) return
        captureWorker.start(Watch(ws, msg.optString("focusPkg").trim()))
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
            if (!pkg.startsWith("com.roblox.") || pkg == "com.roblox.client" || item["isClonedByUs"] != true) continue
            val displayId = activeDisplays[pkg]
            if (displayId == null || displayId <= 0 || !LiveDashboard.hosting(pkg)) continue
            val slot = (item["slotNumber"] as? Number)?.toInt() ?: (idx + 1)
            val label = item["label"]?.toString()?.trim()?.take(80)?.ifBlank { "Roblox $slot" } ?: "Roblox $slot"
            val acct = runCatching { RobloxAccountChecker.getCached(pkg) }.getOrNull()
            val username = acct?.username?.trim()?.take(80).orEmpty()
            val status = when (acct?.state) {
                RobloxAccountChecker.LoginState.LOGGED_OUT -> "LOGGED OUT"
                else -> "LIVE"
            }
            list.add(CloneMeta(pkg = pkg, displayId = displayId, slot = slot, label = label, username = username, status = status))
        }
        return list.sortedBy { it.slot }.take(9)
    }

    private fun metadata(clones: List<CloneMeta>): JSONArray {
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
        return arr
    }

    private fun sendCloneMetadata(watch: Watch, clones: List<CloneMeta>) {
        val payload = JSONObject().apply {
            put("type", "clones")
            put("deviceLabel", grant?.label)
            put("clones", metadata(clones))
        }
        synchronized(this) {
            if (current(watch) && clones.all(::stillHosted)) watch.socket.send(payload.toString())
        }
    }

    /** The website grants one short viewer lease. Polling alone never asks
     * Android for a bitmap. Every response replaces the preceding lease. */
    internal class HttpsSession(val grant: Grant) {
        var call: Call? = null
        var id = ""
            private set
        var focusPkg = ""
            private set
        private var roundRobin = 0
        private var lastReply = 0L
        private var failures = 0

        fun watching(now: Long) = id.isNotEmpty() && now - lastReply in 0L..8000L

        fun update(viewer: String, focus: String, now: Long, sentFrame: Boolean): Long {
            failures = 0
            lastReply = now
            val next = viewer.takeIf { it.matches(Regex("[a-fA-F0-9]{32}")) }.orEmpty()
            if (next != id) roundRobin = 0
            id = next
            focusPkg = if (next.isEmpty()) "" else focus
            return if (next.isEmpty()) 6000L else if (sentFrame) 2000L else 0L
        }

        fun nextIndex(packages: List<String>): Int? {
            if (id.isEmpty() || packages.isEmpty()) return null
            if (focusPkg.isNotEmpty()) return packages.indexOf(focusPkg).takeIf { it >= 0 }
            val index = roundRobin % packages.size
            roundRobin = (index + 1) % packages.size
            return index
        }

        fun failed(): Long {
            id = ""
            focusPkg = ""
            failures = (failures + 1).coerceAtMost(4)
            return (6000L shl (failures - 1)).coerceAtMost(30_000L)
        }
    }

    private fun current(session: HttpsSession) =
        httpsWorker.current === session && available() && grant?.token == session.grant.token

    private fun httpsNext(session: HttpsSession): Long {
        if (!current(session)) return 6000L
        return try {
            val now = android.os.SystemClock.elapsedRealtime()
            val frame = session.watching(now)
            if (frame && now < earliestFrameMs) return earliestFrameMs - now
            val body = if (frame) frameRequest(session) else JSONObject().put("action", "poll")
            val request = Request.Builder().url(session.grant.url)
                .header("Authorization", "Bearer ${session.grant.token}")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = httpsClient.newCall(request)
            synchronized(this) {
                if (!current(session)) return 6000L
                if (frame) earliestFrameMs = android.os.SystemClock.elapsedRealtime() + 2000L
                session.call = call
            }
            call.execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    synchronized(this) { if (current(session)) stop() }
                    return 6000L
                }
                if (!response.isSuccessful) return session.failed()
                val data = JSONObject(response.body?.string().orEmpty())
                if (!current(session) || !data.optBoolean("ok")) return session.failed()
                val watch = data.optJSONObject("watch")
                session.update(watch?.optString("id").orEmpty(), watch?.optString("focusPkg").orEmpty(),
                    android.os.SystemClock.elapsedRealtime(), frame)
            }
        } catch (_: Exception) {
            session.failed()
        } finally {
            synchronized(this) { session.call = null }
        }
    }

    private fun frameRequest(session: HttpsSession): JSONObject {
        val clones = appCtx?.let(::buildCloneInfoList).orEmpty()
        val clone = session.nextIndex(clones.map { it.pkg })?.let { clones[it] }
        var packet = ""
        val ctx = appCtx
        if (ctx != null && clone != null && current(session) && stillHosted(clone) &&
            session.watching(android.os.SystemClock.elapsedRealtime())) {
            val bmp = RootDisplayClient.captureLiveFrame(ctx, clone.pkg)
            if (bmp != null) {
                val focused = session.focusPkg.isNotEmpty()
                val bytes = encodeFrame(bmp, if (focused) 480 else 320, 52, clone, MAX_PACKET_BYTES)
                if (bytes != null && current(session) && stillHosted(clone)) {
                    packet = Base64.encodeToString(bytes, Base64.NO_WRAP)
                }
            }
        }
        val active = clones.filter(::stillHosted)
        return JSONObject().apply {
            put("action", "frame")
            put("id", session.id)
            put("clones", metadata(active))
            put("packet", if (clone != null && clone in active) packet else "")
        }
    }

    private class Watch(val socket: WebSocket, val focusPkg: String) {
        var roundRobin = 0
        var announced: List<CloneMeta>? = null
        var lastMetadata = 0L
    }

    private fun current(watch: Watch) =
        watch === captureWorker.current && watch.socket === socket && available()

    private fun stillHosted(clone: CloneMeta) =
        clone.displayId > 0 && LiveDashboard.hosting(clone.pkg) &&
            RootDisplayClient.displayIds[clone.pkg] == clone.displayId

    // The final eligibility check and enqueue share a lock with stop, focus,
    // license changes and socket replacement. Never hold it during a capture.
    @Synchronized
    private fun emit(watch: Watch, clone: CloneMeta, packet: ByteArray) {
        if (current(watch) && stillHosted(clone)) watch.socket.send(packet.toByteString())
    }

    private fun captureNext(watch: Watch): Long {
        if (!current(watch)) return 1000L
        val ctx = appCtx ?: return 1000L
        if (watch.socket.queueSize() > MAX_OUTBOUND_QUEUE_BYTES) return 150L
        val started = android.os.SystemClock.elapsedRealtime()
        val clones = buildCloneInfoList(ctx)
        if (clones != watch.announced || started - watch.lastMetadata >= 6000L) {
            sendCloneMetadata(watch, clones)
            watch.announced = clones
            watch.lastMetadata = started
        }
        // A viewer can wait for a clone to open. Never substitute the phone screen.
        if (clones.isEmpty()) return 1000L
        val focus = clones.firstOrNull { it.pkg == watch.focusPkg }
        val clone = focus ?: clones[watch.roundRobin % clones.size]
        if (focus == null) watch.roundRobin = (watch.roundRobin + 1) % clones.size
        if (!current(watch) || !stillHosted(clone)) return 250L
        val bmp = RootDisplayClient.captureLiveFrame(ctx, clone.pkg)
        if (bmp != null) {
            val packet = if (focus != null) encodeFrame(bmp, 640, 66, clone)
                else encodeFrame(bmp, 380, 56, clone)
            if (packet != null) emit(watch, clone, packet)
        }
        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        val interval = if (focus != null) 150L else if (clones.size <= 2) 220L else 170L
        return (interval - elapsed).coerceAtLeast(35L)
    }

    private fun encodeFrame(
        bmp: Bitmap,
        maxWidth: Int,
        quality: Int,
        meta: CloneMeta,
        maxBytes: Int = 480_000,
    ): ByteArray? {
        var scaled: Bitmap? = null
        try {
            if (!available() || !stillHosted(meta)) return null
            val srcW = bmp.width
            val srcH = bmp.height
            if (srcW <= 0 || srcH <= 0) return null
            val targetBmp = if (srcW > maxWidth) {
                val targetH = ((srcH.toLong() * maxWidth) / srcW).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, maxWidth, targetH, true).also { scaled = it }
            } else {
                bmp
            }
            val jpegOut = ByteArrayOutputStream(28_000)
            if (!targetBmp.compress(Bitmap.CompressFormat.JPEG, quality, jpegOut)) return null
            val jpegBytes = jpegOut.toByteArray()
            if (jpegBytes.isEmpty()) return null

            val headerJson = JSONObject().apply {
                put("pkg", meta.pkg)
                put("slot", meta.slot)
                put("label", meta.label)
                put("username", meta.username)
                put("status", meta.status)
                put("w", targetBmp.width)
                put("h", targetBmp.height)
            }.toString().toByteArray(Charsets.UTF_8)

            if (4 + headerJson.size + jpegBytes.size > maxBytes) return null
            val packet = ByteArray(4 + headerJson.size + jpegBytes.size)
            ByteBuffer.wrap(packet, 0, 4).putInt(headerJson.size)
            System.arraycopy(headerJson, 0, packet, 4, headerJson.size)
            System.arraycopy(jpegBytes, 0, packet, 4 + headerJson.size, jpegBytes.size)

            return packet
        } catch (_: Throwable) {
            // Ignore transient frame encoding failures
            return null
        } finally {
            if (scaled != null && scaled !== bmp) runCatching { scaled?.recycle() }
            runCatching { bmp.recycle() }
        }
    }

    private data class CloneMeta(
        val pkg: String,
        val displayId: Int,
        val slot: Int,
        val label: String,
        val username: String,
        val status: String,
    )
}
