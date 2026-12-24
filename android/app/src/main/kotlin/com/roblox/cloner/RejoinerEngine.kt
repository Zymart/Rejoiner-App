package com.roblox.cloner

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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

    data class CloneScript(val scripts: Map<String, Boolean> = emptyMap()) {
        fun toJson(): JSONObject = JSONObject().put("scripts", JSONObject(scripts))
        fun toMap(): Map<String, Any?> = mapOf("scripts" to scripts)

        companion object {
            private val ids = listOf("nousigi", "buang", "bigfroot", "hinahub")

            private fun read(values: Map<*, *>?, oldId: Any?, oldSwitch: Any?): CloneScript {
                if (values != null) return CloneScript(ids.mapNotNull { id ->
                    (values[id] as? Boolean)?.let { id to it }
                }.toMap())
                val id = oldId?.toString()?.trim()?.lowercase()
                return if (id != null && id in ids) CloneScript(mapOf(id to (oldSwitch == true))) else CloneScript()
            }

            fun fromJson(obj: JSONObject, shared: Boolean = false): CloneScript = read(
                obj.optJSONObject("scripts")?.let { values -> ids.associateWith { values.opt(it) } },
                obj.opt(if (shared) "selectedScript" else "scriptId"),
                obj.opt(if (shared) "scriptAutoExecute" else "autoExecute")
            )

            fun fromMap(m: Map<*, *>, shared: Boolean = false): CloneScript = read(
                m["scripts"] as? Map<*, *>,
                m[if (shared) "selectedScript" else "scriptId"],
                m[if (shared) "scriptAutoExecute" else "autoExecute"]
            )
        }
    }

    data class ModeProfile(
        val gameMode: String = "same", // "same" | "different"
        val targetPlaceId: String = "",
        val targetGameName: String = "",
        val privateServerUrl: String = "",
        val perCloneTargets: Map<String, CloneTarget> = emptyMap(),
        val scriptMode: String = "same", // "same" | "different"
        val sharedScripts: CloneScript = CloneScript(),
        val perCloneScripts: Map<String, CloneScript> = emptyMap()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("gameMode", if (gameMode == "different") "different" else "same")
            put("targetPlaceId", targetPlaceId)
            put("targetGameName", targetGameName)
            put("privateServerUrl", privateServerUrl)
            val targetsObj = JSONObject()
            perCloneTargets.forEach { (k, v) -> targetsObj.put(k, v.toJson()) }
            put("perCloneTargets", targetsObj)
            put("scriptMode", if (scriptMode == "different") "different" else "same")
            put("scripts", JSONObject(sharedScripts.scripts))
            val scriptsObj = JSONObject()
            perCloneScripts.forEach { (k, v) -> scriptsObj.put(k, v.toJson()) }
            put("perCloneScripts", scriptsObj)
        }

        fun toMap(): Map<String, Any?> = mapOf(
            "gameMode" to (if (gameMode == "different") "different" else "same"),
            "targetPlaceId" to targetPlaceId,
            "targetGameName" to targetGameName,
            "privateServerUrl" to privateServerUrl,
            "perCloneTargets" to perCloneTargets.mapValues { it.value.toMap() },
            "scriptMode" to (if (scriptMode == "different") "different" else "same"),
            "scripts" to sharedScripts.scripts,
            "perCloneScripts" to perCloneScripts.mapValues { it.value.toMap() }
        )

        companion object {
            fun fromJson(obj: JSONObject): ModeProfile {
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
                return ModeProfile(
                    gameMode = if (obj.optString("gameMode", "same") == "different") "different" else "same",
                    targetPlaceId = obj.optString("targetPlaceId", "").trim(),
                    targetGameName = obj.optString("targetGameName", "").trim(),
                    privateServerUrl = obj.optString("privateServerUrl", "").trim(),
                    perCloneTargets = targetsMap,
                    scriptMode = if (obj.optString("scriptMode", "same") == "different") "different" else "same",
                    sharedScripts = CloneScript.fromJson(obj, shared = true),
                    perCloneScripts = scriptsMap
                )
            }

            fun fromMap(map: Map<*, *>, fallback: ModeProfile = ModeProfile()): ModeProfile {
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
                } else fallback.perCloneTargets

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
                } else fallback.perCloneScripts

                val rawMode = map["gameMode"]?.toString()?.trim()
                val rawScriptMode = map["scriptMode"]?.toString()?.trim()
                return ModeProfile(
                    gameMode = if (rawMode == "different") "different" else if (rawMode == "same") "same" else fallback.gameMode,
                    targetPlaceId = map["targetPlaceId"]?.toString()?.trim() ?: fallback.targetPlaceId,
                    targetGameName = map["targetGameName"]?.toString()?.trim() ?: fallback.targetGameName,
                    privateServerUrl = map["privateServerUrl"]?.toString()?.trim() ?: fallback.privateServerUrl,
                    perCloneTargets = nextTargets,
                    scriptMode = if (rawScriptMode == "different") "different" else if (rawScriptMode == "same") "same" else fallback.scriptMode,
                    sharedScripts = if (map["scripts"] is Map<*, *> || map.containsKey("selectedScript"))
                        CloneScript.fromMap(map, shared = true) else fallback.sharedScripts,
                    perCloneScripts = nextScripts
                )
            }
        }
    }

    data class Config(
        val gameMode: String = "same", // "same" | "different"
        val targetPlaceId: String = "",
        val targetGameName: String = "",
        val privateServerUrl: String = "",
        val perCloneTargets: Map<String, CloneTarget> = emptyMap(),
        val scriptMode: String = "same", // "same" | "different"
        val sharedScripts: CloneScript = CloneScript(),
        val perCloneScripts: Map<String, CloneScript> = emptyMap(),
        val liveProfile: ModeProfile? = null,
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
        fun normalProfile(): ModeProfile = ModeProfile(
            gameMode = gameMode,
            targetPlaceId = targetPlaceId,
            targetGameName = targetGameName,
            privateServerUrl = privateServerUrl,
            perCloneTargets = perCloneTargets,
            scriptMode = scriptMode,
            sharedScripts = sharedScripts,
            perCloneScripts = perCloneScripts
        )

        fun activeProfile(liveMode: Boolean): ModeProfile =
            if (liveMode) (liveProfile ?: normalProfile()) else normalProfile()

        fun toJson(): JSONObject = JSONObject().apply {
            put("gameMode", if (gameMode == "different") "different" else "same")
            put("targetPlaceId", targetPlaceId)
            put("targetGameName", targetGameName)
            put("privateServerUrl", privateServerUrl)
            val targetsObj = JSONObject()
            perCloneTargets.forEach { (k, v) -> targetsObj.put(k, v.toJson()) }
            put("perCloneTargets", targetsObj)
            put("scriptMode", if (scriptMode == "different") "different" else "same")
            put("scripts", JSONObject(sharedScripts.scripts))
            val scriptsObj = JSONObject()
            perCloneScripts.forEach { (k, v) -> scriptsObj.put(k, v.toJson()) }
            put("perCloneScripts", scriptsObj)
            if (liveProfile != null) put("liveProfile", liveProfile.toJson())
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

        fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
            put("gameMode", if (gameMode == "different") "different" else "same")
            put("targetPlaceId", targetPlaceId)
            put("targetGameName", targetGameName)
            put("privateServerUrl", privateServerUrl)
            put("perCloneTargets", perCloneTargets.mapValues { it.value.toMap() })
            put("scriptMode", if (scriptMode == "different") "different" else "same")
            put("scripts", sharedScripts.scripts)
            put("perCloneScripts", perCloneScripts.mapValues { it.value.toMap() })
            if (liveProfile != null) put("liveProfile", liveProfile.toMap())
            put("autoStartOnBoot", autoStartOnBoot)
            put("autoTileOnLaunch", autoTileOnLaunch)
            put("antiFreezeEnabled", antiFreezeEnabled)
            put("autoRelaunchCrashed", autoRelaunchCrashed)
            put("autoUpdateClones", autoUpdateClones)
            put("keepAwake", keepAwake)
            put("fpsOptimization", fpsOptimization)
            put("webhookEnabled", webhookEnabled)
            put("webhookUrl", webhookUrl)
            put("staggerDelaySec", staggerDelaySec)
            put("startupGraceSec", startupGraceSec)
            put("checkIntervalSec", checkIntervalSec)
        }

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
                val liveObj = obj.optJSONObject("liveProfile")
                return Config(
                    gameMode = if (obj.optString("gameMode", "same") == "different") "different" else "same",
                    targetPlaceId = obj.optString("targetPlaceId", "").trim(),
                    targetGameName = obj.optString("targetGameName", "").trim(),
                    privateServerUrl = obj.optString("privateServerUrl", "").trim(),
                    perCloneTargets = targetsMap,
                    scriptMode = if (obj.optString("scriptMode", "same") == "different") "different" else "same",
                    sharedScripts = CloneScript.fromJson(obj, shared = true),
                    perCloneScripts = scriptsMap,
                    liveProfile = liveObj?.let { ModeProfile.fromJson(it) },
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
    }

    private data class SlotRuntime(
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
        @Volatile var logoutAlertSent: Boolean = false,
        @Volatile var pendingCrashSummary: String = "",
        @Volatile var pingMs: Int = 0,
        @Volatile var sawHeartbeatForLaunch: Boolean = false,
        @Volatile var noGameStrikes: Int = 0,
        @Volatile var noGameForceStopNext: Boolean = false,
        @Volatile var disconnectStrikes: Int = 0,
        @Volatile var lastRelaunchAtMs: Long = 0L
    )

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val pendingInitialPurge = AtomicBoolean(false)
    private val pendingHeartbeatSetup = AtomicBoolean(false)
    private val pendingDisplaySetup = AtomicBoolean(false)
    private val purgingNow = AtomicBoolean(false)
    private val displayGeneration = AtomicLong()
    private val slotStates = ConcurrentHashMap<String, SlotRuntime>()
    private val avatarUrlCache = ConcurrentHashMap<Long, String>()
    private val avatarFetchInFlight = ConcurrentHashMap.newKeySet<Long>()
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

    fun isPaused(): Boolean = paused.get()

    /** Change how future launches are routed without stopping any game or restarting the monitor. */
    fun liveModeChanged(ctx: Context, enabled: Boolean) {
        displayGeneration.incrementAndGet()
        pendingInitialPurge.set(false)
        pendingDisplaySetup.set(!enabled && running.get())
        slotStates.values.forEach {
            it.hiddenWindowStrikes = 0
            it.noGameStrikes = 0
            it.freezeStrikes = 0
            it.lastCpuTicks = -1L
        }
        if (enabled) {
            RejoinerOverlayController.hide()
        } else if (running.get()) {
            RejoinerOverlayController.showOrUpdate(ctx.applicationContext, paused.get())
        }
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
        val rawLiveProfile = map["liveProfile"] as? Map<*, *>
        val nextLiveProfile = if (rawLiveProfile != null) {
            ModeProfile.fromMap(rawLiveProfile, cur.liveProfile ?: cur.normalProfile())
        } else {
            cur.liveProfile
        }
        val cfg = Config(
            gameMode = if (rawMode == "different") "different" else if (rawMode == "same") "same" else cur.gameMode,
            targetPlaceId = map["targetPlaceId"]?.toString()?.trim() ?: cur.targetPlaceId,
            targetGameName = map["targetGameName"]?.toString()?.trim() ?: cur.targetGameName,
            privateServerUrl = map["privateServerUrl"]?.toString()?.trim() ?: cur.privateServerUrl,
            perCloneTargets = nextTargets,
            scriptMode = if (rawScriptMode == "different") "different" else if (rawScriptMode == "same") "same" else cur.scriptMode,
            sharedScripts = if (map["scripts"] is Map<*, *> || map.containsKey("selectedScript"))
                CloneScript.fromMap(map, shared = true) else cur.sharedScripts,
            perCloneScripts = nextScripts,
            liveProfile = nextLiveProfile,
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
        val warning = runCatching {
            DeltaCloneStorage.sync(ctx.applicationContext, scanLegacy = true).warning
        }.getOrDefault("AutoExecute sync failed.")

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
     * force-stops all background user apps & Roblox clones (except ReLife + system/essential apps),
     * resets runtime timers, and restarts the staggered rejoin loop cleanly from scratch.
     */
    @Synchronized
    fun restartFreshAfterKeyUpdate(ctx: Context) {
        val appCtx = ctx.applicationContext
        val cfg = loadConfig(appCtx)
        paused.set(false)
        val live = LiveDashboard.enabled()
        pendingInitialPurge.set(!live)
        pendingDisplaySetup.set(!live)
        lastGlobalLaunchMs = 0L
        DeltaCrashWatcher.markBaseline()
        slotStates.values.forEach {
            it.lastLaunchMs = 0L
            it.lastPid = 0
            it.lastCpuTicks = -1L
            it.freezeStrikes = 0
            it.hiddenWindowStrikes = 0
            it.noGameStrikes = 0
            it.noGameForceStopNext = false
            it.pendingCrashSummary = ""
            it.pingMs = 0
            it.sawHeartbeatForLaunch = false
            it.state = "STOPPED"
            it.detail = if (live) "Delta key updated" else "Delta key updated — restarting..."
        }
        sendWebhookAsync(cfg, if (live) "🔑 **Delta Key Applied** — Live sessions kept open."
            else "🔑 **Delta Key Applied** — Killing old clones/background apps and restarting fresh with the new key!")
        if (!running.getAndSet(true)) {
            startedAtMs = System.currentTimeMillis()
            totalRelaunches = 0
            persistRuntimeState(appCtx)
            runCatching { RejoinerService.restoreService(appCtx) }
        } else {
            persistRuntimeState(appCtx)
            if (!live) RejoinerOverlayController.showOrUpdate(appCtx, isPaused = false)
            restartSchedulerLoop(appCtx, cfg)
        }
    }

    @Synchronized
    fun start(ctx: Context, skipPurge: Boolean = false, restoreFromSaved: Boolean = false): Boolean {
        val appCtx = ctx.applicationContext
        LiveDashboard.ensureInitializedForService(appCtx)
        val liveMode = LiveDashboard.enabled() || LiveDashboard.isPersistedEnabled(appCtx)
        val cfg = loadConfig(appCtx)
        val saved = if (restoreFromSaved) readPersistedRuntimeState(appCtx) else null
        val restoredPaused = saved?.optBoolean("paused", false) ?: false

        paused.set(restoredPaused)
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
            if (!skipPurge && !restoreFromSaved && !liveMode) {
                DeltaCrashWatcher.markBaseline()
                pendingInitialPurge.set(true)
                slotStates.values.forEach {
                    it.lastLaunchMs = 0L
                    it.lastPid = 0
                    it.lastCpuTicks = -1L
                    it.freezeStrikes = 0
                    it.pendingCrashSummary = ""
                    it.state = "STOPPED"
                    it.detail = "Clearing background apps..."
                }
            } else {
                DeltaCrashWatcher.markBaseline()
                pendingInitialPurge.set(false)
            }
        }
        persistRuntimeState(appCtx)
        pendingHeartbeatSetup.set(true)
        if (liveMode) {
            RejoinerOverlayController.hide()
        } else {
            RejoinerOverlayController.showOrUpdate(appCtx, paused.get())
        }
        // Keep display changes off the service main thread.
        pendingDisplaySetup.set(!liveMode)
        restartSchedulerLoop(appCtx, cfg)
        if (!restoreFromSaved) {
            sendWebhookAsync(cfg, "🟢 **ReLife Auto-Rejoiner Started** — Monitoring clones every ${cfg.checkIntervalSec}s (stagger ${cfg.staggerDelaySec}s).")
        }
        return true
    }

    private fun rotationScript(ctx: Context): String =
        ctx.assets.open("rejoiner_rotation.sh").bufferedReader().use { it.readText() }
            .replace("\r\n", "\n") + "\n"

    private fun prepareDisplay(ctx: Context, applyAnimZero: Boolean, generation: Long) {
        if (!running.get() || LiveDashboard.enabled()) return
        val pathPrefix = "export PATH=/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin:\$PATH; "
        val out = RobloxInspector.execRoot(
            pathPrefix +
                "wm size 2>/dev/null; echo '---'; wm density 2>/dev/null",
            timeoutSec = 15L
        )
        val parts = out.split("---")
        val sizeText = parts.getOrNull(0).orEmpty()
        val densityText = parts.getOrNull(1).orEmpty()
        // Prefer Override size/density if present, else Physical, else Android DisplayMetrics fallback
        val sizeMatch = Regex("""Override size:\s*(\d+)x(\d+)""").find(sizeText)
            ?: Regex("""Physical size:\s*(\d+)x(\d+)""").find(sizeText)
        val dpiMatch = Regex("""Override density:\s*(\d+)""").find(densityText)
            ?: Regex("""Physical density:\s*(\d+)""").find(densityText)

        val dm = ctx.resources.displayMetrics
        val wmFallback = ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
        val realPt = android.graphics.Point()
        if (wmFallback != null) {
            @Suppress("DEPRECATION")
            runCatching { wmFallback.defaultDisplay.getRealSize(realPt) }
        }

        val w = sizeMatch?.groupValues?.get(1)?.toIntOrNull()
            ?: (if (realPt.x > 0) realPt.x else dm.widthPixels)
        val h = sizeMatch?.groupValues?.get(2)?.toIntOrNull()
            ?: (if (realPt.y > 0) realPt.y else dm.heightPixels)
        val currentDpi = dpiMatch?.groupValues?.get(1)?.toIntOrNull()
            ?: dm.densityDpi

        val cmds = mutableListOf<String>()
        // Keep Developer Options "Smallest width" = 720dp (e.g. 720x1280 -> 160dpi, 1080x1920 -> 240dpi)
        if (w > 0 && h > 0 && currentDpi > 0) {
            val shortSide = minOf(w, h)
            val currentSw = (shortSide * 160f) / currentDpi
            val targetDpi = Math.round((shortSide * 160f) / 720f).coerceIn(120, 640)
            if (kotlin.math.abs(currentSw - 720f) > 4f && targetDpi != currentDpi) {
                cmds.add("wm density $targetDpi >/dev/null 2>&1 || true")
                cmds.add("cmd window density $targetDpi >/dev/null 2>&1 || true")
                cmds.add("settings put secure display_density_forced $targetDpi >/dev/null 2>&1 || true")
                cmds.add("settings put global display_density_forced $targetDpi >/dev/null 2>&1 || true")
            }
        }

        if (applyAnimZero) {
            cmds.add("settings put global window_animation_scale 0 >/dev/null 2>&1 || true")
            cmds.add("settings put global transition_animation_scale 0 >/dev/null 2>&1 || true")
            cmds.add("settings put global animator_duration_scale 0 >/dev/null 2>&1 || true")
        }

        if (running.get() && generation == displayGeneration.get() && !LiveDashboard.enabled() && cmds.isNotEmpty()) {
            RobloxInspector.execRoot(pathPrefix + cmds.joinToString("; "), timeoutSec = 15L)
        }
    }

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
        if (LiveDashboard.enabled()) {
            RejoinerOverlayController.hide()
        } else {
            RejoinerOverlayController.showOrUpdate(ctx.applicationContext, isPaused = true)
        }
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
        if (LiveDashboard.enabled()) {
            RejoinerOverlayController.hide()
        } else {
            RejoinerOverlayController.showOrUpdate(ctx.applicationContext, isPaused = false)
        }
        sendWebhookAsync(loadConfig(ctx.applicationContext), "▶️ **ReLife Auto-Rejoiner Resumed**")
    }

    @Synchronized
    fun stop(ctx: Context, clearSavedState: Boolean = true) {
        running.set(false)
        paused.set(false)
        pendingInitialPurge.set(false)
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
        if (root && pendingDisplaySetup.getAndSet(false) && !LiveDashboard.enabled()) {
            runCatching { restoreLegacyRotation(ctx) }
            runCatching { prepareDisplay(ctx, cfg.fpsOptimization, generation) }
            if (!running.get()) return
            RejoinerOverlayController.refreshGeometry(ctx)
        }
        if (pendingHeartbeatSetup.getAndSet(false)) {
            runCatching {
                val installedPkgs = RobloxInspector.listInstalledClones(ctx).mapNotNull { it["pkg"] as? String }
                DeltaHeartbeatManager.ensureScriptInstalled(ctx, installedPkgs)
            }
        }

        if (pendingInitialPurge.getAndSet(false) && root && !LiveDashboard.enabled()) {
            purgingNow.set(true)
            try {
                purgeBackgroundAppsExceptSelf(ctx, generation)
                Thread.sleep(900L)
            } finally {
                purgingNow.set(false)
            }
            if (!running.get() || paused.get()) return
        }

        // Lightweight background check for non-forced ReLife updates (shows side pill even when UI is closed)
        runCatching { UpdateOverlayController.checkInBackgroundIfDue(ctx) }

        // Detect newly written Delta crash logs (`/storage/emulated/0/Delta/Crashes/Crash-*.txt`)
        val newCrashes = runCatching { DeltaCrashWatcher.pollNewCrashes() }.getOrDefault(emptyList())
        for (crash in newCrashes) {
            val st = slotStates.getOrPut(crash.pkg) { SlotRuntime() }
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

        val allClones = RobloxInspector.listInstalledClonesWithLiveTelemetry(ctx, includeBounds = false, forceMemRefresh = false)
        LiveDashboard.ensureInitializedForService(ctx)
        val liveMode = LiveDashboard.enabled() || LiveDashboard.isPersistedEnabled(ctx)
        val standardClones = allClones.filterNot { c ->
            c["isHeadless"] == true || c["pkg"].toString().startsWith("com.roblox.live")
        }
        // Use standard com.roblox.clien* clones for BOTH Floating & Live Dashboard modes (1 set of clones!),
        // falling back to com.roblox.live* only if no standard clones are installed.
        val clones = if (liveMode) standardClones.ifEmpty { allClones } else standardClones
        // Sync Delta key across ALL clones (Floating + Live share the same device/IP/HWID key),
        // while keeping each mode's scripts independent per its own profile!
        val storage = if (root) DeltaCloneStorage.sync(ctx, installed = allClones) else DeltaCloneStorage.Result()
        val missingKeys = storage.missingKeys
        val pkgList = clones.map { it["pkg"].toString() }
        // Single lightweight batched root call reads PID + VmRSS + CPU ticks for ALL clones at once!
        val procStats = if (root && pkgList.isNotEmpty()) {
            RobloxInspector.readBatchProcessStats(pkgList)
        } else {
            emptyMap()
        }
        // The primary display's window list cannot determine whether a hosted game is visible.
        val floatingPkgs = pkgList.filterNot { LiveDashboard.hosting(it) }
        val visiblePkgs = if (root && floatingPkgs.isNotEmpty()) {
            RobloxInspector.readVisibleClonePackages(floatingPkgs)
        } else null
        val now = System.currentTimeMillis()
        lastTickAtMs = now

        val total = clones.size.coerceAtLeast(1)
        val activePkgs = pkgList.toSet()
        slotStates.keys.retainAll(activePkgs)

        var launchedThisTick = false

        clones.forEachIndexed { idx, clone ->
            if (!running.get() || generation != displayGeneration.get()) return
            val pkg = clone["pkg"].toString()
            val label = clone["label"]?.toString() ?: pkg
            val pStat = procStats[pkg]
            val pid = pStat?.first ?: 0
            val ramMb = pStat?.second ?: ((clone["ramMb"] as? Number)?.toInt() ?: 0)
            val cpuTicks = pStat?.third ?: -1L
            // A live binding covers non-root/startup cases, but on rooted devices `/proc` is authoritative:
            // if a hosted Live clone crashes silently (pid == 0 && ramMb == 0), let Rejoiner detect and relaunch it!
            val hosted = LiveDashboard.hosting(pkg)
            val isRunning = if (hosted && root) {
                pid > 0 || ramMb > 0
            } else {
                hosted || pid > 0 || ramMb > 0
            }
            val st = slotStates.getOrPut(pkg) { SlotRuntime() }
            if (LiveDashboard.waiting(pkg)) {
                st.state = "WAITING"
                st.detail = "Live setup"
                st.hiddenWindowStrikes = 0
                st.freezeStrikes = 0
                st.lastLaunchMs = 0L
                return@forEachIndexed
            }
            val elapsedSinceLaunchSec = if (st.lastLaunchMs > 0L) (now - st.lastLaunchMs) / 1000L else Long.MAX_VALUE
            val inGrace = elapsedSinceLaunchSec < cfg.startupGraceSec

            // Check actual Roblox session cookie (cached 5 min) so signed-out clones NEVER show RUNNING
            val acct = if (root) RobloxAccountChecker.checkClone(pkg) else null
            if (acct != null && acct.username.isNotBlank()) st.username = acct.username
            if (acct != null && acct.userId > 0L) {
                st.userId = acct.userId
                ensureAvatarFetchedAsync(acct.userId)
            }
            if (acct != null && acct.state == RobloxAccountChecker.LoginState.LOGGED_OUT) {
                st.state = "LOGGED OUT"
                st.detail = acct.reason.ifBlank { "Signed out — please log in again" }
                st.freezeStrikes = 0
                st.disconnectStrikes = 0
                st.lastCpuTicks = -1L
                if (!st.logoutAlertSent) {
                    st.logoutAlertSent = true
                    sendWebhookAsync(cfg, "🚪 **$label** (`$pkg`) is **LOGGED OUT** — skipping auto-rejoin until signed in.")
                }
                return@forEachIndexed
            } else if (acct?.state == RobloxAccountChecker.LoginState.LOGGED_IN) {
                st.logoutAlertSent = false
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
                if (cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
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
                    st.detail = "$crashNote (queued)"
                }
                return@forEachIndexed
            }

            if (isRunning) {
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
                } else if (cfg.antiFreezeEnabled && !inGrace) {
                    st.freezeStrikes++
                }

                // 2) Detect clones whose process is still alive in Recents / background but window is closed/hidden
                val windowIsVisible = hosted || visiblePkgs == null || pkg in visiblePkgs
                if (!windowIsVisible && !inGrace) {
                    st.hiddenWindowStrikes++
                    st.state = "BACKGROUND"
                    st.detail = "Window closed / in tab (${st.hiddenWindowStrikes}/3)"
                    if (st.hiddenWindowStrikes >= 3 && cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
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

                // 3) Delta Executor key prompt helper (catches BOTH missing license files AND expired keys!)
                // Works in BOTH Floating Mode (screen capture + input swipe) and Live Mode (VirtualDisplay snapshot + touch).
                // Respects full startupGraceSec (!inGrace); pixel-vision + 5m cooldown prevents blind taps.
                val shouldProbeKey = (pkg in missingKeys) || (hosted && !st.sawHeartbeatForLaunch)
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

                // 4) Non-aggressive in-game heartbeat check (NEVER kills a healthy lagging clone!)
                val nowSec = now / 1000L
                val launchSec = if (st.lastLaunchMs > 0L) st.lastLaunchMs / 1000L else 0L
                val hb = if (st.userId > 0L) DeltaHeartbeatManager.readHeartbeat(st.userId, pkg) else null
                // Accept recent heartbeats written even before a service restart (3 min tolerance when launchSec == 0)
                val hbIsRelevant = hb != null && hb.placeId > 0L && (
                    if (launchSec > 0L) hb.tsSec >= launchSec - 15L
                    else (nowSec - hb.tsSec) <= 300L
                )

                var hbStatusTag = ""
                if (hbIsRelevant && hb != null) {
                    st.sawHeartbeatForLaunch = true
                    st.noGameStrikes = 0
                    st.noGameForceStopNext = false
                    st.pingMs = hb.pingMs
                    val ageSec = (nowSec - hb.tsSec).coerceAtLeast(0L)

                    // Explicit disconnect / error dialog: require 2 consecutive strikes so brief match teleports never false-trigger!
                    if ((hb.disconnected || hb.errorCode > 0) && !inGrace) {
                        st.disconnectStrikes++
                        val errLabel = if (hb.errorCode > 0) "Error ${hb.errorCode}" else "Disconnected"
                        st.state = "DISCONNECTED"
                        st.detail = "$errLabel (${st.disconnectStrikes}/2)"
                        if (st.disconnectStrikes >= 2 && cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
                            st.disconnectStrikes = 0
                            st.sawHeartbeatForLaunch = false
                            st.pingMs = 0
                            st.freezeStrikes = 0
                            st.lastCpuTicks = -1L
                            DeltaHeartbeatManager.clearHeartbeat(st.userId, pkg)
                            if (root) RobloxInspector.stopPackage(pkg)
                            Thread.sleep(600L)
                            relaunchClone(ctx, pkg, label, idx, total, cfg, st, "In-game $errLabel")
                            launchedThisTick = true
                        }
                        return@forEachIndexed
                    } else {
                        st.disconnectStrikes = 0
                    }

                    // CRITICAL FIX: A stale heartbeat while CPU is STILL ALIVE just means Roblox is lagging / loading a wave!
                    // NEVER force-stop a lagging clone! Only relaunch if BOTH heartbeat is stale >= 180s AND CPU truly froze!
                    if (ageSec >= 180L && !cpuAlive && st.freezeStrikes >= 3 && cfg.antiFreezeEnabled && !inGrace) {
                        st.state = "FROZEN"
                        st.detail = "Frozen (HB ${ageSec}s + CPU dead)"
                        if (!launchedThisTick && canLaunchNow(now, cfg)) {
                            st.sawHeartbeatForLaunch = false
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
                    // Live Dashboard visual fallback: catches Roblox "Disconnected (Error 278/277/267)"
                    // even when Delta wasn't injected or heartbeat hadn't loaded yet!
                    val visualDisc = hosted && root && !inGrace &&
                        DeltaHeartbeatManager.detectDisconnectDialogOnLiveDisplay(ctx, pkg)
                    if (visualDisc) {
                        st.disconnectStrikes++
                        st.state = "DISCONNECTED"
                        st.detail = "Disconnected (${st.disconnectStrikes}/2)"
                        if (st.disconnectStrikes >= 2 && cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
                            st.disconnectStrikes = 0
                            st.sawHeartbeatForLaunch = false
                            st.pingMs = 0
                            st.freezeStrikes = 0
                            st.lastCpuTicks = -1L
                            DeltaHeartbeatManager.clearHeartbeat(st.userId, pkg)
                            RobloxInspector.stopPackage(pkg)
                            Thread.sleep(600L)
                            relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Disconnected dialog detected")
                            launchedThisTick = true
                        }
                        return@forEachIndexed
                    } else {
                        st.disconnectStrikes = 0
                    }
                    // Only detect Home/Lobby if WE actually launched this clone in this session (`st.lastLaunchMs > 0L`),
                    // it is well past grace (+60s buffer), AND heartbeat stayed completely missing for 4 consecutive checks.
                    val cloneTarget = targetForClone(cfg, pkg)
                    val hasConfiguredTarget = cloneTarget.placeId.isNotBlank() || cloneTarget.privateServerUrl.isNotBlank()
                    val wellPastGrace = st.lastLaunchMs > 0L && elapsedSinceLaunchSec >= (cfg.startupGraceSec + 60L)
                    val canCheckLobby = wellPastGrace &&
                        st.userId > 0L &&
                        hasConfiguredTarget &&
                        cpuAlive &&
                        DeltaHeartbeatManager.isScriptInstalled() &&
                        pkg !in missingKeys && pkg !in storage.keyConflicts
                    if (canCheckLobby && !st.sawHeartbeatForLaunch) {
                        st.noGameStrikes++
                        st.state = "LOBBY"
                        st.detail = "No game heartbeat (${st.noGameStrikes}/4)"
                        if (st.noGameStrikes >= 4 && cfg.autoRelaunchCrashed && !launchedThisTick && canLaunchNow(now, cfg)) {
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

                // 5) Pure CPU-dead freeze fallback (ONLY when CPU ticks literally stay 0-changed for 4 consecutive polls = ~80s!)
                if (cfg.antiFreezeEnabled && root && pid > 0 && !inGrace && !cpuAlive && st.freezeStrikes >= 4) {
                    st.state = "FROZEN"
                    st.detail = "CPU completely frozen (${st.freezeStrikes}/4)"
                    if (!launchedThisTick && canLaunchNow(now, cfg)) {
                        st.freezeStrikes = 0
                        st.lastCpuTicks = -1L
                        RobloxInspector.stopPackage(pkg)
                        Thread.sleep(800L)
                        relaunchClone(ctx, pkg, label, idx, total, cfg, st, "Frozen CPU detected")
                        launchedThisTick = true
                    }
                    return@forEachIndexed
                }

                st.state = if (inGrace) "STARTING" else "RUNNING"
                st.detail = if (pkg in storage.keyConflicts) {
                    "Different Delta keys • use Put Delta Key"
                } else if (pkg in storage.keyErrors) {
                    "Delta license write failed • retrying"
                } else if (pkg in storage.scriptErrors) {
                    "AutoExecute write failed • retrying"
                } else if (pkg in missingKeys) {
                    "Delta key needed • use Put Delta Key"
                } else if (inGrace) {
                    "Loading (${cfg.startupGraceSec - elapsedSinceLaunchSec}s grace)"
                } else {
                    val pingPart = if (st.pingMs > 0) "${st.pingMs}ms • " else hbStatusTag
                    if (ramMb > 0) "${pingPart}${ramMb}MB RAM" else "${pingPart}Active"
                }
            } else {
                st.lastPid = 0
                st.lastCpuTicks = -1L
                st.freezeStrikes = 0
                st.disconnectStrikes = 0
                st.hiddenWindowStrikes = 0
                st.noGameStrikes = 0
                st.noGameForceStopNext = false
                st.pingMs = 0
                st.sawHeartbeatForLaunch = false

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

    private fun purgeBackgroundAppsExceptSelf(ctx: Context, generation: Long) {
        fun cancelled() = !running.get() || LiveDashboard.enabled() || generation != displayGeneration.get()
        if (cancelled() || !RobloxInspector.isRootAvailable()) return
        val keepPkgs = mutableSetOf(ctx.packageName)

        // Preserve default launcher so the desktop never flickers/crashes
        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = ctx.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName?.takeIf { it.isNotBlank() }?.let { keepPkgs.add(it) }
        }
        // Preserve active keyboard/IME
        runCatching {
            val ime = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ime?.substringBefore('/')?.takeIf { it.isNotBlank() }?.let { keepPkgs.add(it) }
        }

        val protectedKeywords = listOf(
            "magisk",
            "kernelsu",
            "apatch",
            "kpatch",
            "supersu",
            "kinguser",
            "kingroot",
            "shizuku",
            "ugphone",
            "redfinger",
            "vsphone",
            "seaphone",
            "ldcloud",
            "vmos",
            "cloudphone",
            "cloudmoon",
            "cloudgame",
            "geelark",
            "geecloud",
            "duoplus",
            "morelogin",
            "oslink",
            "starcloud",
            "xcloud",
            "vphonegaga",
            "f1vm",
            "x8sandbox",
            "floatmenu",
            "controlcenter",
            "vending",
            "android.gms",
            "android.gsf",
            "topjohnwu",
            "me.weishu.kernelsu",
            "me.bmax.apatch",
            "io.github.vvb2060",
            "moe.shizuku",
            "tailscale",
            "wireguard",
            "openvpn",
            "surfshark",
            "protonvpn",
            "nordvpn",
            "windscribe",
            "expressvpn",
            "mullvad",
            "cloudflare"
        )

        val toKill = mutableListOf<String>()
        runCatching {
            val installed = ctx.packageManager.getInstalledApplications(0)
            for (ai in installed) {
                val pkg = ai.packageName ?: continue
                if (pkg in keepPkgs) continue
                val isSystem = (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                if (isSystem) continue
                val lo = pkg.lowercase()
                if (protectedKeywords.any { lo.contains(it) }) continue
                toKill.add(pkg)
            }
        }

        if (toKill.isNotEmpty()) {
            // Force-stop in clean chunks so shell command length stays short and fast
            for (chunk in toKill.chunked(25)) {
                if (cancelled()) return
                val cmd = chunk.joinToString("; ") { p ->
                    val safe = p.replace("'", "")
                    "am force-stop '$safe' >/dev/null 2>&1"
                }
                RobloxInspector.execRoot(cmd, timeoutSec = 25L)
            }
        }
        // Release remaining cached background processes for maximum free RAM
        if (cancelled()) return
        RobloxInspector.execRoot("am kill-all >/dev/null 2>&1", timeoutSec = 15L)
        slotStates.values.forEach {
            it.lastLaunchMs = 0L
            it.lastPid = 0
            it.lastCpuTicks = -1L
            it.freezeStrikes = 0
        }
        lastGlobalLaunchMs = 0L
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
        val deepLink = resolveLaunchUri(targetForClone(cfg, pkg))
        // Only null delegates to floating mode. If Live Mode is persisted, NEVER fall back to floating windows!
        val ok = LiveDashboard.launch(ctx, pkg, deepLink) ?: run {
            if (LiveDashboard.isPersistedEnabled(ctx) || pkg.startsWith("com.roblox.live")) {
                false
            } else {
                if (cfg.autoTileOnLaunch && RobloxInspector.isRootAvailable()) {
                    val m = RobloxInspector.getRealScreenMetrics(ctx)
                    val rect = RobloxInspector.computeSlotBounds(m, idx, total)
                    RobloxInspector.writeCloneFloatingBounds(pkg, rect, m.width, m.height, idx, total)
                }
                launchFloating(ctx, pkg, deepLink, retryExisting = !LiveDashboard.enabled())
            }
        }
        st.lastLaunchMs = now
        lastGlobalLaunchMs = now
        if (ok) {
            DeltaCloneStorage.checkAfterLaunch(ctx)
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

    private fun targetForClone(cfg: Config, pkg: String): CloneTarget {
        val isLive = LiveDashboard.enabled() || pkg.startsWith("com.roblox.live")
        val prof = cfg.activeProfile(isLive)
        if (prof.gameMode == "different") {
            prof.perCloneTargets[pkg]?.let { t ->
                if (t.placeId.isNotBlank() || t.privateServerUrl.isNotBlank()) return t
            }
        }
        return CloneTarget(
            placeId = prof.targetPlaceId,
            privateServerUrl = prof.privateServerUrl,
            gameName = prof.targetGameName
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

    private fun resolveLaunchUri(target: CloneTarget): String {
        val vip = target.privateServerUrl.trim()
        if (vip.isNotBlank()) {
            if (vip.startsWith("roblox://", ignoreCase = true) || vip.startsWith("robloxmobile://", ignoreCase = true)) {
                return vip
            }
            if (vip.startsWith("http://", ignoreCase = true) || vip.startsWith("https://", ignoreCase = true)) {
                val pidMatch = Regex("/games/(\\d+)").find(vip)?.groupValues?.get(1)
                val codeMatch = Regex("[?&](?:privateServerLinkCode|linkCode)=([^&]+)").find(vip)?.groupValues?.get(1)
                if (!pidMatch.isNullOrEmpty() && !codeMatch.isNullOrEmpty()) {
                    return "roblox://experiences/start?placeId=$pidMatch&linkCode=$codeMatch"
                }
                if (!pidMatch.isNullOrEmpty() && !vip.contains("/share", ignoreCase = true)) {
                    return "roblox://experiences/start?placeId=$pidMatch"
                }
                return vip
            }
        }
        val placeId = target.placeId.replace(Regex("[^0-9]"), "")
        if (placeId.isNotBlank()) {
            return "roblox://experiences/start?placeId=$placeId"
        }
        return ""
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
            forceMemRefresh = false
        )
        val liveMode = LiveDashboard.enabled() || LiveDashboard.isPersistedEnabled(ctx)
        val standardClones = allClones.filterNot { c ->
            c["isHeadless"] == true || c["pkg"].toString().startsWith("com.roblox.live")
        }
        val clones = if (liveMode) standardClones.ifEmpty { allClones } else standardClones
        val isPaused = running.get() && paused.get()
        val isPurging = purgingNow.get()
        val cloneItems = clones.map { c ->
            val pkg = c["pkg"].toString()
            val ramMb = (c["ramMb"] as? Number)?.toInt() ?: 0
            val live = LiveDashboard.hosting(pkg) || c["isRunning"] == true || ramMb > 0
            val st = slotStates[pkg]
            val acct = RobloxAccountChecker.getCached(pkg)
            val loggedOut = acct?.state == RobloxAccountChecker.LoginState.LOGGED_OUT
            val username = acct?.username?.takeIf { it.isNotBlank() } ?: st?.username.orEmpty()
            val userId = acct?.userId?.takeIf { it > 0L } ?: st?.userId ?: 0L
            if (userId > 0L) ensureAvatarFetchedAsync(userId)
            val avatarUrl = if (userId > 0L) avatarUrlCache[userId].orEmpty() else ""

            val t = targetForClone(cfg, pkg)
            val targetLabel = when {
                t.gameName.isNotBlank() -> t.gameName
                t.placeId.isNotBlank() -> "Place ${t.placeId}"
                t.privateServerUrl.isNotBlank() -> "Private Server"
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
                isPurging -> "Clearing background apps..."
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
