package com.roblox.cloner

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Standalone, license-gated Auto-Rejoiner engine for ReLife.
 * Monitors each installed Roblox/Delta clone independently:
 * - Relaunches ONLY closed/crashed clones with anti-lag stagger delay.
 * - Optional CPU-tick freeze detection via `/proc/<pid>/stat` (kills & relaunches ONLY the frozen clone).
 * - Optional auto-tiling before launch, Discord Webhook alerts, and boot auto-start.
 */
object RejoinerEngine {
    private const val PREF_NAME = "relife_rejoiner_cfg"
    private const val KEY_CONFIG_JSON = "config_json"

    data class Config(
        val targetPlaceId: String = "",
        val privateServerUrl: String = "",
        val autoStartOnBoot: Boolean = true,
        val autoTileOnLaunch: Boolean = true,
        val antiFreezeEnabled: Boolean = true,
        val autoRelaunchCrashed: Boolean = true,
        val autoUpdateClones: Boolean = false,
        val keepAwake: Boolean = true,
        val fpsOptimization: Boolean = true,
        val webhookEnabled: Boolean = false,
        val webhookUrl: String = "",
        val staggerDelaySec: Int = 15,
        val startupGraceSec: Int = 180,
        val checkIntervalSec: Int = 20
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("targetPlaceId", targetPlaceId)
            put("privateServerUrl", privateServerUrl)
            put("autoStartOnBoot", autoStartOnBoot)
            put("autoTileOnLaunch", autoTileOnLaunch)
            put("antiFreezeEnabled", antiFreezeEnabled)
            put("autoRelaunchCrashed", autoRelaunchCrashed)
            put("autoUpdateClones", autoUpdateClones)
            put("keepAwake", keepAwake)
            put("fpsOptimization", fpsOptimization)
            put("webhookEnabled", webhookEnabled)
            put("webhookUrl", webhookUrl)
            put("staggerDelaySec", staggerDelaySec.coerceIn(5, 60))
            put("startupGraceSec", startupGraceSec.coerceIn(45, 360))
            put("checkIntervalSec", checkIntervalSec.coerceIn(10, 60))
        }

        fun toMap(): Map<String, Any?> = mapOf(
            "targetPlaceId" to targetPlaceId,
            "privateServerUrl" to privateServerUrl,
            "autoStartOnBoot" to autoStartOnBoot,
            "autoTileOnLaunch" to autoTileOnLaunch,
            "antiFreezeEnabled" to antiFreezeEnabled,
            "autoRelaunchCrashed" to autoRelaunchCrashed,
            "autoUpdateClones" to autoUpdateClones,
            "keepAwake" to keepAwake,
            "fpsOptimization" to fpsOptimization,
            "webhookEnabled" to webhookEnabled,
            "webhookUrl" to webhookUrl,
            "staggerDelaySec" to staggerDelaySec,
            "startupGraceSec" to startupGraceSec,
            "checkIntervalSec" to checkIntervalSec
        )

        companion object {
            fun fromJson(obj: JSONObject): Config = Config(
                targetPlaceId = obj.optString("targetPlaceId", "").trim(),
                privateServerUrl = obj.optString("privateServerUrl", "").trim(),
                autoStartOnBoot = obj.optBoolean("autoStartOnBoot", true),
                autoTileOnLaunch = obj.optBoolean("autoTileOnLaunch", true),
                antiFreezeEnabled = obj.optBoolean("antiFreezeEnabled", true),
                autoRelaunchCrashed = obj.optBoolean("autoRelaunchCrashed", true),
                autoUpdateClones = obj.optBoolean("autoUpdateClones", false),
                keepAwake = obj.optBoolean("keepAwake", true),
                fpsOptimization = obj.optBoolean("fpsOptimization", true),
                webhookEnabled = obj.optBoolean("webhookEnabled", false),
                webhookUrl = obj.optString("webhookUrl", "").trim(),
                staggerDelaySec = obj.optInt("staggerDelaySec", 15).coerceIn(5, 60),
                startupGraceSec = obj.optInt("startupGraceSec", 180).coerceIn(45, 360),
                checkIntervalSec = obj.optInt("checkIntervalSec", 20).coerceIn(10, 60)
            )
        }
    }

    private data class SlotRuntime(
        @Volatile var state: String = "STOPPED", // RUNNING | STARTING | FROZEN | LOGGED OUT | STOPPED
        @Volatile var detail: String = "Idle",
        @Volatile var username: String = "",
        @Volatile var lastLaunchMs: Long = 0L,
        @Volatile var relaunchCount: Int = 0,
        @Volatile var lastCpuTicks: Long = -1L,
        @Volatile var freezeStrikes: Int = 0,
        @Volatile var lastPid: Int = 0,
        @Volatile var logoutAlertSent: Boolean = false
    )

    private val running = AtomicBoolean(false)
    private val slotStates = ConcurrentHashMap<String, SlotRuntime>()
    private var scheduler: ScheduledExecutorService? = null
    @Volatile
    private var startedAtMs: Long = 0L
    @Volatile
    private var totalRelaunches: Int = 0
    @Volatile
    private var lastGlobalLaunchMs: Long = 0L
    @Volatile
    private var lastTickAtMs: Long = 0L

    fun isRunning(): Boolean = running.get()

    fun loadConfig(ctx: Context): Config {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        var raw = prefs.getString(KEY_CONFIG_JSON, "").orEmpty().trim()
        if (raw.isBlank()) {
            val backup = LicenseManager.readVaultValue("rejoinerConfig")
            if (backup.startsWith("{")) {
                raw = backup
                prefs.edit().putString(KEY_CONFIG_JSON, raw).apply()
            }
        }
        return runCatching {
            if (raw.startsWith("{")) Config.fromJson(JSONObject(raw)) else Config()
        }.getOrDefault(Config())
    }

    fun saveConfig(ctx: Context, map: Map<*, *>): Config {
        val cur = loadConfig(ctx)
        val cfg = Config(
            targetPlaceId = map["targetPlaceId"]?.toString()?.trim() ?: cur.targetPlaceId,
            privateServerUrl = map["privateServerUrl"]?.toString()?.trim() ?: cur.privateServerUrl,
            autoStartOnBoot = (map["autoStartOnBoot"] as? Boolean) ?: cur.autoStartOnBoot,
            autoTileOnLaunch = (map["autoTileOnLaunch"] as? Boolean) ?: cur.autoTileOnLaunch,
            antiFreezeEnabled = (map["antiFreezeEnabled"] as? Boolean) ?: cur.antiFreezeEnabled,
            autoRelaunchCrashed = (map["autoRelaunchCrashed"] as? Boolean) ?: cur.autoRelaunchCrashed,
            autoUpdateClones = (map["autoUpdateClones"] as? Boolean) ?: cur.autoUpdateClones,
            keepAwake = (map["keepAwake"] as? Boolean) ?: cur.keepAwake,
            fpsOptimization = (map["fpsOptimization"] as? Boolean) ?: cur.fpsOptimization,
            webhookEnabled = (map["webhookEnabled"] as? Boolean) ?: cur.webhookEnabled,
            webhookUrl = map["webhookUrl"]?.toString()?.trim() ?: cur.webhookUrl,
            staggerDelaySec = ((map["staggerDelaySec"] as? Number)?.toInt() ?: cur.staggerDelaySec).coerceIn(5, 60),
            startupGraceSec = ((map["startupGraceSec"] as? Number)?.toInt() ?: cur.startupGraceSec).coerceIn(45, 360),
            checkIntervalSec = ((map["checkIntervalSec"] as? Number)?.toInt() ?: cur.checkIntervalSec).coerceIn(10, 60)
        )
        val serialized = cfg.toJson().toString()
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG_JSON, serialized).apply()
        LicenseManager.writeVaultField("rejoinerConfig", serialized)

        // Apply running interval changes cleanly without interrupting clones
        if (running.get()) {
            restartSchedulerLoop(ctx.applicationContext, cfg)
        }
        return cfg
    }

    @Synchronized
    fun start(ctx: Context): Boolean {
        val appCtx = ctx.applicationContext
        val cfg = loadConfig(appCtx)
        if (!running.getAndSet(true)) {
            startedAtMs = System.currentTimeMillis()
            totalRelaunches = 0
            lastGlobalLaunchMs = 0L
        }
        if (cfg.fpsOptimization && RobloxInspector.isRootAvailable()) {
            runCatching {
                RobloxInspector.execRoot(
                    "settings put global window_animation_scale 0 >/dev/null 2>&1; " +
                        "settings put global transition_animation_scale 0 >/dev/null 2>&1; " +
                        "settings put global animator_duration_scale 0 >/dev/null 2>&1"
                )
            }
        }
        restartSchedulerLoop(appCtx, cfg)
        sendWebhookAsync(cfg, "🟢 **ReLife Auto-Rejoiner Started** — Monitoring clones every ${cfg.checkIntervalSec}s (stagger ${cfg.staggerDelaySec}s).")
        return true
    }

    @Synchronized
    fun stop(ctx: Context) {
        running.set(false)
        scheduler?.shutdownNow()
        scheduler = null
        slotStates.values.forEach {
            it.freezeStrikes = 0
            it.lastCpuTicks = -1L
            it.detail = "Monitor paused"
        }
        val cfg = loadConfig(ctx.applicationContext)
        sendWebhookAsync(cfg, "🛑 **ReLife Auto-Rejoiner Stopped**")
    }

    @Synchronized
    private fun restartSchedulerLoop(appCtx: Context, cfg: Config) {
        scheduler?.shutdownNow()
        val exec = Executors.newSingleThreadScheduledExecutor()
        scheduler = exec
        val period = cfg.checkIntervalSec.coerceIn(10, 60).toLong()
        exec.scheduleWithFixedDelay(
            {
                if (!running.get()) return@scheduleWithFixedDelay
                runCatching { monitorTick(appCtx) }
            },
            1L,
            period,
            TimeUnit.SECONDS
        )
    }

    private fun monitorTick(ctx: Context) {
        val cfg = loadConfig(ctx)
        val clones = RobloxInspector.listInstalledClonesWithLiveTelemetry(ctx)
        val root = RobloxInspector.isRootAvailable()
        val now = System.currentTimeMillis()
        lastTickAtMs = now

        val total = clones.size.coerceAtLeast(1)
        val activePkgs = clones.map { it["pkg"].toString() }.toSet()
        slotStates.keys.retainAll(activePkgs)

        var launchedThisTick = false

        clones.forEachIndexed { idx, clone ->
            if (!running.get()) return
            val pkg = clone["pkg"].toString()
            val label = clone["label"]?.toString() ?: pkg
            val ramMb = (clone["ramMb"] as? Number)?.toInt() ?: 0
            val isRunning = clone["isRunning"] == true || ramMb > 0
            val st = slotStates.getOrPut(pkg) { SlotRuntime() }
            val elapsedSinceLaunchSec = if (st.lastLaunchMs > 0L) (now - st.lastLaunchMs) / 1000L else Long.MAX_VALUE
            val inGrace = elapsedSinceLaunchSec < cfg.startupGraceSec

            // Check actual Roblox session cookie so signed-out clones on the Login screen NEVER show RUNNING
            val acct = if (root) RobloxAccountChecker.checkClone(pkg) else null
            if (acct != null && acct.username.isNotBlank()) st.username = acct.username
            if (acct != null && acct.state == RobloxAccountChecker.LoginState.LOGGED_OUT) {
                st.state = "LOGGED OUT"
                st.detail = acct.reason.ifBlank { "Signed out — please log in again" }
                st.freezeStrikes = 0
                st.lastCpuTicks = -1L
                if (!st.logoutAlertSent) {
                    st.logoutAlertSent = true
                    sendWebhookAsync(cfg, "🚪 **$label** (`$pkg`) is **LOGGED OUT** — skipping auto-rejoin until signed in.")
                }
                return@forEachIndexed
            } else if (acct?.state == RobloxAccountChecker.LoginState.LOGGED_IN) {
                st.logoutAlertSent = false
            }

            if (isRunning) {
                val pid = if (root) readPrimaryPid(pkg) else 0
                if (pid > 0 && pid != st.lastPid) {
                    st.lastPid = pid
                    st.lastCpuTicks = -1L
                    st.freezeStrikes = 0
                }

                if (cfg.antiFreezeEnabled && root && pid > 0 && !inGrace) {
                    val ticks = readProcCpuTicks(pid)
                    if (ticks >= 0L && st.lastCpuTicks >= 0L && ticks == st.lastCpuTicks) {
                        st.freezeStrikes++
                        st.state = "FROZEN"
                        st.detail = "CPU stalled (${st.freezeStrikes}/3)"
                        if (st.freezeStrikes >= 3 && !launchedThisTick && canLaunchNow(now, cfg)) {
                            st.freezeStrikes = 0
                            st.lastCpuTicks = -1L
                            RobloxInspector.stopPackage(pkg)
                            Thread.sleep(800L)
                            relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Frozen CPU detected")
                            launchedThisTick = true
                        }
                        return@forEachIndexed
                    }
                    st.lastCpuTicks = ticks
                    st.freezeStrikes = 0
                } else {
                    st.freezeStrikes = 0
                }

                st.state = if (inGrace) "STARTING" else "RUNNING"
                st.detail = if (inGrace) {
                    "Loading (${cfg.startupGraceSec - elapsedSinceLaunchSec}s grace)"
                } else {
                    if (ramMb > 0) "Active • ${ramMb}MB RAM" else "Active"
                }
            } else {
                st.lastPid = 0
                st.lastCpuTicks = -1L
                st.freezeStrikes = 0

                if (inGrace) {
                    st.state = "STARTING"
                    st.detail = "Starting (${cfg.startupGraceSec - elapsedSinceLaunchSec}s grace)"
                    return@forEachIndexed
                }

                if (cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
                    relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Closed / Crashed")
                    launchedThisTick = true
                } else {
                    st.state = "STOPPED"
                    st.detail = if (cfg.autoRelaunchCrashed) "Queued (anti-lag stagger)" else "Stopped (auto-relaunch off)"
                }
            }
        }
    }

    private fun canLaunchNow(nowMs: Long, cfg: Config): Boolean {
        val elapsed = nowMs - lastGlobalLaunchMs
        return lastGlobalLaunchMs == 0L || elapsed >= (cfg.staggerDelaySec.coerceIn(5, 60) * 1000L)
    }

    private fun relaunchClone(
        ctx: Context,
        pkg: String,
        label: String,
        idx: Int,
        total: Int,
        cfg: Config,
        st: SlotRuntime,
        reason: String
    ) {
        val now = System.currentTimeMillis()
        if (cfg.autoTileOnLaunch && RobloxInspector.isRootAvailable()) {
            val m = RobloxInspector.getRealScreenMetrics(ctx)
            val rect = RobloxInspector.computeSlotBounds(ctx, idx, total)
            RobloxInspector.writeCloneFloatingBounds(pkg, rect, m.width, m.height)
        }
        val ok = launchWithTarget(ctx, pkg, cfg)
        st.lastLaunchMs = now
        lastGlobalLaunchMs = now
        if (ok) {
            st.relaunchCount++
            totalRelaunches++
            st.state = "STARTING"
            st.detail = "Relaunched ($reason)"
            sendWebhookAsync(cfg, "⚡ **Relaunched $label** (`$pkg`) — $reason")
        } else {
            st.state = "STOPPED"
            st.detail = "Launch failed ($reason)"
        }
    }

    private fun launchWithTarget(ctx: Context, pkg: String, cfg: Config): Boolean {
        val deepLink = resolveLaunchUri(cfg)
        if (deepLink.isNotBlank()) {
            if (RobloxInspector.isRootAvailable()) {
                val safeUri = deepLink.replace("'", "")
                RobloxInspector.execRoot(
                    "appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                        "am start -p '$pkg' -a android.intent.action.VIEW -d '$safeUri' >/dev/null 2>&1"
                )
                return true
            }
            val started = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return RobloxInspector.launchPackage(ctx, pkg)
    }

    private fun resolveLaunchUri(cfg: Config): String {
        val vip = cfg.privateServerUrl.trim()
        if (vip.startsWith("https://", ignoreCase = true) || vip.startsWith("roblox://", ignoreCase = true)) {
            return vip
        }
        val placeId = cfg.targetPlaceId.replace(Regex("[^0-9]"), "")
        if (placeId.isNotBlank()) {
            return "roblox://experiences/start?placeId=$placeId"
        }
        return ""
    }

    fun getStatus(ctx: Context): Map<String, Any?> {
        val clones = RobloxInspector.listInstalledClonesWithLiveTelemetry(ctx)
        val root = RobloxInspector.isRootAvailable()
        val cloneItems = clones.map { c ->
            val pkg = c["pkg"].toString()
            val ramMb = (c["ramMb"] as? Number)?.toInt() ?: 0
            val live = c["isRunning"] == true || ramMb > 0
            val st = slotStates[pkg]
            val acct = if (root) RobloxAccountChecker.checkClone(pkg) else null
            val loggedOut = acct?.state == RobloxAccountChecker.LoginState.LOGGED_OUT
            val username = acct?.username?.takeIf { it.isNotBlank() } ?: st?.username.orEmpty()

            val effectiveState = when {
                loggedOut -> "LOGGED OUT"
                running.get() && st != null -> {
                    if (!live && st.state == "RUNNING") "STOPPED"
                    else if (live && st.state == "STOPPED") "RUNNING"
                    else st.state
                }
                live -> "RUNNING"
                else -> "STOPPED"
            }
            val effectiveDetail = when {
                loggedOut -> acct?.reason?.ifBlank { "Signed out — please log in again" } ?: "Signed out — please log in again"
                running.get() && st != null -> st.detail
                live -> {
                    val userPrefix = if (username.isNotBlank()) "@$username • " else ""
                    if (ramMb > 0) "${userPrefix}Active • ${ramMb}MB RAM" else "${userPrefix}Active"
                }
                else -> if (username.isNotBlank()) "@$username • Not running" else "Not running"
            }
            mapOf(
                "pkg" to pkg,
                "label" to (c["label"]?.toString() ?: pkg),
                "username" to username,
                "slotNumber" to ((c["slotNumber"] as? Number)?.toInt() ?: 1),
                "versionName" to (c["versionName"]?.toString() ?: ""),
                "ramMb" to ramMb,
                "isRunning" to (live && !loggedOut),
                "isLoggedOut" to loggedOut,
                "state" to effectiveState,
                "detail" to effectiveDetail,
                "relaunchCount" to (st?.relaunchCount ?: 0),
                "lastLaunchAtMs" to (st?.lastLaunchMs ?: 0L),
                "iconB64" to c["iconB64"]
            )
        }
        return mapOf(
            "running" to running.get(),
            "startedAtMs" to startedAtMs,
            "lastTickAtMs" to lastTickAtMs,
            "totalRelaunches" to totalRelaunches,
            "clones" to cloneItems
        )
    }

    fun sendTestWebhook(urlOverride: String, ctx: Context): Map<String, Any?> {
        val url = urlOverride.trim().ifBlank { loadConfig(ctx).webhookUrl.trim() }
        if (!isValidWebhookUrl(url)) {
            return mapOf("ok" to false, "message" to "Enter a valid Discord Webhook URL.")
        }
        return postWebhookSync(url, "✅ **ReLife Webhook Connected** — Rejoiner & crash alerts are ready!")
    }

    private fun isValidWebhookUrl(url: String): Boolean {
        return url.startsWith("https://discord.com/api/webhooks/") ||
            url.startsWith("https://canary.discord.com/api/webhooks/") ||
            url.startsWith("https://ptb.discord.com/api/webhooks/")
    }

    private fun sendWebhookAsync(cfg: Config, message: String) {
        if (!cfg.webhookEnabled || !isValidWebhookUrl(cfg.webhookUrl)) return
        Thread {
            runCatching { postWebhookSync(cfg.webhookUrl, message) }
        }.start()
    }

    private fun postWebhookSync(url: String, message: String): Map<String, Any?> {
        return runCatching {
            val payload = JSONObject().put("content", message).toString()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                mapOf("ok" to true, "message" to "Webhook test sent!")
            } else {
                mapOf("ok" to false, "message" to "Discord returned HTTP $code")
            }
        }.getOrElse {
            mapOf("ok" to false, "message" to (it.message ?: "Webhook request failed"))
        }
    }

    private fun readPrimaryPid(pkg: String): Int {
        val out = RobloxInspector.execRoot("pidof '$pkg' 2>/dev/null")
        return out.split(Regex("\\s+")).firstOrNull()?.toIntOrNull() ?: 0
    }

    private fun readProcCpuTicks(pid: Int): Long {
        val raw = runCatching {
            val f = File("/proc/$pid/stat")
            if (f.canRead()) f.readText() else RobloxInspector.execRoot("cat /proc/$pid/stat 2>/dev/null")
        }.getOrDefault("")
        val closeParen = raw.lastIndexOf(')')
        if (closeParen < 0 || closeParen + 2 >= raw.length) return -1L
        val parts = raw.substring(closeParen + 2).trim().split(Regex("\\s+"))
        if (parts.size < 15) return -1L
        val utime = parts[11].toLongOrNull() ?: return -1L
        val stime = parts[12].toLongOrNull() ?: return -1L
        return utime + stime
    }
}
