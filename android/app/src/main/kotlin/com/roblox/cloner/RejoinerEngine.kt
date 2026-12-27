package com.roblox.cloner

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
    private const val KEY_RUNTIME_JSON = "runtime_state_json"

    data class CloneTarget(
        val placeId: String = "",
        val privateServerUrl: String = "",
        val gameName: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("placeId", placeId)
            put("privateServerUrl", privateServerUrl)
            put("gameName", gameName)
        }

        fun toMap(): Map<String, Any?> = mapOf(
            "placeId" to placeId,
            "privateServerUrl" to privateServerUrl,
            "gameName" to gameName
        )

        companion object {
            fun fromJson(obj: JSONObject): CloneTarget = CloneTarget(
                placeId = obj.optString("placeId", "").trim(),
                privateServerUrl = obj.optString("privateServerUrl", "").trim(),
                gameName = obj.optString("gameName", "").trim()
            )

            fun fromMap(m: Map<*, *>): CloneTarget = CloneTarget(
                placeId = m["placeId"]?.toString()?.trim().orEmpty(),
                privateServerUrl = m["privateServerUrl"]?.toString()?.trim().orEmpty(),
                gameName = m["gameName"]?.toString()?.trim().orEmpty()
            )
        }
    }

    data class CloneScript(
        val scripts: Map<String, Boolean> = emptyMap(),
        val customScript: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("scripts", JSONObject(scripts))
            .put("customScript", customScript)

        fun toMap(): Map<String, Any?> = mapOf(
            "scripts" to scripts,
            "customScript" to customScript
        )

        companion object {
            private val ids = listOf("antilag", "nousigi", "buang", "bigfroot", "hinahub", "custom")

            private fun cleanCustom(raw: Any?): String {
                val s = raw?.toString()?.replace("\r\n", "\n")?.replace("\r", "\n") ?: return ""
                return if (s.indexOf('\u0000') >= 0) "" else s.take(65536)
            }

            private fun read(values: Map<*, *>?, oldId: Any?, oldSwitch: Any?, customRaw: Any?): CloneScript {
                val custom = cleanCustom(customRaw)
                if (values != null) return CloneScript(
                    scripts = ids.mapNotNull { id ->
                        (values[id] as? Boolean)?.let { id to it }
                    }.toMap(),
                    customScript = custom
                )
                val id = oldId?.toString()?.trim()?.lowercase()
                return if (id != null && id in ids) {
                    CloneScript(mapOf(id to (oldSwitch == true)), customScript = custom)
                } else {
                    CloneScript(customScript = custom)
                }
            }

            fun fromJson(obj: JSONObject, shared: Boolean = false): CloneScript = read(
                obj.optJSONObject("scripts")?.let { values -> ids.associateWith { values.opt(it) } },
                obj.opt(if (shared) "selectedScript" else "scriptId"),
                obj.opt(if (shared) "scriptAutoExecute" else "autoExecute"),
                obj.optString("customScript", "")
            )

            fun fromMap(m: Map<*, *>, shared: Boolean = false): CloneScript = read(
                m["scripts"] as? Map<*, *>,
                m[if (shared) "selectedScript" else "scriptId"],
                m[if (shared) "scriptAutoExecute" else "autoExecute"],
                m["customScript"]
            )
        }
    }

    data class Config(
        val gameMode: String = "same", // "same" | "different"
        val targetPlaceId: String = "",
        val targetGameName: String = "",
        val privateServerUrl: String = "",
        val perCloneTargets: Map<String, CloneTarget> = emptyMap(),
        val joinLowPopServers: Boolean = true,
        val scriptMode: String = "same", // "same" | "different"
        val sharedScripts: CloneScript = CloneScript(),
        val perCloneScripts: Map<String, CloneScript> = emptyMap(),
        val autoStartOnBoot: Boolean = true,
        val autoTileOnLaunch: Boolean = true,
        val antiFreezeEnabled: Boolean = true,
        val autoRelaunchCrashed: Boolean = true,
        val autoUpdateClones: Boolean = false,
        val keepAwake: Boolean = true,
        val fpsOptimization: Boolean = true,
        val potatoFFlagsEnabled: Boolean = false,
        val targetFpsCap: Int = 30,
        val wipeCacheBeforeLaunch: Boolean = false,
        val slimCloneApk: Boolean = true,
        val webhookEnabled: Boolean = false,
        val webhookUrl: String = "",
        val staggerDelaySec: Int = 45,
        val startupGraceSec: Int = StartupGrace.DEFAULT_SECONDS,
        val checkIntervalSec: Int = 20
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("gameMode", if (gameMode == "different") "different" else "same")
            put("targetPlaceId", targetPlaceId)
            put("targetGameName", targetGameName)
            put("privateServerUrl", privateServerUrl)
            val targetsObj = JSONObject()
            perCloneTargets.forEach { (k, v) -> targetsObj.put(k, v.toJson()) }
            put("perCloneTargets", targetsObj)
            put("joinLowPopServers", joinLowPopServers)
            put("scriptMode", if (scriptMode == "different") "different" else "same")
            put("scripts", JSONObject(sharedScripts.scripts))
            put("customScript", sharedScripts.customScript)
            val scriptsObj = JSONObject()
            perCloneScripts.forEach { (k, v) -> scriptsObj.put(k, v.toJson()) }
            put("perCloneScripts", scriptsObj)
            put("autoStartOnBoot", autoStartOnBoot)
            put("autoTileOnLaunch", autoTileOnLaunch)
            put("antiFreezeEnabled", antiFreezeEnabled)
            put("autoRelaunchCrashed", autoRelaunchCrashed)
            put("autoUpdateClones", autoUpdateClones)
            put("keepAwake", keepAwake)
            put("fpsOptimization", fpsOptimization)
            put("potatoFFlagsEnabled", potatoFFlagsEnabled)
            put("targetFpsCap", targetFpsCap.coerceIn(5, 60))
            put("wipeCacheBeforeLaunch", wipeCacheBeforeLaunch)
            put("slimCloneApk", slimCloneApk)
            put("slimCloneVersion", 2)
            put("webhookEnabled", webhookEnabled)
            put("webhookUrl", webhookUrl)
            put("staggerDelaySec", staggerDelaySec.coerceIn(10, 180))
            put("staggerDelayVersion", 2)
            put("startupGraceSec", startupGraceSec.coerceIn(45, StartupGrace.MAX_SECONDS))
            put("startupGraceVersion", 2)
            put("checkIntervalSec", checkIntervalSec.coerceIn(10, 60))
        }

        fun toMap(): Map<String, Any?> = mapOf(
            "gameMode" to (if (gameMode == "different") "different" else "same"),
            "targetPlaceId" to targetPlaceId,
            "targetGameName" to targetGameName,
            "privateServerUrl" to privateServerUrl,
            "perCloneTargets" to perCloneTargets.mapValues { it.value.toMap() },
            "joinLowPopServers" to joinLowPopServers,
            "scriptMode" to (if (scriptMode == "different") "different" else "same"),
            "scripts" to sharedScripts.scripts,
            "customScript" to sharedScripts.customScript,
            "perCloneScripts" to perCloneScripts.mapValues { it.value.toMap() },
            "autoStartOnBoot" to autoStartOnBoot,
            "autoTileOnLaunch" to autoTileOnLaunch,
            "antiFreezeEnabled" to antiFreezeEnabled,
            "autoRelaunchCrashed" to autoRelaunchCrashed,
            "autoUpdateClones" to autoUpdateClones,
            "keepAwake" to keepAwake,
            "fpsOptimization" to fpsOptimization,
            "potatoFFlagsEnabled" to potatoFFlagsEnabled,
            "targetFpsCap" to targetFpsCap,
            "wipeCacheBeforeLaunch" to wipeCacheBeforeLaunch,
            "slimCloneApk" to slimCloneApk,
            "webhookEnabled" to webhookEnabled,
            "webhookUrl" to webhookUrl,
            "staggerDelaySec" to staggerDelaySec,
            "startupGraceSec" to startupGraceSec,
            "checkIntervalSec" to checkIntervalSec
        )

        companion object {
            fun fromJson(obj: JSONObject): Config {
                val targetsMap = mutableMapOf<String, CloneTarget>()
                val tObj = obj.optJSONObject("perCloneTargets")
                if (tObj != null) {
                    val keys = tObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = tObj.optJSONObject(k) ?: continue
                        targetsMap[k] = CloneTarget.fromJson(v)
                    }
                }
                val scriptsMap = mutableMapOf<String, CloneScript>()
                val sObj = obj.optJSONObject("perCloneScripts")
                if (sObj != null) {
                    val keys = sObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = sObj.optJSONObject(k) ?: continue
                        scriptsMap[k] = CloneScript.fromJson(v)
                    }
                }
                val rawStagger = obj.optInt("staggerDelaySec", 45)
                val migratedStagger = if (obj.optInt("staggerDelayVersion", 1) < 2 && rawStagger == 15) 45 else rawStagger
                return Config(
                    gameMode = if (obj.optString("gameMode", "same") == "different") "different" else "same",
                    targetPlaceId = obj.optString("targetPlaceId", "").trim(),
                    targetGameName = obj.optString("targetGameName", "").trim(),
                    privateServerUrl = obj.optString("privateServerUrl", "").trim(),
                    perCloneTargets = targetsMap,
                    joinLowPopServers = obj.optBoolean("joinLowPopServers", true),
                    scriptMode = if (obj.optString("scriptMode", "same") == "different") "different" else "same",
                    sharedScripts = CloneScript.fromJson(obj, shared = true),
                    perCloneScripts = scriptsMap,
                    autoStartOnBoot = obj.optBoolean("autoStartOnBoot", true),
                    autoTileOnLaunch = obj.optBoolean("autoTileOnLaunch", true),
                    antiFreezeEnabled = obj.optBoolean("antiFreezeEnabled", true),
                    autoRelaunchCrashed = obj.optBoolean("autoRelaunchCrashed", true),
                    autoUpdateClones = obj.optBoolean("autoUpdateClones", false),
                    keepAwake = obj.optBoolean("keepAwake", true),
                    fpsOptimization = obj.optBoolean("fpsOptimization", true),
                    potatoFFlagsEnabled = obj.optBoolean("potatoFFlagsEnabled", false),
                    targetFpsCap = obj.optInt("targetFpsCap", 30).coerceIn(5, 60),
                    wipeCacheBeforeLaunch = obj.optBoolean("wipeCacheBeforeLaunch", false),
                    slimCloneApk = if (obj.optInt("slimCloneVersion", 1) < 2) true else obj.optBoolean("slimCloneApk", true),
                    webhookEnabled = obj.optBoolean("webhookEnabled", false),
                    webhookUrl = obj.optString("webhookUrl", "").trim(),
                    staggerDelaySec = migratedStagger.coerceIn(10, 180),
                    startupGraceSec = StartupGrace.fromSaved(
                        obj.optInt("startupGraceSec", StartupGrace.DEFAULT_SECONDS),
                        obj.optInt("startupGraceVersion", 1) >= 2
                    ),
                    checkIntervalSec = obj.optInt("checkIntervalSec", 20).coerceIn(10, 60)
                )
            }
        }
    }

    private data class SlotRuntime(
        @Volatile var usesDelta: Boolean = false,
        @Volatile var state: String = "STOPPED", // RUNNING | STARTING | FROZEN | LOGGED OUT | PAUSED | STOPPED
        @Volatile var detail: String = "Idle",
        @Volatile var username: String = "",
        @Volatile var userId: Long = 0L,
        @Volatile var lastLaunchMs: Long = 0L,
        @Volatile var relaunchCount: Int = 0,
        @Volatile var lastCpuTicks: Long = -1L,
        @Volatile var freezeStrikes: Int = 0,
        @Volatile var hiddenWindowStrikes: Int = 0,
        @Volatile var lastPid: Int = 0,
        @Volatile var missingProcessChecks: Int = 0,
        @Volatile var logoutAlertSent: Boolean = false,
        @Volatile var pendingCrashSummary: String = "",
        @Volatile var pingMs: Int = 0,
        @Volatile var sawHeartbeatForLaunch: Boolean = false,
        @Volatile var firstOnlineAtMs: Long = 0L,
        @Volatile var slotLabel: String = "",
        @Volatile var initialLaunchPending: Boolean = true,
        @Volatile var noGameStrikes: Int = 0,
        @Volatile var noGameForceStopNext: Boolean = false,
        @Volatile var disconnectStrikes: Int = 0,
        @Volatile var blackScreenStrikes: Int = 0,
        @Volatile var dcModalStrikes: Int = 0,
        @Volatile var homeScreenStrikes: Int = 0,
        @Volatile var lastRelaunchAtMs: Long = 0L,
        @Volatile var lastLogCleanMs: Long = 0L,
        @Volatile var lastVisualCheckMs: Long = 0L,
        @Volatile var teleportingUntilMs: Long = 0L,
        @Volatile var lastPlaceId: Long = 0L,
        @Volatile var lastUsedLowPopJobId: String = ""
    ) {
        fun startLoading(atMs: Long) {
            lastLaunchMs = atMs
            lastPid = 0
            lastCpuTicks = -1L
            missingProcessChecks = 0
            freezeStrikes = 0
            hiddenWindowStrikes = 0
            disconnectStrikes = 0
            blackScreenStrikes = 0
            dcModalStrikes = 0
            homeScreenStrikes = 0
            noGameStrikes = 0
            lastVisualCheckMs = 0L
            teleportingUntilMs = 0L
            lastPlaceId = 0L
            sawHeartbeatForLaunch = false
            firstOnlineAtMs = 0L
            pingMs = 0
        }
    }

    private const val LOW_POP_CACHE_TTL_MS = 15_000L
    private const val LOG_CLEAN_INTERVAL_MS = 15L * 60_000L
    private const val VISUAL_CHECK_INTERVAL_MS = 60_000L
    private const val TELEPORT_GRACE_SEC = 300L

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val pendingInitialPurge = AtomicBoolean(false)
    private val pendingFreshReset = AtomicBoolean(false)
    private val pendingHeartbeatSetup = AtomicBoolean(false)
    private val pendingDisplaySetup = AtomicBoolean(false)
    private val purgingNow = AtomicBoolean(false)
    private val logCleanupInFlight = AtomicBoolean(false)
    private val displayGeneration = AtomicLong()
    private val slotStates = ConcurrentHashMap<String, SlotRuntime>()
    private val avatarUrlCache = ConcurrentHashMap<Long, String>()
    private val avatarFetchInFlight = ConcurrentHashMap.newKeySet<Long>()
    private val lowPopServerCache = ConcurrentHashMap<String, Pair<Long, List<String>>>()
    private var scheduler: ScheduledExecutorService? = null
    @Volatile
    private var startedAtMs: Long = 0L
    @Volatile
    private var totalRelaunches: Int = 0
    @Volatile
    private var lastGlobalLaunchMs: Long = 0L
    @Volatile
    private var lastTickAtMs: Long = 0L
    @Volatile
    private var lastCrashLogCleanMs: Long = 0L
    @Volatile
    private var lastHeartbeatInstallMs: Long = 0L

    fun isRunning(): Boolean = running.get()

    fun isPaused(): Boolean = paused.get()

    /** Change how future launches are routed without stopping any game or restarting the monitor. */
    fun liveModeChanged(ctx: Context, enabled: Boolean) {
        displayGeneration.incrementAndGet()
        pendingInitialPurge.set(false)
        pendingDisplaySetup.set(false)
        slotStates.values.forEach {
            it.hiddenWindowStrikes = 0
            it.noGameStrikes = 0
            it.freezeStrikes = 0
            it.lastCpuTicks = -1L
        }
        RejoinerOverlayController.hide()
    }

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

    fun saveConfig(ctx: Context, map: Map<*, *>): Pair<Config, String> {
        val cur = loadConfig(ctx)
        val rawTargets = map["perCloneTargets"] as? Map<*, *>
        val nextTargets = if (rawTargets != null) {
            val built = mutableMapOf<String, CloneTarget>()
            rawTargets.forEach { (k, v) ->
                val pkgKey = k?.toString()?.trim().orEmpty()
                if (pkgKey.isNotEmpty() && v is Map<*, *>) {
                    built[pkgKey] = CloneTarget.fromMap(v)
                }
            }
            built
        } else cur.perCloneTargets

        val rawScripts = map["perCloneScripts"] as? Map<*, *>
        val nextScripts = if (rawScripts != null) {
            val built = mutableMapOf<String, CloneScript>()
            rawScripts.forEach { (k, v) ->
                val pkgKey = k?.toString()?.trim().orEmpty()
                if (pkgKey.isNotEmpty() && v is Map<*, *>) {
                    built[pkgKey] = CloneScript.fromMap(v)
                }
            }
            built
        } else cur.perCloneScripts

        val rawMode = map["gameMode"]?.toString()?.trim()
        val rawScriptMode = map["scriptMode"]?.toString()?.trim()
        val cfg = Config(
            gameMode = if (rawMode == "different") "different" else if (rawMode == "same") "same" else cur.gameMode,
            targetPlaceId = map["targetPlaceId"]?.toString()?.trim() ?: cur.targetPlaceId,
            targetGameName = map["targetGameName"]?.toString()?.trim() ?: cur.targetGameName,
            privateServerUrl = map["privateServerUrl"]?.toString()?.trim() ?: cur.privateServerUrl,
            perCloneTargets = nextTargets,
            joinLowPopServers = (map["joinLowPopServers"] as? Boolean) ?: cur.joinLowPopServers,
            scriptMode = if (rawScriptMode == "different") "different" else if (rawScriptMode == "same") "same" else cur.scriptMode,
            sharedScripts = if (map["scripts"] is Map<*, *> || map.containsKey("selectedScript") || map.containsKey("customScript"))
                CloneScript.fromMap(map, shared = true) else cur.sharedScripts,
            perCloneScripts = nextScripts,
            autoStartOnBoot = (map["autoStartOnBoot"] as? Boolean) ?: cur.autoStartOnBoot,
            autoTileOnLaunch = (map["autoTileOnLaunch"] as? Boolean) ?: cur.autoTileOnLaunch,
            antiFreezeEnabled = (map["antiFreezeEnabled"] as? Boolean) ?: cur.antiFreezeEnabled,
            autoRelaunchCrashed = (map["autoRelaunchCrashed"] as? Boolean) ?: cur.autoRelaunchCrashed,
            autoUpdateClones = (map["autoUpdateClones"] as? Boolean) ?: cur.autoUpdateClones,
            keepAwake = (map["keepAwake"] as? Boolean) ?: cur.keepAwake,
            fpsOptimization = (map["fpsOptimization"] as? Boolean) ?: cur.fpsOptimization,
            potatoFFlagsEnabled = (map["potatoFFlagsEnabled"] as? Boolean) ?: cur.potatoFFlagsEnabled,
            targetFpsCap = ((map["targetFpsCap"] as? Number)?.toInt() ?: cur.targetFpsCap).coerceIn(5, 60),
            wipeCacheBeforeLaunch = (map["wipeCacheBeforeLaunch"] as? Boolean) ?: cur.wipeCacheBeforeLaunch,
            slimCloneApk = (map["slimCloneApk"] as? Boolean) ?: cur.slimCloneApk,
            webhookEnabled = (map["webhookEnabled"] as? Boolean) ?: cur.webhookEnabled,
            webhookUrl = map["webhookUrl"]?.toString()?.trim() ?: cur.webhookUrl,
            staggerDelaySec = ((map["staggerDelaySec"] as? Number)?.toInt() ?: cur.staggerDelaySec).coerceIn(10, 180),
            startupGraceSec = ((map["startupGraceSec"] as? Number)?.toInt() ?: cur.startupGraceSec).coerceIn(45, StartupGrace.MAX_SECONDS),
            checkIntervalSec = ((map["checkIntervalSec"] as? Number)?.toInt() ?: cur.checkIntervalSec).coerceIn(10, 60)
        )
        val serialized = cfg.toJson().toString()
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG_JSON, serialized).apply()
        LicenseManager.writeVaultField("rejoinerConfig", serialized)
        val warning = runCatching {
            DeltaCloneStorage.sync(ctx.applicationContext, scanLegacy = true).warning
        }.getOrDefault("AutoExecute sync failed.")

        // Sync Potato FFlags (ClientAppSettings.json) across installed clones in the background
        if (RobloxInspector.isRootAvailable()) {
            val appCtx = ctx.applicationContext
            Thread {
                runCatching {
                    val pkgs = RobloxInspector.deltaPackages(appCtx)
                    DeviceOptimizer.applyFFlagsForPackages(appCtx, pkgs, cfg.potatoFFlagsEnabled, cfg.targetFpsCap)
                }
            }.apply { isDaemon = true; start() }
        }

        // Apply running interval changes cleanly without interrupting clones
        if (running.get()) {
            restartSchedulerLoop(ctx.applicationContext, cfg)
        }
        return cfg to warning
    }

    private fun persistRuntimeState(ctx: Context) {
        val obj = JSONObject().apply {
            put("running", running.get())
            put("paused", paused.get())
            put("startedAtMs", startedAtMs)
            put("totalRelaunches", totalRelaunches)
            put("updatedAtMs", System.currentTimeMillis())
        }.toString()
        runCatching {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_RUNTIME_JSON, obj).apply()
        }
        LicenseManager.writeVaultField("rejoinerRuntimeState", obj)
    }

    private fun readPersistedRuntimeState(ctx: Context): JSONObject? {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        var raw = prefs.getString(KEY_RUNTIME_JSON, "").orEmpty().trim()
        if (raw.isBlank()) {
            raw = LicenseManager.readVaultValue("rejoinerRuntimeState").trim()
        }
        return if (raw.startsWith("{")) runCatching { JSONObject(raw) }.getOrNull() else null
    }

    fun shouldRestoreOnLaunch(ctx: Context): Boolean {
        val obj = readPersistedRuntimeState(ctx) ?: return false
        return obj.optBoolean("running", false)
    }

    fun restoreIfPersisted(ctx: Context) {
        if (running.get()) return
        if (!shouldRestoreOnLaunch(ctx)) return
        if (LicenseManager.getSavedKey(ctx).isBlank()) return
        runCatching { RejoinerService.restoreService(ctx.applicationContext) }
    }

    /**
     * Called right after a new Delta key is written to `.license`:
     * restart only Delta sessions. Normal sessions and unrelated apps keep running.
     */
    @Synchronized
    fun restartFreshAfterKeyUpdate(ctx: Context) {
        val appCtx = ctx.applicationContext
        val cfg = loadConfig(appCtx)
        val live = LiveDashboard.enabled()
        val delta = RobloxInspector.deltaPackages(appCtx)
        if (delta.isEmpty()) return
        paused.set(false)
        val restartedLive = if (live) LiveDashboard.restartActiveSessions() else emptySet()
        pendingInitialPurge.set(!live)
        pendingDisplaySetup.set(!live)
        lastGlobalLaunchMs = 0L
        DeltaCrashWatcher.markBaseline()
        val now = System.currentTimeMillis()
        slotStates.forEach { (pkg, it) ->
            if (pkg !in delta) return@forEach
            val restartingLive = live && pkg in restartedLive
            it.lastLaunchMs = if (restartingLive) now else 0L
            it.lastPid = 0
            it.lastCpuTicks = -1L
            it.freezeStrikes = 0
            it.hiddenWindowStrikes = 0
            it.noGameStrikes = 0
            it.noGameForceStopNext = false
            it.pendingCrashSummary = ""
            it.pingMs = 0
            it.sawHeartbeatForLaunch = false
            it.firstOnlineAtMs = 0L
            it.state = if (restartingLive) "STARTING" else "STOPPED"
            it.detail = "Delta key updated — restarting..."
        }
        sendWebhookAsync(cfg, if (live) "🔑 **Delta Key Applied** — Restarting active Live clones to load the new key!"
            else "🔑 **Delta Key Applied** — Restarting Delta clones.")
        if (!running.getAndSet(true)) {
            startedAtMs = System.currentTimeMillis()
            totalRelaunches = 0
            persistRuntimeState(appCtx)
            runCatching { RejoinerService.restoreService(appCtx) }
        } else {
            persistRuntimeState(appCtx)
            RejoinerOverlayController.hide()
            restartSchedulerLoop(appCtx, cfg)
        }
    }

    @Synchronized
    fun start(ctx: Context, skipPurge: Boolean = false, restoreFromSaved: Boolean = false): Boolean {
        val appCtx = ctx.applicationContext
        val cfg = loadConfig(appCtx)
        val saved = if (restoreFromSaved) readPersistedRuntimeState(appCtx) else null
        val restoredPaused = saved?.optBoolean("paused", false) ?: false

        paused.set(restoredPaused)
        val freshStart = !skipPurge && !restoreFromSaved
        if (!running.getAndSet(true)) {
            startedAtMs = if (restoreFromSaved && saved != null) {
                saved.optLong("startedAtMs", System.currentTimeMillis())
            } else {
                System.currentTimeMillis()
            }
            totalRelaunches = if (restoreFromSaved && saved != null) {
                saved.optInt("totalRelaunches", 0)
            } else {
                0
            }
            lastGlobalLaunchMs = 0L
            DeltaCrashWatcher.markBaseline()
            pendingInitialPurge.set(false)
            pendingFreshReset.set(freshStart)
            if (freshStart) {
                slotStates.values.forEach {
                    it.lastLaunchMs = 0L
                    it.relaunchCount = 0
                    it.initialLaunchPending = true
                    it.lastPid = 0
                    it.lastCpuTicks = -1L
                    it.freezeStrikes = 0
                    it.disconnectStrikes = 0
                    it.hiddenWindowStrikes = 0
                    it.noGameStrikes = 0
                    it.blackScreenStrikes = 0
                    it.dcModalStrikes = 0
                    it.homeScreenStrikes = 0
                    it.lastVisualCheckMs = 0L
                    it.teleportingUntilMs = 0L
                    it.lastPlaceId = 0L
                    it.noGameForceStopNext = false
                    it.pendingCrashSummary = ""
                    it.pingMs = 0
                    it.sawHeartbeatForLaunch = false
                    it.firstOnlineAtMs = 0L
                    it.state = "STOPPED"
                    it.detail = "Closing old instances for fresh start..."
                }
            }
        }
        persistRuntimeState(appCtx)
        pendingHeartbeatSetup.set(true)
        RejoinerOverlayController.hide()
        // If Android restarted RejoinerService after a crash/reboot without MainActivity open,
        // reopen ReLife UI so LiveDashboard re-attaches automatically.
        if (!LiveDashboard.enabled() && RobloxInspector.isRootAvailable()) {
            Thread {
                RobloxInspector.execRoot("am start -n '${appCtx.packageName}/.MainActivity' -f 0x10000000 >/dev/null 2>&1", timeoutSec = 5L)
            }.start()
        }
        // Live Dashboard manages all clones on virtual displays — no floating display changes needed.
        pendingDisplaySetup.set(false)
        LiveDashboard.ensureMultiDisplayEnvironmentAsync()
        if (RobloxInspector.isRootAvailable()) {
            Thread {
                runCatching {
                    val pkgs = RobloxInspector.deltaPackages(appCtx)
                    DeviceOptimizer.applyFFlagsForPackages(appCtx, pkgs, cfg.potatoFFlagsEnabled, cfg.targetFpsCap)
                }
            }.apply { isDaemon = true; start() }
        }
        restartSchedulerLoop(appCtx, cfg)
        if (!restoreFromSaved) {
            sendWebhookAsync(cfg, "🟢 **ReLife Auto-Rejoiner Started** — Monitoring clones every ${cfg.checkIntervalSec}s (stagger ${cfg.staggerDelaySec}s).")
        }
        return true
    }

    private fun rotationScript(ctx: Context): String =
        ctx.assets.open("rejoiner_rotation.sh").bufferedReader().use { it.readText() }
            .replace("\r\n", "\n") + "\n"

    // An upgrade can interrupt an older session before it releases the device lock.
    // New sessions never save or enforce rotation settings.
    private fun restoreLegacyRotation(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains("original_rotation")) return
        val rotation = prefs.getInt("original_rotation", -1)
        val accel = prefs.getInt("original_accel", -1)
        if (rotation !in 0..3 || accel !in 0..1) return
        val fixed = prefs.getString("original_fixed", "default")
            ?.takeIf { it in setOf("enabled", "disabled", "default", "enabled_if_no_auto_rotation") } ?: "default"
        val ignored = prefs.getBoolean("original_ignore", false)
        val command = rotationScript(ctx) +
            "rotation_policy ${Build.VERSION.SDK_INT} $rotation $accel $fixed $ignored && echo rotation_restored"
        if ("rotation_restored" in RobloxInspector.execRoot(command, timeoutSec = 8L)) {
            prefs.edit().remove("original_rotation").remove("original_accel")
                .remove("original_fixed").remove("original_ignore").apply()
        }
    }

    @Synchronized
    fun pause(ctx: Context) {
        if (!running.get()) return
        paused.set(true)
        persistRuntimeState(ctx.applicationContext)
        RejoinerOverlayController.hide()
        slotStates.values.forEach {
            it.freezeStrikes = 0
            it.lastCpuTicks = -1L
            if (it.state != "LOGGED OUT") {
                it.detail = "Paused by user"
            }
        }
        sendWebhookAsync(loadConfig(ctx.applicationContext), "⏸️ **ReLife Auto-Rejoiner Paused**")
    }

    @Synchronized
    fun resume(ctx: Context) {
        if (!running.get()) return
        paused.set(false)
        lastGlobalLaunchMs = 0L
        persistRuntimeState(ctx.applicationContext)
        RejoinerOverlayController.hide()
        sendWebhookAsync(loadConfig(ctx.applicationContext), "▶️ **ReLife Auto-Rejoiner Resumed**")
    }

    @Synchronized
    fun stop(ctx: Context, clearSavedState: Boolean = true) {
        running.set(false)
        paused.set(false)
        pendingInitialPurge.set(false)
        pendingFreshReset.set(false)
        pendingDisplaySetup.set(false)
        scheduler?.shutdownNow()
        scheduler = null
        DeltaCloneStorage.cancelLaunchChecks()
        slotStates.values.forEach {
            it.freezeStrikes = 0
            it.lastCpuTicks = -1L
            it.detail = "Monitor stopped"
        }
        val appCtx = ctx.applicationContext
        RejoinerOverlayController.hide()
        if (clearSavedState) {
            persistRuntimeState(appCtx)
            val cfg = loadConfig(appCtx)
            sendWebhookAsync(cfg, "🛑 **ReLife Auto-Rejoiner Stopped**")
        }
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
        val generation = displayGeneration.get()
        val cfg = loadConfig(ctx)
        val root = RobloxInspector.isRootAvailable()
        // Check only on the regular service tick while ReLife is in the background.
        // Display 0 is the phone. A game on a Live virtual display must not pause rejoining.
        if (root && !MainActivity.resumed && RobloxInspector.playingOnPhone(ctx)) {
            lastTickAtMs = System.currentTimeMillis()
            // Never run a delayed cold reset against a game the user opened by hand.
            pendingFreshReset.set(false)
            slotStates.values.forEach {
                it.hiddenWindowStrikes = 0
                it.freezeStrikes = 0
                it.lastCpuTicks = -1L
                it.disconnectStrikes = 0
            }
            return
        }
        if (root && pendingDisplaySetup.getAndSet(false) && !LiveDashboard.enabled() && !LiveDashboard.isPersistedEnabled(ctx)) {
            runCatching { restoreLegacyRotation(ctx) }
            if (!running.get()) return
            RejoinerOverlayController.refreshGeometry(ctx)
        }

        if (pendingFreshReset.getAndSet(false)) {
            purgingNow.set(true)
            try {
                val closedLive = runCatching { LiveDashboard.stopAllSessionsForFreshStart() }.getOrDefault(emptyList())
                val installedPkgs = runCatching {
                    RobloxInspector.listInstalledClones(ctx).map { it["pkg"].toString() }
                }.getOrDefault(emptyList())
                val toStop = (installedPkgs + closedLive)
                    .distinct()
                    .filter { it.matches(Regex("^[a-zA-Z0-9._]+$")) }
                if (root && toStop.isNotEmpty()) {
                    val stopCmd = toStop.joinToString("; ") { "am force-stop '$it' >/dev/null 2>&1" }
                    RobloxInspector.execRoot(stopCmd, timeoutSec = 15L)
                }
                RobloxAccountChecker.invalidateAll()
                slotStates.values.forEach {
                    it.lastLaunchMs = 0L
                    it.relaunchCount = 0
                    it.initialLaunchPending = true
                    it.lastPid = 0
                    it.lastCpuTicks = -1L
                    it.freezeStrikes = 0
                    it.disconnectStrikes = 0
                    it.hiddenWindowStrikes = 0
                    it.noGameStrikes = 0
                    it.blackScreenStrikes = 0
                    it.dcModalStrikes = 0
                    it.homeScreenStrikes = 0
                    it.lastVisualCheckMs = 0L
                    it.teleportingUntilMs = 0L
                    it.lastPlaceId = 0L
                    it.noGameForceStopNext = false
                    it.pendingCrashSummary = ""
                    it.pingMs = 0
                    it.sawHeartbeatForLaunch = false
                    it.firstOnlineAtMs = 0L
                    it.state = "STOPPED"
                    it.detail = "Queued for fresh launch"
                }
                lastGlobalLaunchMs = 0L
                Thread.sleep(700L)
            } finally {
                purgingNow.set(false)
            }
            if (!running.get() || paused.get()) return
        }

        if (pendingInitialPurge.getAndSet(false) && root && !LiveDashboard.enabled() && !LiveDashboard.isPersistedEnabled(ctx)) {
            purgingNow.set(true)
            try {
                restartDeltaProcesses(ctx)
                Thread.sleep(900L)
            } finally {
                purgingNow.set(false)
            }
            if (!running.get() || paused.get()) return
        }

        // Lightweight background check for non-forced ReLife updates (shows side pill even when UI is closed)
        runCatching { UpdateOverlayController.checkInBackgroundIfDue(ctx) }

        // CPU, PID and RSS come from one batch below. Do not run another memory scan here.
        val clones = RobloxInspector.listInstalledClones(ctx)
        val deltaClones = clones.filter { it["isDelta"] == true }
        val deltaPkgs = deltaClones.map { it["pkg"].toString() }.toSet()
        clones.forEachIndexed { idx, clone ->
            val pkg = clone["pkg"].toString()
            val usesDelta = pkg in deltaPkgs
            val st = slotStates.compute(pkg) { _, old ->
                old?.takeIf { it.usesDelta == usesDelta } ?: SlotRuntime(usesDelta = usesDelta)
            }!!
            val slotNum = (clone["slotNumber"] as? Number)?.toInt() ?: (idx + 1)
            st.slotLabel = "#$slotNum"
            val started = LiveDashboard.launchTime(pkg)
            if (started > st.lastLaunchMs) st.startLoading(started)
        }
        val newCrashes = if (deltaPkgs.isEmpty()) emptyList() else
            runCatching { DeltaCrashWatcher.pollNewCrashes() }.getOrDefault(emptyList())
        for (crash in newCrashes) {
            if (crash.pkg !in deltaPkgs) continue
            val st = slotStates.getOrPut(crash.pkg) { SlotRuntime(usesDelta = true) }
            st.pendingCrashSummary = crash.shortSummary()
            st.freezeStrikes = 0
            st.lastCpuTicks = -1L
            st.state = "CRASHED"
            st.detail = crash.shortSummary()
            val detailMsg = buildString {
                append("💥 **Delta Crash Detected** (`${crash.pkg}`")
                if (st.username.isNotBlank()) append(" • @${st.username}")
                append(") — **${crash.signalName}**")
                if (crash.placeId.isNotBlank()) append(" | Place `${crash.placeId}`")
                if (crash.lastAction.isNotBlank()) append(" | Last: `${crash.lastAction}`")
                if (crash.faultAddress.isNotBlank()) append(" | Fault: `${crash.faultAddress}`")
            }
            sendWebhookAsync(cfg, detailMsg)
        }

        val storage = if (root && deltaClones.isNotEmpty()) DeltaCloneStorage.sync(ctx, installed = deltaClones) else DeltaCloneStorage.Result()
        val missingKeys = storage.missingKeys
        val pkgList = clones.map { it["pkg"].toString() }
        val now = System.currentTimeMillis()
        lastTickAtMs = now
        // Keep per-clone & shared relife_heartbeat.lua synced every 60s (only into existing Autoexecute folders)
        if (root && deltaPkgs.isNotEmpty() && (pendingHeartbeatSetup.getAndSet(false) || now - lastHeartbeatInstallMs >= 60_000L)) {
            lastHeartbeatInstallMs = now
            runCatching { DeltaHeartbeatManager.ensureScriptInstalled(ctx, deltaPkgs.toList()) }
        }
        // Single lightweight batched root call reads PID + VmRSS + CPU ticks for ALL clones at once!
        val procStatsOrNull = if (root && pkgList.isNotEmpty()) {
            RobloxInspector.readBatchProcessStatsChecked(pkgList)
        } else {
            emptyMap()
        }
        val procQueryValid = procStatsOrNull != null
        val procStats = procStatsOrNull ?: emptyMap()
        // The primary display's window list cannot determine whether a hosted game is visible.
        val floatingPkgs = pkgList.filterNot { LiveDashboard.hosting(it) }
        val visiblePkgs = if (root && floatingPkgs.isNotEmpty()) {
            RobloxInspector.readVisibleClonePackages(floatingPkgs)
        } else null

        val runningPkgs = mutableListOf<String>()
        val launchSecByPkg = mutableMapOf<String, Long>()
        val pkgToUserId = mutableMapOf<String, Long>()
        for (c in clones) {
            val p = c["pkg"].toString()
            val ps = procStats[p]
            val alive = LiveDashboard.hosting(p) || (ps?.first ?: 0) > 0 || (ps?.second ?: 0) > 0
            if (!alive) continue
            runningPkgs.add(p)
            val stExisting = slotStates[p]
            if (stExisting != null && stExisting.lastLaunchMs > 0L) {
                launchSecByPkg[p] = stExisting.lastLaunchMs / 1000L
            }
            if (p !in deltaPkgs) continue
            val uid = stExisting?.userId?.takeIf { it > 0L }
                ?: RobloxAccountChecker.getCached(p)?.userId?.takeIf { it > 0L }
                ?: 0L
            if (uid > 0L) pkgToUserId[p] = uid
        }
        val batchHeartbeats = if (pkgToUserId.isNotEmpty()) {
            runCatching { DeltaHeartbeatManager.readBatchHeartbeats(pkgToUserId) }.getOrDefault(emptyMap())
        } else emptyMap()
        val batchLogSignals = if (root && runningPkgs.isNotEmpty()) {
            runCatching { RobloxLogWatcher.scanBatchSignals(runningPkgs, launchSecByPkg) }.getOrDefault(emptyMap())
        } else emptyMap()

        val total = clones.size.coerceAtLeast(1)
        val activePkgs = pkgList.toSet()
        slotStates.keys.retainAll(activePkgs)

        var launchedThisTick = false
        val pkgsToCleanLogs = mutableListOf<String>()
        val hbScriptInstalled = deltaPkgs.isNotEmpty() && DeltaHeartbeatManager.isScriptInstalled()

        clones.forEachIndexed { idx, clone ->
            if (!running.get() || generation != displayGeneration.get()) return
            val pkg = clone["pkg"].toString()
            val label = clone["label"]?.toString() ?: pkg
            val pStat = procStats[pkg]
            val pid = pStat?.first ?: 0
            val ramMb = pStat?.second ?: ((clone["ramMb"] as? Number)?.toInt() ?: 0)
            val cpuTicks = pStat?.third ?: -1L
            val hosted = LiveDashboard.hosting(pkg)
            val usesDelta = pkg in deltaPkgs
            val st = slotStates[pkg] ?: return@forEachIndexed
            if (LiveDashboard.waiting(pkg)) {
                st.state = "WAITING"
                st.detail = "Live setup"
                st.hiddenWindowStrikes = 0
                st.freezeStrikes = 0
                st.blackScreenStrikes = 0
                st.lastLaunchMs = 0L
                return@forEachIndexed
            }
            val elapsedSinceLaunchSec = StartupGrace.elapsedSeconds(st.lastLaunchMs, now)
            val inGrace = elapsedSinceLaunchSec < cfg.startupGraceSec
            // If root confirms the clone's Linux process is dead (pid=0, ram=0) after startup/previous live PID,
            // NEVER let an empty black Live VirtualDisplay session mask the crash as "RUNNING"!
            // Fail-open when `procQueryValid` is false (root shell timed out during heavy 4-clone loading).
            val processConfirmedDead = root && procQueryValid && pid == 0 && ramMb == 0 && (st.lastPid > 0 || elapsedSinceLaunchSec >= 25L)
            val isRunning = if (processConfirmedDead) false else (hosted || pid > 0 || ramMb > 0)

            // Normal sessions use manual sign-in and the assigned game, never account storage.
            if (!usesDelta && !isRunning) {
                val game = targetForClone(cfg, pkg)
                if (game.placeId.isBlank() && game.privateServerUrl.isBlank()) {
                    st.state = "STOPPED"
                    st.detail = "Choose a game in Setup Rejoiner"
                    return@forEachIndexed
                }
            }
            val acct = if (root && usesDelta) RobloxAccountChecker.checkClone(pkg) else null
            if (acct != null && acct.username.isNotBlank()) st.username = acct.username
            if (acct != null && acct.userId > 0L) {
                st.userId = acct.userId
                ensureAvatarFetchedAsync(acct.userId)
            }
            if (acct != null && acct.state == RobloxAccountChecker.LoginState.LOGGED_OUT) {
                st.state = "LOGGED OUT"
                st.detail = acct.reason.ifBlank { "Signed out — please log in again" }
                if (acct.username.isBlank() && acct.userId <= 0L) {
                    st.username = ""
                    st.userId = 0L
                }
                st.freezeStrikes = 0
                st.disconnectStrikes = 0
                st.lastCpuTicks = -1L
                // If the Rejoiner itself launched this clone and it is confirmed LOGGED_OUT
                // (and the user is NOT actively expanded/focused on it to sign in), close it cleanly
                // so a logged-out login screen never stays open eating RAM.
                if (hosted && st.lastLaunchMs > 0L && LiveDashboard.focusedPkg != pkg) {
                    st.lastLaunchMs = 0L
                    LiveDashboard.stopSessionIfUnfocused(pkg)
                }
                if (!st.logoutAlertSent) {
                    st.logoutAlertSent = true
                    sendWebhookAsync(cfg, "🚪 **$label** (`$pkg`) is **LOGGED OUT** — skipping auto-rejoin until signed in.")
                }
                return@forEachIndexed
            } else if (acct?.state == RobloxAccountChecker.LoginState.LOGGED_IN) {
                st.logoutAlertSent = false
            }

            // Queue periodic cleanup of old Roblox log files once the clone/session is already detected
            // (always preserves the 2 newest log files so active writes & log parsing stay fast and safe).
            if (root && usesDelta) {
                val alreadyDetected = st.sawHeartbeatForLaunch ||
                    st.userId > 0L ||
                    acct?.state == RobloxAccountChecker.LoginState.LOGGED_IN ||
                    (isRunning && !inGrace)
                val dueForLogClean = if (st.lastLogCleanMs == 0L) {
                    alreadyDetected
                } else {
                    (now - st.lastLogCleanMs) >= LOG_CLEAN_INTERVAL_MS
                }
                if (dueForLogClean) {
                    st.lastLogCleanMs = now
                    pkgsToCleanLogs.add(pkg)
                }
            }

            if (!running.get() || generation != displayGeneration.get()) return
            if (paused.get()) {
                st.freezeStrikes = 0
                st.disconnectStrikes = 0
                st.state = "PAUSED"
                st.detail = if (isRunning) {
                    if (ramMb > 0) "Paused • ${ramMb}MB RAM" else "Paused • Running"
                } else {
                    "Paused • Stopped"
                }
                return@forEachIndexed
            }

            // 1) If Delta logged a native crash for THIS EXACT clone, immediately force-stop & rejoin ONLY this clone!
            val crashNote = st.pendingCrashSummary
            if (crashNote.isNotEmpty()) {
                val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                if (cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                    st.pendingCrashSummary = ""
                    st.freezeStrikes = 0
                    st.disconnectStrikes = 0
                    st.lastCpuTicks = -1L
                    if (root) RobloxInspector.stopPackage(pkg)
                    Thread.sleep(600L)
                    relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Delta Crash: $crashNote")
                    launchedThisTick = true
                } else {
                    st.state = "CRASHED"
                    st.detail = if (blocking != null) "Waiting for ${blocking.first} online" else "$crashNote (queued)"
                }
                return@forEachIndexed
            }

            if (isRunning) {
                st.initialLaunchPending = false
                st.missingProcessChecks = 0
                if (pid > 0 && pid != st.lastPid) {
                    st.lastPid = pid
                    st.lastCpuTicks = cpuTicks
                    st.freezeStrikes = 0
                    st.disconnectStrikes = 0
                }

                // Track real CPU activity from our single batched /proc/$pid/stat read!
                val cpuAlive = if (cpuTicks >= 0L && st.lastCpuTicks >= 0L) {
                    cpuTicks > st.lastCpuTicks
                } else {
                    true // fail-open: assume alive until proven stalled
                }
                if (cpuTicks >= 0L) {
                    st.lastCpuTicks = cpuTicks
                }
                if (cpuAlive) {
                    st.freezeStrikes = 0
                } else if (cfg.antiFreezeEnabled && (!inGrace || (!st.sawHeartbeatForLaunch && elapsedSinceLaunchSec >= StartupGrace.LOAD_FREEZE_MIN_ELAPSED_SEC))) {
                    st.freezeStrikes++
                }

                // 2) Detect clones whose process is still alive in Recents / background but window is closed/hidden
                val windowIsVisible = hosted || visiblePkgs == null || pkg in visiblePkgs
                if (!windowIsVisible && !inGrace) {
                    st.hiddenWindowStrikes++
                    st.state = "BACKGROUND"
                    st.detail = "Window closed / in tab (${st.hiddenWindowStrikes}/3)"
                    val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                    if (st.hiddenWindowStrikes >= 3 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                        st.hiddenWindowStrikes = 0
                        st.lastCpuTicks = -1L
                        st.freezeStrikes = 0
                        if (root) {
                            RobloxInspector.stopPackage(pkg)
                            Thread.sleep(600L)
                        }
                        relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Window closed / in background")
                        launchedThisTick = true
                    }
                    return@forEachIndexed
                } else if (windowIsVisible) {
                    st.hiddenWindowStrikes = 0
                }

                // 3) Delta Executor key prompt helper (works in BOTH Floating Mode AND Live Dashboard Mode!)
                // Skip prompts throughout the configured loading window.
                val shouldProbeKey = usesDelta && ((pkg in missingKeys) || !st.sawHeartbeatForLaunch)
                if (root && !inGrace && (hosted || windowIsVisible) && shouldProbeKey) {
                    val triggered = DeltaKeyHelper.triggerReceiveKeyAndNotify(
                        ctx = ctx,
                        pkg = pkg,
                        label = label,
                        username = st.username,
                        slotIndex = idx,
                        totalSlots = total,
                        liveHosted = hosted
                    ) { msg -> sendWebhookAsync(cfg, msg) }
                    if (triggered) {
                        st.state = "KEY NEEDED"
                        st.detail = "Sent link to Webhook & Dashboard"
                        return@forEachIndexed
                    }
                }

                // 4) Dual-layer in-game heartbeat & native Roblox log disconnect check
                // Catches Error 273 ("Same account launched"), 277, 278, 267, and "Experience ended"
                // even during startup grace (after 20s) and even before Delta loads!
                val nowSec = now / 1000L
                val launchSec = if (st.lastLaunchMs > 0L) st.lastLaunchMs / 1000L else 0L
                val hb = if (usesDelta) batchHeartbeats[pkg] else null
                // A previous session's ping must not mark a new game ready.
                val hbIsRelevant = hb != null && hb.placeId > 0L && (
                    if (launchSec > 0L) hb.tsSec >= launchSec
                    else (nowSec - hb.tsSec) <= 300L
                )

                val hbDisconnectLabel: String? = if (hbIsRelevant && hb != null && (hb.disconnected || hb.errorCode > 0)) {
                    when {
                        hb.errorCode == 273 || hb.errorMessage.contains("same account", ignoreCase = true) ->
                            "Same account launched (273)"
                        hb.errorMessage.contains("experience has ended", ignoreCase = true) ||
                            hb.errorMessage.contains("game has ended", ignoreCase = true) ->
                            "Experience ended"
                        hb.errorCode > 0 -> "Error ${hb.errorCode}"
                        else -> "Disconnected"
                    }
                } else null
                val logSignal = batchLogSignals[pkg]
                val logDisconnect = logSignal?.disconnect
                val logDisconnectLabel: String? = logDisconnect?.label

                // Detect autoplay / portal place teleports (e.g. Lobby -> Match/Raid) from BOTH
                // Lua LocalPlayer.OnTeleport AND Roblox's native log file, and grant a full 5-minute
                // teleport loading grace so laggy place transitions NEVER trigger false rejoins!
                val hbTeleportActive = hbIsRelevant && hb != null && (
                    hb.teleporting ||
                        (hb.teleportTsSec > 0L && (nowSec - hb.teleportTsSec) <= TELEPORT_GRACE_SEC && hb.tsSec <= hb.teleportTsSec + 5L)
                    )
                val placeChanged = hbIsRelevant && hb != null && hb.placeId > 0L &&
                    st.lastPlaceId > 0L && hb.placeId != st.lastPlaceId
                if (hbIsRelevant && hb != null && hb.placeId > 0L) {
                    st.lastPlaceId = hb.placeId
                }
                if (hbTeleportActive || placeChanged || (logSignal?.teleporting == true && (st.sawHeartbeatForLaunch || elapsedSinceLaunchSec >= 20L))) {
                    st.teleportingUntilMs = maxOf(st.teleportingUntilMs, now + TELEPORT_GRACE_SEC * 1000L)
                }
                // Clear teleport grace early once a fresh non-teleporting heartbeat arrives in the new place!
                if (hbIsRelevant && hb != null && !hb.teleporting && hb.placeId > 0L &&
                    !hbTeleportActive && !placeChanged &&
                    (nowSec - hb.tsSec) <= 25L &&
                    (hb.teleportTsSec == 0L || hb.tsSec > hb.teleportTsSec + 5L)
                ) {
                    if (st.teleportingUntilMs > 0L && logSignal?.teleporting != true) {
                        st.teleportingUntilMs = 0L
                    }
                }
                val inTeleportGrace = st.teleportingUntilMs > now

                val isDuplicateAccount273 = (hbIsRelevant && hb?.errorCode == 273) || logDisconnect?.code == 273
                val activeDisconnectLabel: String? = when {
                    hbDisconnectLabel != null -> hbDisconnectLabel
                    inTeleportGrace && !isDuplicateAccount273 -> null
                    else -> logDisconnectLabel
                }
                val requiredDisconnectStrikes = if (hbDisconnectLabel != null || isDuplicateAccount273) 2 else 3

                // Explicit disconnect / Error 273 ("Same account launched"): allow after 20s post-launch
                // Require consecutive checks (3 for log-only disconnects so teleport teardown never false-triggers).
                if (activeDisconnectLabel != null && elapsedSinceLaunchSec >= 20L) {
                    st.disconnectStrikes++
                    st.state = "DISCONNECTED"
                    val nowDisc = System.currentTimeMillis()
                    val blocking = findBlockingLoadingClone(pkg, nowDisc, cfg, hbScriptInstalled)
                    st.detail = if (st.disconnectStrikes >= requiredDisconnectStrikes && blocking != null) {
                        "Waiting for ${blocking.first} online"
                    } else {
                        "$activeDisconnectLabel (${st.disconnectStrikes}/$requiredDisconnectStrikes)"
                    }
                    if (st.disconnectStrikes >= requiredDisconnectStrikes && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(nowDisc, cfg)) {
                        st.disconnectStrikes = 0
                        st.sawHeartbeatForLaunch = false
                        st.firstOnlineAtMs = 0L
                        st.teleportingUntilMs = 0L
                        st.lastPlaceId = 0L
                        st.pingMs = 0
                        st.freezeStrikes = 0
                        st.lastCpuTicks = -1L
                        if (root) RobloxInspector.stopPackage(pkg)
                        Thread.sleep(600L)
                        relaunchClone(ctx, pkg, label, idx, total, cfg, st, activeDisconnectLabel)
                        launchedThisTick = true
                    }
                    return@forEachIndexed
                } else {
                    st.disconnectStrikes = 0
                }

                // During an active place teleport (Lobby -> Raid/Stage), never kill for stale ping,
                // black transition screens, or map-load CPU spikes!
                if (inTeleportGrace) {
                    st.freezeStrikes = 0
                    st.blackScreenStrikes = 0
                    st.homeScreenStrikes = 0
                    st.noGameStrikes = 0
                    st.dcModalStrikes = 0
                    if (hbIsRelevant && hb != null) {
                        if (!st.sawHeartbeatForLaunch) st.firstOnlineAtMs = now
                        st.sawHeartbeatForLaunch = true
                        st.pingMs = hb.pingMs
                    }
                    val remSec = ((st.teleportingUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
                    st.state = "RUNNING"
                    st.detail = if (ramMb > 0) "Teleporting (${remSec}s grace) • ${ramMb}MB" else "Teleporting (${remSec}s grace)"
                    return@forEachIndexed
                }

                var hbStatusTag = ""
                if (hbIsRelevant && hb != null) {
                    if (!st.sawHeartbeatForLaunch) {
                        st.firstOnlineAtMs = now
                    }
                    st.sawHeartbeatForLaunch = true
                    st.lastUsedLowPopJobId = ""
                    st.noGameStrikes = 0
                    st.noGameForceStopNext = false
                    st.pingMs = hb.pingMs
                    val ageSec = (nowSec - hb.tsSec).coerceAtLeast(0L)

                    // Single-snapshot visual guard for stale-heartbeat clones: catches BOTH
                    // Roblox's gray "Disconnected / Error 277" modal AND solid black/white displays.
                    // Throttled strictly (>= 60s between captures) so ImageReader swaps never stall live tiles.
                    if (ageSec >= 60L && usesDelta && hosted && root && (now - st.lastVisualCheckMs) >= VISUAL_CHECK_INTERVAL_MS) {
                        st.lastVisualCheckMs = now
                        val visual = inspectVirtualDisplayVisualState(ctx, pkg)
                        if (visual == "DISCONNECTED_MODAL" && elapsedSinceLaunchSec >= 25L) {
                            st.dcModalStrikes++
                            st.blackScreenStrikes = 0
                            st.state = "DISCONNECTED"
                            val nowDc = System.currentTimeMillis()
                            val blocking = findBlockingLoadingClone(pkg, nowDc, cfg, hbScriptInstalled)
                            st.detail = if (st.dcModalStrikes >= 2 && blocking != null) {
                                "Waiting for ${blocking.first} online"
                            } else {
                                "Disconnected popup (${st.dcModalStrikes}/2)"
                            }
                            if (st.dcModalStrikes >= 2 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(nowDc, cfg)) {
                                st.dcModalStrikes = 0
                                st.sawHeartbeatForLaunch = false
                                st.firstOnlineAtMs = 0L
                                st.lastCpuTicks = -1L
                                st.freezeStrikes = 0
                                relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Disconnected popup on screen")
                                launchedThisTick = true
                            }
                            return@forEachIndexed
                        } else {
                            st.dcModalStrikes = 0
                        }
                        if (ageSec >= 120L && !inGrace && (visual == "BLACK" || visual == "WHITE")) {
                            st.blackScreenStrikes++
                            st.state = if (visual == "WHITE") "WHITE SCREEN" else "BLACK SCREEN"
                            val nowBlank = System.currentTimeMillis()
                            val blocking = findBlockingLoadingClone(pkg, nowBlank, cfg, hbScriptInstalled)
                            st.detail = if (st.blackScreenStrikes >= 4 && blocking != null) {
                                "Waiting for ${blocking.first} online"
                            } else {
                                "$visual display (${st.blackScreenStrikes}/4)"
                            }
                            if (st.blackScreenStrikes >= 4 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(nowBlank, cfg)) {
                                st.blackScreenStrikes = 0
                                st.sawHeartbeatForLaunch = false
                                st.firstOnlineAtMs = 0L
                                st.lastCpuTicks = -1L
                                st.freezeStrikes = 0
                                relaunchClone(ctx, pkg, label, idx, total, cfg, st, "$visual screen (stale HB ${ageSec}s)")
                                launchedThisTick = true
                            }
                            return@forEachIndexed
                        } else {
                            st.blackScreenStrikes = 0
                        }
                    } else {
                        st.dcModalStrikes = 0
                        st.blackScreenStrikes = 0
                    }

                    // CRITICAL FIX: A stale heartbeat while CPU is STILL ALIVE just means Roblox is lagging / teleporting!
                    // NEVER force-stop a lagging clone! Only relaunch if BOTH heartbeat is stale >= 300s AND CPU froze for 5 checks!
                    if (ageSec >= 300L && !cpuAlive && st.freezeStrikes >= 5 && cfg.antiFreezeEnabled && !inGrace) {
                        st.state = "FROZEN"
                        val nowFreeze = System.currentTimeMillis()
                        val blocking = findBlockingLoadingClone(pkg, nowFreeze, cfg, hbScriptInstalled)
                        st.detail = if (blocking != null) "Waiting for ${blocking.first} online" else "Frozen (HB ${ageSec}s + CPU dead)"
                        if (!launchedThisTick && blocking == null && canLaunchNow(nowFreeze, cfg)) {
                            st.sawHeartbeatForLaunch = false
                            st.firstOnlineAtMs = 0L
                            st.pingMs = 0
                            st.freezeStrikes = 0
                            st.lastCpuTicks = -1L
                            if (root) RobloxInspector.stopPackage(pkg)
                            Thread.sleep(800L)
                            relaunchClone(ctx, pkg, label, idx, total, cfg, st, "True freeze (HB ${ageSec}s + CPU stalled)")
                            launchedThisTick = true
                        }
                        return@forEachIndexed
                    } else if (ageSec >= 90L && !inGrace) {
                        hbStatusTag = "Lagging • "
                    }
                } else {
                    st.pingMs = 0
                    // Live Dashboard single-snapshot visual guard (ported from Pilot App!):
                    // Catches (1) Roblox gray Disconnected/Error 277 modal (2 strikes),
                    // (2) Roblox light-mode Home screen ("For you / Chat", 2 strikes), and
                    // (3) Solid black/white hung displays (3 strikes) — even when Lua never loaded!
                    val cloneTarget = targetForClone(cfg, pkg)
                    val hasConfiguredTarget = cloneTarget.placeId.isNotBlank() || cloneTarget.privateServerUrl.isNotBlank()
                    val minVisualElapsedSec = if (inGrace && cpuAlive) 120L else 90L
                    val pastVisualWindow = st.lastLaunchMs == 0L || elapsedSinceLaunchSec >= minVisualElapsedSec
                    val visualCooldownReady = (now - st.lastVisualCheckMs) >= VISUAL_CHECK_INTERVAL_MS
                    if (hosted && root && pastVisualWindow && visualCooldownReady && !st.sawHeartbeatForLaunch) {
                        st.lastVisualCheckMs = now
                        val visual = inspectVirtualDisplayVisualState(ctx, pkg)
                        if (visual == "DISCONNECTED_MODAL") {
                            st.dcModalStrikes++
                            st.homeScreenStrikes = 0
                            st.blackScreenStrikes = 0
                            st.state = "DISCONNECTED"
                            val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                            st.detail = if (st.dcModalStrikes >= 2 && blocking != null) {
                                "Waiting for ${blocking.first} online"
                            } else {
                                "Disconnected popup (${st.dcModalStrikes}/2)"
                            }
                            if (st.dcModalStrikes >= 2 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                                st.dcModalStrikes = 0
                                st.lastCpuTicks = -1L
                                st.freezeStrikes = 0
                                relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Disconnected popup on screen")
                                launchedThisTick = true
                            }
                            return@forEachIndexed
                        } else {
                            st.dcModalStrikes = 0
                        }

                        val pastHomeWindow = st.lastLaunchMs == 0L || elapsedSinceLaunchSec >= 45L
                        if (visual == "ROBLOX_HOME" && pastHomeWindow && hasConfiguredTarget) {
                            st.homeScreenStrikes++
                            st.blackScreenStrikes = 0
                            st.state = "LOBBY"
                            val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                            st.detail = if (st.homeScreenStrikes >= 2 && blocking != null) {
                                "Waiting for ${blocking.first} online"
                            } else {
                                "Stuck on Roblox Home (${st.homeScreenStrikes}/2)"
                            }
                            if (st.homeScreenStrikes >= 2 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                                st.homeScreenStrikes = 0
                                st.lastCpuTicks = -1L
                                st.freezeStrikes = 0
                                relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Stuck on Roblox Home")
                                launchedThisTick = true
                            }
                            return@forEachIndexed
                        } else {
                            st.homeScreenStrikes = 0
                        }

                        val pastBlankStartupWindow = st.lastLaunchMs == 0L || elapsedSinceLaunchSec >= 45L
                        if (usesDelta && pastBlankStartupWindow && (visual == "BLACK" || visual == "WHITE")) {
                            st.blackScreenStrikes++
                            st.state = if (visual == "WHITE") "WHITE SCREEN" else "BLACK SCREEN"
                            val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                            st.detail = if (st.blackScreenStrikes >= 3 && blocking != null) {
                                "Waiting for ${blocking.first} online"
                            } else {
                                "$visual display (${st.blackScreenStrikes}/3)"
                            }
                            if (st.blackScreenStrikes >= 3 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                                st.blackScreenStrikes = 0
                                st.lastCpuTicks = -1L
                                st.freezeStrikes = 0
                                relaunchClone(ctx, pkg, label, idx, total, cfg, st, "$visual screen / hung display")
                                launchedThisTick = true
                            }
                            return@forEachIndexed
                        } else {
                            st.blackScreenStrikes = 0
                        }
                    } else {
                        st.dcModalStrikes = 0
                        st.homeScreenStrikes = 0
                        st.blackScreenStrikes = 0
                    }

                    // Only detect Home/Lobby via missing heartbeat if WE actually launched this clone
                    // (`st.lastLaunchMs > 0L`), well past grace (+60s buffer), for 4 consecutive checks.
                    val wellPastGrace = st.lastLaunchMs > 0L && elapsedSinceLaunchSec >= (cfg.startupGraceSec + 60L)
                    val canCheckLobby = usesDelta && wellPastGrace &&
                        st.userId > 0L &&
                        hasConfiguredTarget &&
                        cpuAlive &&
                        hbScriptInstalled &&
                        pkg !in missingKeys && pkg !in storage.keyConflicts
                    if (canCheckLobby && !st.sawHeartbeatForLaunch) {
                        st.noGameStrikes++
                        st.state = "LOBBY"
                        val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                        st.detail = if (st.noGameStrikes >= 4 && blocking != null) {
                            "Waiting for ${blocking.first} online"
                        } else {
                            "No game heartbeat (${st.noGameStrikes}/4)"
                        }
                        if (st.noGameStrikes >= 4 && cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                            st.noGameStrikes = 0
                            st.lastCpuTicks = -1L
                            st.freezeStrikes = 0
                            if (root) {
                                RobloxInspector.stopPackage(pkg)
                                Thread.sleep(600L)
                            }
                            relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Stuck on Home/Lobby")
                            launchedThisTick = true
                        }
                        return@forEachIndexed
                    }
                }

                // 5) Pure CPU-dead freeze fallback:
                // - After grace: 4 consecutive polls (~80s) with literally 0 CPU ticks
                // - During loading grace: 5 consecutive polls (~100s) with literally 0 CPU ticks after 60s elapsed
                //   (never kills a slow-loading clone whose CPU is still ticking!)
                val hardFrozenLoading = StartupGrace.isHardFrozenDuringLoad(
                    inGrace, st.sawHeartbeatForLaunch, cpuAlive, elapsedSinceLaunchSec, st.freezeStrikes
                )
                val hardFrozenPostGrace = !inGrace && !cpuAlive && st.freezeStrikes >= 4
                if (cfg.antiFreezeEnabled && root && pid > 0 && (hardFrozenPostGrace || hardFrozenLoading)) {
                    st.state = "FROZEN"
                    val blocking = findBlockingLoadingClone(pkg, now, cfg, hbScriptInstalled)
                    val needed = if (hardFrozenLoading) StartupGrace.LOAD_FREEZE_STRIKES else 4
                    st.detail = if (blocking != null) {
                        "Waiting for ${blocking.first} online"
                    } else {
                        "CPU completely frozen (${st.freezeStrikes}/$needed)"
                    }
                    if (!launchedThisTick && blocking == null && canLaunchNow(now, cfg)) {
                        st.freezeStrikes = 0
                        st.lastCpuTicks = -1L
                        RobloxInspector.stopPackage(pkg)
                        Thread.sleep(800L)
                        val freezeReason = if (hardFrozenLoading) "Frozen during load (0 CPU)" else "Frozen CPU detected"
                        relaunchClone(ctx, pkg, label, idx, total, cfg, st, freezeReason)
                        launchedThisTick = true
                    }
                    return@forEachIndexed
                }

                val settleRemSec = if (st.sawHeartbeatForLaunch && st.firstOnlineAtMs > 0L) {
                    StartupGrace.remainingSettleSeconds(st.firstOnlineAtMs, now)
                } else 0L
                val loading = inGrace && (!st.sawHeartbeatForLaunch || settleRemSec > 0L)
                st.state = if (loading) "STARTING" else "RUNNING"
                st.detail = if (pkg in storage.keyConflicts) {
                    "Different Delta keys • use Put Delta Key"
                } else if (pkg in storage.keyErrors) {
                    "Delta license write failed • retrying"
                } else if (pkg in storage.scriptErrors) {
                    "AutoExecute write failed • retrying"
                } else if (pkg in missingKeys) {
                    "Delta key needed • use Put Delta Key"
                } else if (loading) {
                    val ramSuffix = if (ramMb > 0) " • ${ramMb}MB" else ""
                    if (st.sawHeartbeatForLaunch && settleRemSec > 0L) {
                        "Settling (${settleRemSec}s)$ramSuffix"
                    } else {
                        "Loading (${cfg.startupGraceSec - elapsedSinceLaunchSec}s grace)$ramSuffix"
                    }
                } else {
                    val pingPart = if (st.pingMs > 0) "${st.pingMs}ms • " else hbStatusTag
                    if (ramMb > 0) "${pingPart}${ramMb}MB RAM" else "${pingPart}Active"
                }
            } else {
                st.missingProcessChecks++
                // If BOTH the Live display is closed (showing ▶ Launch) AND the Linux process is dead
                // after 20s, never keep pretending it's "Starting (267s grace)" — release & requeue immediately!
                val displayLost = !hosted && elapsedSinceLaunchSec >= 20L
                if (!displayLost && StartupGrace.waitForProcess(inGrace, st.lastPid > 0, st.missingProcessChecks, elapsedSinceLaunchSec)) {
                    st.state = "STARTING"
                    st.detail = "Starting (${cfg.startupGraceSec - elapsedSinceLaunchSec}s grace)"
                    return@forEachIndexed
                }
                st.lastPid = 0
                st.lastCpuTicks = -1L
                st.freezeStrikes = 0
                st.disconnectStrikes = 0
                st.hiddenWindowStrikes = 0
                st.noGameStrikes = 0
                st.blackScreenStrikes = 0
                st.noGameForceStopNext = false
                st.pingMs = 0
                st.sawHeartbeatForLaunch = false
                st.firstOnlineAtMs = 0L

                // Never auto-launch a clone that has NO verified session, NO cookie candidate,
                // and NO username/UID on disk (e.g., user opened it to try logging in and cancelled).
                val hasKnownAccount = acct == null ||
                    acct.state == RobloxAccountChecker.LoginState.LOGGED_IN ||
                    acct.hasCookieCandidate ||
                    acct.username.isNotBlank() ||
                    acct.userId > 0L ||
                    st.username.isNotBlank() ||
                    st.userId > 0L
                if (!hasKnownAccount) {
                    st.lastLaunchMs = 0L
                    if (hosted && LiveDashboard.focusedPkg != pkg) {
                        LiveDashboard.stopSessionIfUnfocused(pkg)
                    }
                    st.state = "LOGGED OUT"
                    st.detail = acct?.reason?.ifBlank { "No active Roblox session" } ?: "No active Roblox session"
                    return@forEachIndexed
                }

                val nowCheck = System.currentTimeMillis()
                // Sequential online launch gate: wait for the currently launching clone to come online
                // (heartbeat + 20s map settle) before starting the next clone so CPU/RAM never choke.
                val blocking = findBlockingLoadingClone(pkg, nowCheck, cfg, hbScriptInstalled)
                if (cfg.autoRelaunchCrashed && !launchedThisTick && blocking == null && canLaunchNow(nowCheck, cfg)) {
                    val isFresh = st.initialLaunchPending
                    relaunchClone(
                        ctx, pkg, label, idx, total, cfg, st,
                        reason = if (isFresh) "Fresh start" else "Closed / Crashed",
                        isInitialLaunch = isFresh
                    )
                    launchedThisTick = true
                } else {
                    st.lastLaunchMs = 0L
                    // Release empty dead VirtualDisplay while queued so GPU/SurfaceFlinger memory stays free.
                    if (hosted && LiveDashboard.focusedPkg != pkg) {
                        LiveDashboard.stopSessionIfUnfocused(pkg)
                    }
                    st.state = "STOPPED"
                    val cooldownSec = remainingLaunchCooldownSec(System.currentTimeMillis(), cfg)
                    st.detail = when {
                        !cfg.autoRelaunchCrashed -> "Stopped (auto-relaunch off)"
                        blocking != null && blocking.second > 0L -> "Settling ${blocking.first} (${blocking.second}s)"
                        blocking != null -> "Waiting for ${blocking.first} online"
                        cooldownSec > 0L -> "Startup cooldown (${cooldownSec}s)"
                        else -> "Queued (anti-lag stagger)"
                    }
                }
            }
        }

        if (root) {
            val cleanCrashes = (now - lastCrashLogCleanMs) >= LOG_CLEAN_INTERVAL_MS
            if (pkgsToCleanLogs.isNotEmpty() || cleanCrashes) {
                if (cleanCrashes) lastCrashLogCleanMs = now
                scheduleOldRobloxLogCleanupAsync(pkgsToCleanLogs.toList(), cleanCrashes)
            }
        }
    }

    /**
     * Periodically removes old Roblox log files (keeping the newest 2 files in each log folder)
     * and old already-processed Delta crash logs (keeping the newest 5) on a background thread
     * so disk log parsing stays fast and doesn't add lag during long AFK sessions.
     */
    private fun scheduleOldRobloxLogCleanupAsync(pkgs: List<String>, cleanCrashes: Boolean) {
        if (!logCleanupInFlight.compareAndSet(false, true)) return
        Thread {
            try {
                val safePkgs = pkgs.filter { it.matches(Regex("[a-zA-Z0-9._]+")) }
                val sb = StringBuilder()
                for (pkg in safePkgs) {
                    sb.append(
                        "for d in '/data/data/$pkg/cache/logs' '/data/data/$pkg/files/appData/logs' " +
                            "'/data/media/0/Android/data/$pkg/files/logs' '/storage/emulated/0/Android/data/$pkg/files/logs'; do " +
                            "[ -d \"\$d\" ] || continue; " +
                            "i=0; " +
                            "ls -1t \"\$d\" 2>/dev/null | while IFS= read -r f; do " +
                            "case \"\$f\" in *.log|*.txt) " +
                            "[ -f \"\$d/\$f\" ] || continue; " +
                            "i=\$((i+1)); " +
                            "if [ \"\$i\" -gt 2 ]; then rm -f \"\$d/\$f\" 2>/dev/null; fi;; " +
                            "esac; " +
                            "done; " +
                            "done; "
                    )
                }
                if (cleanCrashes) {
                    sb.append(
                        "cd_dir='/storage/emulated/0/Delta/Crashes'; " +
                            "if [ -d \"\$cd_dir\" ]; then " +
                            "i=0; " +
                            "ls -1t \"\$cd_dir\" 2>/dev/null | while IFS= read -r f; do " +
                            "case \"\$f\" in Crash-*.txt) " +
                            "[ -f \"\$cd_dir/\$f\" ] || continue; " +
                            "i=\$((i+1)); " +
                            "if [ \"\$i\" -gt 5 ]; then rm -f \"\$cd_dir/\$f\" 2>/dev/null; fi;; " +
                            "esac; " +
                            "done; " +
                            "fi; "
                    )
                }
                val cmd = sb.toString().trim()
                if (cmd.isNotEmpty()) {
                    RobloxInspector.execRoot(cmd, timeoutSec = 15L)
                }
            } catch (_: Throwable) {
            } finally {
                logCleanupInFlight.set(false)
            }
        }.apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun restartDeltaProcesses(ctx: Context) {
        if (!running.get() || LiveDashboard.enabled()) return
        for (pkg in RobloxInspector.deltaPackages(ctx)) {
            if (!running.get() || LiveDashboard.enabled()) return
            RobloxInspector.stopPackage(pkg)
        }
    }

    private fun findBlockingLoadingClone(
        excludingPkg: String,
        nowMs: Long,
        cfg: Config,
        hbScriptInstalled: Boolean
    ): Pair<String, Long>? {
        for ((otherPkg, otherSt) in slotStates) {
            if (otherPkg == excludingPkg) continue
            val activeLoading = otherSt.state == "STARTING" ||
                (otherSt.state == "RUNNING" && LiveDashboard.hosting(otherPkg))
            val expectsHb = otherSt.usesDelta && hbScriptInstalled && otherSt.userId > 0L
            val blocking = StartupGrace.isBlockingNextLaunch(
                otherSt.lastLaunchMs,
                otherSt.firstOnlineAtMs,
                otherSt.sawHeartbeatForLaunch,
                expectsHb,
                activeLoading,
                nowMs,
                cfg.startupGraceSec,
                cfg.staggerDelaySec
            )
            if (blocking) {
                val tag = otherSt.slotLabel.ifBlank { "clone" }
                val settleRem = if (otherSt.sawHeartbeatForLaunch && otherSt.firstOnlineAtMs > 0L) {
                    StartupGrace.remainingSettleSeconds(otherSt.firstOnlineAtMs, nowMs)
                } else 0L
                return tag to settleRem
            }
        }
        return null
    }

    private fun remainingLaunchCooldownSec(nowMs: Long, cfg: Config): Long {
        if (lastGlobalLaunchMs == 0L) return 0L
        val cooldownMs = cfg.staggerDelaySec.coerceIn(10, 180) * 1000L
        val remMs = cooldownMs - (nowMs - lastGlobalLaunchMs)
        return if (remMs > 0L) (remMs + 999L) / 1000L else 0L
    }

    private fun canLaunchNow(nowMs: Long, cfg: Config): Boolean {
        return remainingLaunchCooldownSec(nowMs, cfg) == 0L
    }

    /**
     * Single-snapshot visual inspector ported from Pilot App (`Rejoiner.kt`):
     * Detects (1) solid BLACK / WHITE hung displays (including pillarboxed portrait white screens),
     * (2) Roblox centered gray Disconnected / Error 277 modal with bright-white Reconnect button, and
     * (3) Roblox light-mode Home screen ("For you / Chat") — all in one bitmap capture.
     */
    private fun inspectVirtualDisplayVisualState(ctx: Context, pkg: String): String? {
        // Never interrupt the clone currently focused/played by the user with an ImageReader surface swap.
        if (LiveDashboard.focusedPkg == pkg) return null
        val bmp = RootDisplayClient.captureSnapshot(ctx, pkg) ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 16 || h < 16) return null
            val stepX = (w / 16).coerceAtLeast(1)
            val stepY = (h / 16).coerceAtLeast(1)
            var total = 0
            var dark = 0
            var white = 0
            var y = stepY / 2
            while (y < h) {
                var x = stepX / 2
                while (x < w) {
                    val px = bmp.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    if (r <= 12 && g <= 12 && b <= 12) dark++
                    else if (r >= 244 && g >= 244 && b >= 244) white++
                    total++
                    x += stepX
                }
                y += stepY
            }
            if (total <= 0) return null
            val darkRatio = dark.toFloat() / total.toFloat()
            val whiteRatio = white.toFloat() / total.toFloat()
            val blankRatio = (dark + white).toFloat() / total.toFloat()
            if (darkRatio >= 0.97f) return "BLACK"
            if (whiteRatio >= 0.97f || (blankRatio >= 0.96f && whiteRatio >= 0.15f)) return "WHITE"

            // Detect centered gray Disconnected modal (#393B3D) + bright-white Reconnect/Leave button
            if (w >= 180 && h >= 100 && detectDisconnectedModal(bmp, w, h)) {
                return "DISCONNECTED_MODAL"
            }

            // Detect Roblox Light-Mode Home screen (#FFFFFF/#F2F4F5 background with dark icons/text,
            // distinct from a 97%+ solid white splash screen).
            if (w >= 180 && h >= 100 && detectRobloxLightHome(bmp, w, h)) {
                return "ROBLOX_HOME"
            }
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun detectDisconnectedModal(bmp: android.graphics.Bitmap, w: Int, h: Int): Boolean {
        val step = if (w >= 700 || h >= 400) 4 else 2
        val cx1 = (w * 0.25f).toInt()
        val cx2 = (w * 0.75f).toInt()
        val cy1 = (h * 0.14f).toInt()
        val cy2 = (h * 0.68f).toInt()
        var grayCount = 0
        var grayTot = 0
        var y = cy1
        while (y <= cy2) {
            var x = cx1
            while (x <= cx2) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                grayTot++
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                if (r in 46..74 && (maxC - minC) <= 9) grayCount++
                x += step
            }
            y += step
        }
        val grayRatio = if (grayTot > 0) grayCount.toFloat() / grayTot.toFloat() else 0f
        if (grayRatio < 0.58f) return false

        val wy1 = (h * 0.62f).toInt()
        val wy2 = (h * 0.94f).toInt().coerceAtMost(h - 1)
        val wx1 = (w * 0.24f).toInt()
        val wx2 = (w * 0.76f).toInt()
        val rx1 = (w * 0.50f).toInt()
        val rx2 = (w * 0.75f).toInt()
        var whiteRows = 0
        var bestFullWhite = 0f
        var bestRightWhite = 0f
        var wy = wy1
        while (wy <= wy2) {
            var wFull = 0
            var tFull = 0
            var wRight = 0
            var tRight = 0
            var wx = wx1
            while (wx <= wx2) {
                val px = bmp.getPixel(wx, wy)
                val isWhite = ((px shr 16) and 0xFF) >= 225 &&
                    ((px shr 8) and 0xFF) >= 225 &&
                    (px and 0xFF) >= 225
                tFull++
                if (isWhite) wFull++
                if (wx in rx1..rx2) {
                    tRight++
                    if (isWhite) wRight++
                }
                wx += 2
            }
            val fullFrac = if (tFull > 0) wFull.toFloat() / tFull.toFloat() else 0f
            val rightFrac = if (tRight > 0) wRight.toFloat() / tRight.toFloat() else 0f
            if (fullFrac > bestFullWhite) bestFullWhite = fullFrac
            if (rightFrac > bestRightWhite) bestRightWhite = rightFrac
            if (fullFrac >= 0.76f || rightFrac >= 0.76f) whiteRows++
            wy += 2
        }
        val totalScanRows = maxOf(1, (wy2 - wy1) / 2)
        val whiteRowFrac = whiteRows.toFloat() / totalScanRows.toFloat()
        return (bestFullWhite >= 0.78f || bestRightWhite >= 0.78f) && whiteRowFrac >= 0.12f
    }

    private fun detectRobloxLightHome(bmp: android.graphics.Bitmap, w: Int, h: Int): Boolean {
        // Trim any black pillarbox sidebars when a portrait Home screen is centered on a landscape buffer
        var left = 0
        var right = w - 1
        val midY = h / 2
        while (left < w / 3) {
            val px = bmp.getPixel(left, midY)
            if (((px shr 16) and 0xFF) > 18 || ((px shr 8) and 0xFF) > 18 || (px and 0xFF) > 18) break
            left += 4
        }
        while (right > (w * 2) / 3) {
            val px = bmp.getPixel(right, midY)
            if (((px shr 16) and 0xFF) > 18 || ((px shr 8) and 0xFF) > 18 || (px and 0xFF) > 18) break
            right -= 4
        }
        if (right - left < 120) {
            left = 0
            right = w - 1
        }
        var white = 0
        var nonWhiteContent = 0
        var tot = 0
        var whiteRows = 0
        var totRows = 0
        var y = 0
        while (y < h) {
            var rw = 0
            var rt = 0
            var x = left
            while (x <= right) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                tot++
                rt++
                if (r >= 230 && g >= 230 && b >= 230) {
                    white++
                    rw++
                } else if (r <= 180 || g <= 180 || b <= 180) {
                    nonWhiteContent++
                }
                x += 4
            }
            totRows++
            if (rt > 0 && rw.toFloat() / rt.toFloat() >= 0.45f) whiteRows++
            y += 4
        }
        val whitePct = if (tot > 0) white.toFloat() / tot.toFloat() else 0f
        val contentPct = if (tot > 0) nonWhiteContent.toFloat() / tot.toFloat() else 0f
        val whiteRowFrac = if (totRows > 0) whiteRows.toFloat() / totRows.toFloat() else 0f
        return whitePct in 0.34f..0.95f && contentPct >= 0.04f && whiteRowFrac >= 0.32f
    }

    private fun relaunchClone(
        ctx: Context,
        pkg: String,
        label: String,
        idx: Int,
        total: Int,
        cfg: Config,
        st: SlotRuntime,
        reason: String,
        isInitialLaunch: Boolean = false
    ) {
        // Pre-launch optimization: auto-heal any root-owned /files directory, clear stale Roblox HTTP cache/logs,
        // and sync per-clone Potato FFlags only when explicitly enabled (never touches Delta runtime or login data).
        if (st.usesDelta && RobloxInspector.isRootAvailable()) {
            runCatching {
                if (cfg.wipeCacheBeforeLaunch) {
                    if (LiveDashboard.hosting(pkg)) RobloxInspector.stopPackage(pkg)
                    DeviceOptimizer.wipeCacheAndLogsBeforeLaunch(pkg)
                }
                DeviceOptimizer.applyFFlagsForPackages(ctx, listOf(pkg), cfg.potatoFFlagsEnabled, cfg.targetFpsCap)
            }
        }
        // If the previous launch used a low-pop gameInstanceId and never reached in-game
        // (e.g. "This experience has ended" when a server closed mid-load), fall back to a
        // normal Place ID join on this retry so it always connects cleanly.
        val allowLowPop = cfg.joinLowPopServers && (st.sawHeartbeatForLaunch || st.lastUsedLowPopJobId.isEmpty())
        val deepLink = resolveLaunchUri(targetForClone(cfg, pkg), cfg, idx, allowLowPop)
        st.lastUsedLowPopJobId = if (allowLowPop) {
            Regex("[?&]gameInstanceId=([^&]+)", RegexOption.IGNORE_CASE).find(deepLink)?.groupValues?.get(1).orEmpty()
        } else {
            ""
        }
        // Only null delegates to floating mode. If Live Mode is persisted, NEVER launch floating clones!
        // If already hosted (e.g. crashed/black VirtualDisplay), tear down & recreate the display cleanly.
        val liveOk = if (LiveDashboard.hosting(pkg)) {
            LiveDashboard.relaunchFresh(ctx, pkg, deepLink)
        } else {
            LiveDashboard.launch(ctx, pkg, deepLink)
        }
        val ok = liveOk ?: run {
            if (RobloxInspector.isRootAvailable()) {
                RobloxInspector.execRoot("am start -n '${ctx.packageName}/.MainActivity' -f 0x10000000 >/dev/null 2>&1", timeoutSec = 5L)
            }
            false
        }
        val launchDoneAt = System.currentTimeMillis()
        if (ok) st.startLoading(launchDoneAt) else st.lastLaunchMs = 0L
        lastGlobalLaunchMs = launchDoneAt
        if (ok) {
            st.initialLaunchPending = false
            if (st.usesDelta) DeltaCloneStorage.checkAfterLaunch(ctx)
            st.state = "STARTING"
            if (isInitialLaunch) {
                st.detail = "Launching fresh..."
                sendWebhookAsync(cfg, "🚀 **Launched $label** (`$pkg`) — Fresh start")
            } else {
                st.relaunchCount++
                totalRelaunches++
                st.detail = "Relaunched ($reason)"
                sendWebhookAsync(cfg, "⚡ **Relaunched $label** (`$pkg`) — $reason")
            }
        } else {
            st.state = "STOPPED"
            st.detail = "Launch failed ($reason)"
        }
    }

    private fun targetForClone(cfg: Config, pkg: String): CloneTarget {
        if (cfg.gameMode == "different") {
            cfg.perCloneTargets[pkg]?.let { t ->
                if (t.placeId.isNotBlank() || t.privateServerUrl.isNotBlank()) return t
            }
        }
        return CloneTarget(
            placeId = cfg.targetPlaceId,
            privateServerUrl = cfg.privateServerUrl,
            gameName = cfg.targetGameName
        )
    }

    fun launchFloating(ctx: Context, pkg: String, deepLink: String, retryExisting: Boolean = false): Boolean {
        if (deepLink.isNotBlank()) {
            if (RobloxInspector.isRootAvailable()) {
                val safeUri = deepLink.replace("'", "")
                // Target ActivityProtocolLaunch directly with NEW_TASK|CLEAR_TOP so Roblox joins the Place ID immediately.
                // If Android reports "brought to the front" / "not started" (existing Home task swallowed the VIEW URI),
                // force-stop ONLY this clone and send the deep link cleanly.
                val retry = if (retryExisting) {
                    "am force-stop '$pkg' >/dev/null 2>&1; sleep 0.6; " +
                        "am start -n '$pkg/com.roblox.client.ActivityProtocolLaunch' -a android.intent.action.VIEW -d '$safeUri' -f 0x10008000 >/dev/null 2>&1"
                } else ":"
                val cmd = "appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                    "out=\$(am start -n '$pkg/com.roblox.client.ActivityProtocolLaunch' -a android.intent.action.VIEW -d '$safeUri' -f 0x10008000 2>&1); " +
                    "case \"\$out\" in *not\\ started*|*brought\\ to\\ the\\ front*) " +
                    "$retry;; " +
                    "*Error*|*Exception*|*unable*|*does\\ not\\ exist*) " +
                    "am start -p '$pkg' -a android.intent.action.VIEW -d '$safeUri' -f 0x10008000 >/dev/null 2>&1;; esac"
                RobloxInspector.execRoot(cmd, timeoutSec = 15L)
                return true
            }
            val started = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                    setClassName(pkg, "com.roblox.client.ActivityProtocolLaunch")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
                true
            }.getOrElse {
                runCatching {
                    val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                        setPackage(pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(fallback)
                    true
                }.getOrDefault(false)
            }
            if (started) return true
        }
        return RobloxInspector.launchPackage(ctx, pkg, preferLive = false)
    }

    private fun resolveLaunchUri(
        target: CloneTarget,
        cfg: Config,
        slotIndex: Int,
        allowLowPop: Boolean = cfg.joinLowPopServers
    ): String {
        val rawLink = target.privateServerUrl.trim()
        if (rawLink.isNotBlank()) {
            if (rawLink.startsWith("roblox://", ignoreCase = true) || rawLink.startsWith("robloxmobile://", ignoreCase = true)) {
                val hasExplicitServer = Regex(
                    "[?&](?:privateServerLinkCode|linkCode|gameInstanceId|accessCode|shareCode)=|[?&]type=Server",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(rawLink)
                if (!hasExplicitServer && allowLowPop) {
                    val pid = Regex("[?&]placeId=(\\d+)", RegexOption.IGNORE_CASE).find(rawLink)?.groupValues?.get(1)
                    if (!pid.isNullOrEmpty()) {
                        val jobId = fetchLowPopServerJobId(pid, slotIndex)
                        if (!jobId.isNullOrBlank()) {
                            val sep = if (rawLink.contains("?")) "&" else "?"
                            return "$rawLink${sep}gameInstanceId=$jobId"
                        }
                    }
                }
                return rawLink
            }
            if (rawLink.startsWith("http://", ignoreCase = true) || rawLink.startsWith("https://", ignoreCase = true)) {
                val pidMatch = Regex("/games/(\\d+)", RegexOption.IGNORE_CASE).find(rawLink)?.groupValues?.get(1)
                    ?: Regex("[?&]placeId=(\\d+)", RegexOption.IGNORE_CASE).find(rawLink)?.groupValues?.get(1)
                val codeMatch = Regex("[?&](?:privateServerLinkCode|linkCode)=([^&]+)", RegexOption.IGNORE_CASE)
                    .find(rawLink)?.groupValues?.get(1)
                val instanceMatch = Regex("[?&]gameInstanceId=([^&]+)", RegexOption.IGNORE_CASE)
                    .find(rawLink)?.groupValues?.get(1)
                if (!pidMatch.isNullOrEmpty() && !codeMatch.isNullOrEmpty()) {
                    return "roblox://experiences/start?placeId=$pidMatch&linkCode=$codeMatch"
                }
                if (!pidMatch.isNullOrEmpty() && !instanceMatch.isNullOrEmpty()) {
                    return "roblox://experiences/start?placeId=$pidMatch&gameInstanceId=$instanceMatch"
                }
                if (rawLink.contains("/share", ignoreCase = true) || rawLink.contains("ro.blox.com", ignoreCase = true)) {
                    return rawLink
                }
                if (!pidMatch.isNullOrEmpty()) {
                    return buildPublicLaunchUri(pidMatch, allowLowPop, slotIndex)
                }
                return rawLink
            }
            if (rawLink.all { it.isDigit() }) {
                return buildPublicLaunchUri(rawLink, allowLowPop, slotIndex)
            }
            return rawLink
        }
        val placeId = target.placeId.replace(Regex("[^0-9]"), "")
        if (placeId.isNotBlank()) {
            return buildPublicLaunchUri(placeId, allowLowPop, slotIndex)
        }
        return ""
    }

    private fun buildPublicLaunchUri(placeId: String, allowLowPop: Boolean, slotIndex: Int): String {
        if (allowLowPop) {
            val jobId = fetchLowPopServerJobId(placeId, slotIndex)
            if (!jobId.isNullOrBlank()) {
                return "roblox://experiences/start?placeId=$placeId&gameInstanceId=$jobId"
            }
        }
        return "roblox://experiences/start?placeId=$placeId"
    }

    /**
     * Queries Roblox's public servers list sorted ascending by player count and caches results for 15s
     * so multiple clones avoid rate limits while picking ONLY stable low-population live servers
     * (2+ players and at least 2 open slots) — never dying 1-player servers that trigger
     * "This experience has ended". Always fails open (returns null -> normal Place ID join).
     */
    private fun fetchLowPopServerJobId(placeId: String, slotIndex: Int): String? {
        if (placeId.isBlank()) return null
        val now = System.currentTimeMillis()
        val cached = lowPopServerCache[placeId]
        if (cached != null && (now - cached.first) < LOW_POP_CACHE_TTL_MS && cached.second.isNotEmpty()) {
            val pool = cached.second
            return pool[slotIndex.coerceAtLeast(0) % minOf(5, pool.size)]
        }
        return runCatching {
            val url = URL("https://games.roblox.com/v1/games/$placeId/servers/Public?sortOrder=Asc&excludeFullGames=true&limit=25")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val code = conn.responseCode
            val ids = if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONObject(body).optJSONArray("data")
                val candidates = mutableListOf<Pair<Int, String>>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val id = item.optString("id", "").trim()
                        val playing = item.optInt("playing", 0)
                        val maxPlayers = item.optInt("maxPlayers", 0)
                        // Require >= 2 active players and >= 2 open slots so the server doesn't close mid-load
                        val hasHeadroom = maxPlayers <= 0 || playing <= (maxPlayers - 2).coerceAtLeast(2)
                        if (id.isNotBlank() && playing >= 2 && hasHeadroom) {
                            candidates.add(playing to id)
                        }
                    }
                }
                candidates.sortedBy { it.first }.map { it.second }.take(10)
            } else {
                emptyList()
            }
            conn.disconnect()
            if (ids.isNotEmpty()) {
                lowPopServerCache[placeId] = now to ids
                ids[slotIndex.coerceAtLeast(0) % minOf(5, ids.size)]
            } else {
                null
            }
        }.getOrNull()
    }

    private fun ensureAvatarFetchedAsync(userId: Long) {
        if (userId <= 0L) return
        if (avatarUrlCache.containsKey(userId)) return
        if (!avatarFetchInFlight.add(userId)) return
        Thread {
            try {
                val url = URL("https://thumbnails.roblox.com/v1/users/avatar-headshot?userIds=$userId&size=150x150&format=Png&isCircular=false")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val arr = JSONObject(body).optJSONArray("data")
                    val imgUrl = arr?.optJSONObject(0)?.optString("imageUrl", "").orEmpty()
                    if (imgUrl.startsWith("https://")) {
                        avatarUrlCache[userId] = imgUrl
                    }
                }
                conn.disconnect()
            } catch (_: Throwable) {
            } finally {
                avatarFetchInFlight.remove(userId)
            }
        }.start()
    }

    fun getStatus(ctx: Context): Map<String, Any?> {
        val cfg = loadConfig(ctx)
        // ZERO-LAG UI snapshot: uses cached clone metadata, cached memory, and cached account info (NO extra root/zip/cookie scans!)
        val allClones = RobloxInspector.listInstalledClonesWithLiveTelemetry(
            ctx,
            includeBounds = false,
            forceMemRefresh = false,
            forStatus = true
        )
        val clones = allClones
        val isPaused = running.get() && paused.get()
        val isPurging = purgingNow.get()
        val cloneItems = clones.map { c ->
            val pkg = c["pkg"].toString()
            val ramMb = (c["ramMb"] as? Number)?.toInt() ?: 0
            val live = LiveDashboard.hosting(pkg) || c["isRunning"] == true || ramMb > 0
            val st = slotStates[pkg]
            val acct = if (c["isDelta"] == true) RobloxAccountChecker.getCached(pkg) else null
            val loggedOut = acct?.state == RobloxAccountChecker.LoginState.LOGGED_OUT
            val username = acct?.username?.takeIf { it.isNotBlank() } ?: st?.username.orEmpty()
            val userId = acct?.userId?.takeIf { it > 0L } ?: st?.userId ?: 0L
            if (userId > 0L) ensureAvatarFetchedAsync(userId)
            val avatarUrl = if (userId > 0L) avatarUrlCache[userId].orEmpty() else ""

            val t = targetForClone(cfg, pkg)
            val targetLabel = when {
                t.gameName.isNotBlank() -> t.gameName
                t.placeId.isNotBlank() -> "Place ${t.placeId}"
                t.privateServerUrl.isNotBlank() -> {
                    if (t.privateServerUrl.contains("linkCode", ignoreCase = true) ||
                        t.privateServerUrl.contains("/share", ignoreCase = true)
                    ) "Private Server" else "Custom Link"
                }
                else -> "Auto"
            }

            val effectiveState = when {
                loggedOut -> "LOGGED OUT"
                isPaused -> "PAUSED"
                running.get() && st != null -> {
                    if (!live && st.state == "RUNNING") "STOPPED"
                    else if (live && st.state == "STOPPED") "RUNNING"
                    else st.state
                }
                live -> "RUNNING"
                else -> "STOPPED"
            }
            val effectiveDetail = when {
                isPurging -> "Closing instances for fresh start..."
                loggedOut -> acct?.reason?.ifBlank { "Signed out — please log in again" } ?: "Signed out — please log in again"
                isPaused -> if (ramMb > 0) "Paused • ${ramMb}MB" else "Paused"
                running.get() && st != null -> st.detail
                live -> {
                    if (ramMb > 0) "Active • ${ramMb}MB" else "Active"
                }
                else -> "Not running"
            }
            mapOf(
                "pkg" to pkg,
                "label" to (c["label"]?.toString() ?: pkg),
                "username" to username,
                "userId" to userId,
                "avatarUrl" to avatarUrl,
                "targetGame" to targetLabel,
                "slotNumber" to ((c["slotNumber"] as? Number)?.toInt() ?: 1),
                "versionName" to (c["versionName"]?.toString() ?: ""),
                "ramMb" to ramMb,
                "pingMs" to (st?.pingMs ?: 0),
                "isRunning" to (live && !loggedOut),
                "isLoggedOut" to loggedOut,
                "isNormalClone" to RobloxInspector.isNormalClone(pkg),
                "isHeadless" to (c["isHeadless"] == true || pkg.startsWith("com.roblox.live")),
                "state" to effectiveState,
                "detail" to effectiveDetail,
                "relaunchCount" to (st?.relaunchCount ?: 0),
                "lastLaunchAtMs" to (st?.lastLaunchMs ?: 0L),
                "iconB64" to c["iconB64"]
            )
        }
        return mapOf(
            "running" to running.get(),
            "paused" to isPaused,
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
