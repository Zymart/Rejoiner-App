package com.roblox.cloner

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    companion object {
        @Volatile var resumed = false
            private set
        private const val METHOD_CHANNEL = "com.roblox.cloner/engine"
        private const val PROGRESS_CHANNEL = "com.roblox.cloner/progress"
        private const val REQ_PICK_APK = 4109
        private const val REQ_DELTA_DOWNLOAD = 4110
        private const val REQ_UPDATE_PERMISSION = 4111
    }

    private val ioExec = Executors.newFixedThreadPool(4)
    private val fastExec = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingOperations = 0

    // A launch or install may still be preparing when Back is pressed. Its
    // result and any queued Live.open() run on the UI thread before this decrement.
    private fun launchWork(executor: java.util.concurrent.Executor, work: () -> Unit) {
        pendingOperations++
        executor.execute {
            try {
                work()
            } finally {
                mainHandler.post { pendingOperations-- }
            }
        }
    }
    @Volatile
    private var progressSink: EventChannel.EventSink? = null
    private var pendingUpdate: Pair<java.io.File, MethodChannel.Result>? = null
    private var pendingPickResult: MethodChannel.Result? = null
    private var pendingDeltaDownloadResult: MethodChannel.Result? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recoverOldDisplay()
        // Automatically restore Rejoiner state after self-update or process restart
        launchWork(ioExec) {
            RejoinerEngine.restoreIfPersisted(this)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        showDisplayRecovery()
    }

    private var displayRecovery: String? = null

    private fun recoverOldDisplay(action: String = "check") {
        launchWork(ioExec) {
            val state = LegacyDisplayRestore.check(applicationContext, action) ?: return@launchWork
            mainHandler.post {
                displayRecovery = state
                showDisplayRecovery()
            }
        }
    }

    // Only shown to someone who kept a phone-wide override in a previous version.
    private fun showDisplayRecovery() {
        val original = displayRecovery ?: return
        if (!resumed || isFinishing || isDestroyed) return
        displayRecovery = null
        if (original == "failed") {
            android.widget.Toast.makeText(this,
                "Could not verify your previous display settings. Check root access and reopen ReLife to retry.",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Restore your phone display?")
            .setMessage("An older ReLife version changed your phone’s resolution. Restore $original or keep the current display and discard the saved settings.")
            .setPositiveButton("Restore") { _, _ -> recoverOldDisplay("restore") }
            .setNegativeButton("Keep current") { _, _ -> recoverOldDisplay("keep") }
            .show()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        LiveDashboard.attach(applicationContext, flutterEngine) {
            resumed && hasWindowFocus() && !isFinishing && !isDestroyed
        }
        LicenseManager.resumeLivePreview(applicationContext)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, PROGRESS_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    progressSink = events
                }

                override fun onCancel(arguments: Any?) {
                    progressSink = null
                }
            }
        )

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL).setMethodCallHandler { call, result ->
            handleMethodCall(call, result)
        }
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        LiveDashboard.detach(flutterEngine)
        if (!LiveDashboard.attached()) LiveRelayStreamer.stop()
        if (isFinishing && !RejoinerEngine.isRunning()) {
            DeltaCloneStorage.cancelLaunchChecks()
        }
        super.cleanUpFlutterEngine(flutterEngine)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Old activities must not accumulate two worker pools after each exit.
        ioExec.shutdown()
        fastExec.shutdown()
        progressSink = null
    }

    override fun popSystemNavigator(): Boolean {
        // Flutter calls this only after routes and dialogs handle Back.
        if (RejoinerEngine.isRunning() || RejoinerService.startPending() || LiveDashboard.hasWork() ||
            pendingOperations > 0 || pendingUpdate != null) {
            moveTaskToBack(true)
        } else {
            finish()
        }
        return true
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (LiveDashboard.dispatchHardwareKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "getLicenseStatus" -> {
                val forceCheck = call.argument<Boolean>("forceCheck") ?: true
                ioExec.execute {
                    val saved = LicenseManager.getSavedKey(this)
                    val res = if (forceCheck && saved.isNotBlank() && !LicenseManager.wasVerifiedRecently(30_000L)) {
                        LicenseManager.verifyAndActivate(this, saved)
                    } else if (LicenseManager.isLicensedInSession()) {
                        LicenseManager.getCurrentMap(this)
                    } else if (saved.isNotBlank()) {
                        LicenseManager.verifyAndActivate(this, saved)
                    } else {
                        LicenseManager.getCurrentMap(this)
                    }
                    mainHandler.post { result.success(res) }
                }
            }

            "activateLicense" -> {
                val key = call.argument<String>("key").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.verifyAndActivate(this, key, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "startAppEmailLogin" -> {
                val email = call.argument<String>("email").orEmpty()
                val password = call.argument<String>("password").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.startEmailLogin(this, email, password, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "resendAppLoginCode" -> {
                val challengeId = call.argument<String>("challengeId").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.resendEmailLoginCode(this, challengeId, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "verifyAppLoginCode" -> {
                val challengeId = call.argument<String>("challengeId").orEmpty()
                val code = call.argument<String>("code").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.verifyEmailLoginCode(this, challengeId, code, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "resetAppAccountKeyHwid" -> {
                val selectionToken = call.argument<String>("selectionToken").orEmpty()
                val keyId = call.argument<String>("keyId").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.resetAccountKeyHwid(this, selectionToken, keyId, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "cleanupTempApks" -> {
                val sourcePath = call.argument<String>("sourcePath")
                val deleteStaged = call.argument<Boolean>("deleteStagedOutputs") ?: true
                ioExec.execute {
                    val ok = ApkClonerEngine.cleanupTempAndSourceApks(this, sourcePath, deleteStaged)
                    mainHandler.post { result.success(ok) }
                }
            }

            "refreshAppAccountKeys" -> {
                val selectionToken = call.argument<String>("selectionToken").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.refreshAccountKeys(this, selectionToken, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "selectAppAccountKey" -> {
                val selectionToken = call.argument<String>("selectionToken").orEmpty()
                val keyId = call.argument<String>("keyId").orEmpty()
                val serverUrl = call.argument<String>("serverUrl")
                ioExec.execute {
                    val res = LicenseManager.selectAccountKey(this, selectionToken, keyId, serverUrl)
                    mainHandler.post { result.success(res) }
                }
            }

            "ownerAppAction" -> {
                val action = call.argument<String>("action").orEmpty()
                val rawParams = call.argument<Map<*, *>>("params") ?: emptyMap<Any, Any>()
                val cleanParams = rawParams.entries.associate { (k, v) -> k.toString() to v }
                ioExec.execute {
                    val res = LicenseManager.callOwnerAppApi(this, action, cleanParams)
                    mainHandler.post { result.success(res) }
                }
            }

            "logoutLicense" -> {
                LicenseManager.clearSession(this)
                result.success(LicenseManager.getCurrentMap(this))
            }

            "installSelfUpdate" -> {
                val url = call.argument<String>("url")
                launchWork(ioExec) {
                    val res = LicenseManager.installSelfUpdate(this, url) { pct, detail ->
                        mainHandler.post {
                            progressSink?.success(
                                mapOf("stage" to "self_update", "percent" to pct, "detail" to detail)
                            )
                        }
                    }
                    mainHandler.post {
                        if (res["needsPermission"] != true) {
                            result.success(res)
                        } else if (pendingUpdate != null) {
                            result.success(mapOf("ok" to false, "message" to "An update is waiting for install permission."))
                        } else {
                            pendingUpdate = java.io.File(res["path"] as String) to result
                            runCatching {
                                startActivityForResult(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                                    REQ_UPDATE_PERMISSION
                                )
                            }.onFailure {
                                pendingUpdate = null
                                result.success(mapOf("ok" to false, "message" to "Allow ReLife under Install unknown apps in Android settings, then retry."))
                            }
                        }
                    }
                }
            }

            "setLicenseServerUrl" -> {
                val url = call.argument<String>("url").orEmpty()
                LicenseManager.setServerUrl(this, url)
                result.success(true)
            }

            "openExternalUrl" -> {
                val url = call.argument<String>("url").orEmpty().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    result.success(runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.isSuccess)
                } else {
                    result.success(false)
                }
            }

            "getSystemReadiness" -> ioExec.execute {
                val res = RobloxInspector.getSystemReadiness(this)
                mainHandler.post { result.success(res) }
            }

            "checkUpdates" -> {
                val checkRemote = call.argument<Boolean>("checkRemote") ?: true
                ioExec.execute {
                    val res = DeltaUpdateDetector.checkForUpdates(this, checkRemote)
                    mainHandler.post { result.success(res) }
                }
            }

            "getDriveSource" -> result.success(DeltaDriveDownloader.getSavedSourceUrl(this))

            "setDriveSource" -> {
                val url = call.argument<String>("url").orEmpty().trim()
                DeltaDriveDownloader.setSavedSourceUrl(this, url)
                result.success(true)
            }

            "downloadFromDrive" -> {
                val argUrl = call.argument<String>("url")?.trim().orEmpty()
                if (argUrl.isNotBlank()) {
                    DeltaDriveDownloader.setSavedSourceUrl(this, argUrl)
                }
                val targetUrl = argUrl.ifBlank { DeltaDriveDownloader.getSavedSourceUrl(this) }
                launchWork(ioExec) {
                    val res = DeltaDriveDownloader.downloadLatestApk(this, targetUrl) { pct, detail ->
                        mainHandler.post {
                            progressSink?.success(
                                mapOf(
                                    "stage" to "download",
                                    "percent" to pct,
                                    "detail" to detail
                                )
                            )
                        }
                    }
                    mainHandler.post {
                        result.success(
                            mapOf(
                                "ok" to res.ok,
                                "path" to res.apkPath,
                                "name" to res.fileName,
                                "version" to res.version,
                                "message" to res.message
                            )
                        )
                    }
                }
            }

            "openDeltaBrowser" -> {
                if (pendingDeltaDownloadResult != null) {
                    result.error("BUSY", "Delta downloader already open", null)
                    return
                }
                pendingDeltaDownloadResult = result
                val url = call.argument<String>("url") ?: DeltaBrowserActivity.DEFAULT_URL
                startActivityForResult(
                    Intent(this, DeltaBrowserActivity::class.java).putExtra(DeltaBrowserActivity.EXTRA_URL, url),
                    REQ_DELTA_DOWNLOAD
                )
            }

            "scanInstalledSources" -> ioExec.execute {
                val res = RobloxInspector.scanInstalledRobloxSources(this)
                mainHandler.post { result.success(res) }
            }

            "scanStorageApks" -> ioExec.execute {
                val res = RobloxInspector.scanApkFilesOnStorage(this)
                mainHandler.post { result.success(res) }
            }

            "inspectApkFile" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = RobloxInspector.inspectApkFile(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "listInstalledClones" -> ioExec.execute {
                val res = RobloxInspector.listInstalledClonesWithLiveTelemetry(this)
                mainHandler.post { result.success(res) }
            }

            "pickApkFile" -> {
                if (pendingPickResult != null) {
                    result.error("BUSY", "File picker already open", null)
                    return
                }
                pendingPickResult = result
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                }
                startActivityForResult(intent, REQ_PICK_APK)
            }

            "cloneApk" -> {
                val args = call.arguments as? Map<*, *> ?: emptyMap<String, Any>()
                val defaultSlim = RejoinerEngine.loadConfig(this).slimCloneApk
                val req = ApkClonerEngine.CloneRequest(
                    sourceType = args["sourceType"]?.toString() ?: "installed",
                    sourceValue = args["sourceValue"]?.toString() ?: "com.roblox.client",
                    targetPkg = args["targetPkg"]?.toString() ?: "com.roblox.clienv",
                    cloneLabel = args["cloneLabel"]?.toString() ?: "Roblox Delta 1",
                    slotNumber = (args["slotNumber"] as? Number)?.toInt() ?: 1,
                    floatingEnabled = false,
                    deltaSource = args["deltaSource"] == true,
                    spoofIdentity = args["deltaSource"] == true && args["spoofIdentity"] == true,
                    updateExisting = args["updateExisting"] == true,
                    keepAwake = args["keepAwake"] as? Boolean ?: true,
                    badgeColorArgb = (args["badgeColorArgb"] as? Number)?.toInt() ?: 0xFF00F0FF.toInt(),
                    hueShiftDeg = (args["hueShiftDeg"] as? Number)?.toFloat() ?: 0f,
                    tileIndex = (args["tileIndex"] as? Number)?.toInt() ?: 0,
                    tileTotal = (args["tileTotal"] as? Number)?.toInt() ?: 4,
                    spoofedAndroidId = args["spoofedAndroidId"]?.toString() ?: "",
                    autoInstall = args["autoInstall"] as? Boolean ?: true,
                    grantOverlayAfterInstall = args["grantOverlayAfterInstall"] as? Boolean ?: true,
                    headlessMode = args["headlessMode"] as? Boolean ?: false,
                    stripUnusedAbis = args["stripUnusedAbis"] as? Boolean ?: defaultSlim,
                    slimAssets = args["slimAssets"] as? Boolean ?: defaultSlim
                )
                if (!LicenseManager.isLicensedInSession()) {
                    result.success(
                        mapOf(
                            "ok" to false,
                            "outputApkPath" to "",
                            "targetPkg" to req.targetPkg,
                            "cloneLabel" to req.cloneLabel,
                            "installedViaRoot" to false,
                            "launchedSystemInstaller" to false,
                            "message" to "Strict 1-HWID license verification required before cloning."
                        )
                    )
                    return
                }
                val maxAllowed = LicenseManager.getMaxClonesAllowed()
                if (req.slotNumber > maxAllowed) {
                    result.success(
                        mapOf(
                            "ok" to false,
                            "outputApkPath" to "",
                            "targetPkg" to req.targetPkg,
                            "cloneLabel" to req.cloneLabel,
                            "installedViaRoot" to false,
                            "launchedSystemInstaller" to false,
                            "message" to "License tier limit reached (max $maxAllowed clones allowed)."
                        )
                    )
                    return
                }
                launchWork(ioExec) {
                    val res = ApkClonerEngine.cloneApk(this, req) { stage, pct, detail ->
                        mainHandler.post {
                            progressSink?.success(
                                mapOf(
                                    "stage" to stage,
                                    "percent" to pct,
                                    "detail" to detail
                                )
                            )
                        }
                    }
                    mainHandler.post {
                        result.success(
                            mapOf(
                                "ok" to res.ok,
                                "outputApkPath" to res.outputApkPath,
                                "targetPkg" to res.targetPkg,
                                "cloneLabel" to res.cloneLabel,
                                "installedViaRoot" to res.installedViaRoot,
                                "launchedSystemInstaller" to res.launchedSystemInstaller,
                                "message" to res.message
                            )
                        )
                    }
                }
            }

            "launchClone" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                launchWork(ioExec) {
                    val delta = pkg in RobloxInspector.deltaPackages(this)
                    if (delta && RobloxInspector.isRootAvailable()) {
                        runCatching {
                            val rCfg = RejoinerEngine.loadConfig(this)
                            if (rCfg.wipeCacheBeforeLaunch && !LiveDashboard.hosting(pkg)) {
                                DeviceOptimizer.wipeCacheAndLogsBeforeLaunch(pkg)
                            }
                            DeviceOptimizer.applyFFlagsForPackages(this, listOf(pkg), rCfg.potatoFFlagsEnabled, rCfg.targetFpsCap)
                        }
                    }
                    val ok = LiveDashboard.launch(this, pkg, "") ?: RobloxInspector.launchPackage(this, pkg)
                    if (ok && delta) DeltaCloneStorage.checkAfterLaunch(this)
                    mainHandler.post { result.success(ok) }
                }
            }

            "optimizeDeviceForClones" -> ioExec.execute {
                val res = DeviceOptimizer.optimizeDeviceForClones()
                mainHandler.post { result.success(res) }
            }

            "restoreDeviceDefaults" -> ioExec.execute {
                val res = DeviceOptimizer.restoreDeviceDefaults()
                mainHandler.post { result.success(res) }
            }

            "applyPotatoFFlagsNow" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                val fpsCap = (call.argument<Number>("fpsCap")?.toInt() ?: 30).coerceIn(5, 60)
                ioExec.execute {
                    val pkgs = RobloxInspector.deltaPackages(this)
                    val count = DeviceOptimizer.applyFFlagsForPackages(this, pkgs, enabled, fpsCap)
                    mainHandler.post { result.success(mapOf("ok" to true, "appliedCount" to count)) }
                }
            }

            "stopClone" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                ioExec.execute {
                    val ok = RobloxInspector.stopPackage(pkg)
                    mainHandler.post { result.success(ok) }
                }
            }

            "clearCloneCache" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                ioExec.execute {
                    val ok = RobloxInspector.clearPackageCache(pkg)
                    mainHandler.post { result.success(ok) }
                }
            }

            "uninstallClone" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                ioExec.execute {
                    val ok = RobloxInspector.uninstallPackage(this, pkg)
                    mainHandler.post { result.success(ok) }
                }
            }

            "applyGridPreset" -> {
                val pkgs = (call.argument<List<*>>("pkgs") ?: emptyList<Any>()).mapNotNull { it?.toString() }
                val preset = call.argument<String>("preset") ?: "2x2"
                ioExec.execute {
                    val count = RobloxInspector.applyGridPresetAndArrange(this, pkgs, preset)
                    mainHandler.post { result.success(count) }
                }
            }

            "killAllClones" -> {
                val pkgs = (call.argument<List<*>>("pkgs") ?: emptyList<Any>()).mapNotNull { it?.toString() }
                ioExec.execute {
                    var stopped = 0
                    for (p in pkgs) {
                        if (RobloxInspector.stopPackage(p)) stopped++
                    }
                    mainHandler.post { result.success(stopped) }
                }
            }

            "inspectModeAccounts" -> {
                val fromLive = call.argument<Boolean>("fromLive") == true
                val toLive = call.argument<Boolean>("toLive") == true
                ioExec.execute {
                    val info = CloneAccountMigrator.inspectModeSwitch(this, fromLive, toLive)
                    mainHandler.post { result.success(info) }
                }
            }

            "migrateModeAccounts" -> {
                val fromLive = call.argument<Boolean>("fromLive") == true
                val toLive = call.argument<Boolean>("toLive") == true
                ioExec.execute {
                    val res = CloneAccountMigrator.migrateAccounts(this, fromLive, toLive)
                    mainHandler.post { result.success(res) }
                }
            }

            "logoutModeAccounts" -> {
                val liveMode = call.argument<Boolean>("liveMode") == true
                ioExec.execute {
                    val res = CloneAccountMigrator.logoutModeAccounts(this, liveMode)
                    mainHandler.post { result.success(res) }
                }
            }

            "requestOverlayPermission" -> {
                if (Build.VERSION.SDK_INT >= 23) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                result.success(true)
            }

            "requestAllFilesPermission" -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    runCatching {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:$packageName")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                result.success(true)
            }

            "grantRootPermissions" -> ioExec.execute {
                val ok = RobloxInspector.isRootAvailable(forceRecheck = true)
                if (ok) {
                    RobloxInspector.execRoot(
                        "appops set '$packageName' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                            "appops set '$packageName' MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1; " +
                            "appops set '$packageName' REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1; " +
                            "dumpsys deviceidle whitelist +'$packageName' >/dev/null 2>&1"
                    )
                }
                mainHandler.post { result.success(ok) }
            }

            "getRejoinerConfig" -> ioExec.execute {
                val cfg = RejoinerEngine.loadConfig(this).toMap() +
                    ("savedScriptKeys" to DeltaCloneStorage.savedScriptKeys(this))
                mainHandler.post { result.success(cfg) }
            }

            "saveRejoinerConfig" -> {
                val args = call.arguments as? Map<*, *> ?: emptyMap<String, Any>()
                ioExec.execute {
                    try {
                        val saved = synchronized(DeltaCloneStorage) {
                            val edits = args["scriptKeyEdits"] as? Map<*, *>
                            if (edits != null) DeltaCloneStorage.updateScriptKeys(this, edits)
                            val (config, warning) = RejoinerEngine.saveConfig(this, args)
                            config.toMap() + ("scriptWarning" to warning) +
                                ("savedScriptKeys" to DeltaCloneStorage.savedScriptKeys(this))
                        }
                        mainHandler.post { result.success(saved) }
                    } catch (_: Exception) {
                        mainHandler.post { result.error("SAVE_FAILED", "Could not save ReLife setup. Please retry.", null) }
                    }
                }
            }

            "getRejoinerStatus" -> fastExec.execute {
                val status = RejoinerEngine.getStatus(this)
                mainHandler.post { result.success(status) }
            }

            "startRejoiner" -> {
                if (!LicenseManager.isLicensedInSession()) {
                    result.success(mapOf("ok" to false, "message" to "License verification required."))
                    return
                }
                launchWork(fastExec) {
                    val resp = runCatching {
                        RejoinerService.startService(applicationContext)
                        mapOf("ok" to true, "running" to true)
                    }.getOrElse {
                        mapOf("ok" to false, "message" to (it.message ?: "Failed to start service"))
                    }
                    mainHandler.post { result.success(resp) }
                }
            }

            "pauseRejoiner" -> {
                fastExec.execute {
                    RejoinerEngine.pause(applicationContext)
                    mainHandler.post { result.success(mapOf("ok" to true, "running" to RejoinerEngine.isRunning(), "paused" to true)) }
                }
            }

            "resumeRejoiner" -> {
                fastExec.execute {
                    RejoinerEngine.resume(applicationContext)
                    mainHandler.post { result.success(mapOf("ok" to true, "running" to RejoinerEngine.isRunning(), "paused" to false)) }
                }
            }

            "stopRejoiner" -> {
                fastExec.execute {
                    runCatching { RejoinerService.stopService(applicationContext) }
                    mainHandler.post { result.success(mapOf("ok" to true, "running" to false, "paused" to false)) }
                }
            }

            "testRejoinerWebhook" -> {
                val url = call.argument<String>("url").orEmpty()
                ioExec.execute {
                    val res = RejoinerEngine.sendTestWebhook(url, this)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmGetOverview" -> ioExec.execute {
                val res = DeltaFileManager.getOverview(this)
                mainHandler.post { result.success(res) }
            }

            "fmListDir" -> {
                val path = call.argument<String>("path").orEmpty()
                val showHidden = call.argument<Boolean>("showHidden") != false
                ioExec.execute {
                    val res = DeltaFileManager.listDir(this, path, showHidden)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmSearchFiles" -> {
                val path = call.argument<String>("path").orEmpty()
                val query = call.argument<String>("query").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.searchFiles(this, path, query)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmReadFile" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.readFile(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmWriteFile" -> {
                val path = call.argument<String>("path").orEmpty()
                val content = call.argument<String>("content").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.writeFile(this, path, content)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmDeletePaths" -> {
                val paths = (call.argument<List<*>>("paths") ?: emptyList<Any>()).mapNotNull { it?.toString() }
                ioExec.execute {
                    val res = DeltaFileManager.deletePaths(this, paths)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmCreateDir" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.createDir(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmRenamePath" -> {
                val src = call.argument<String>("src").orEmpty()
                val newName = call.argument<String>("newName").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.renamePath(this, src, newName)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmCopyOrMove" -> {
                val sources = (call.argument<List<*>>("sources") ?: emptyList<Any>()).mapNotNull { it?.toString() }
                val destDir = call.argument<String>("destDir").orEmpty()
                val move = call.argument<Boolean>("move") == true
                ioExec.execute {
                    val res = DeltaFileManager.copyOrMove(this, sources, destDir, move)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmChmodPath" -> {
                val path = call.argument<String>("path").orEmpty()
                val mode = call.argument<String>("mode").orEmpty()
                val recursive = call.argument<Boolean>("recursive") == true
                ioExec.execute {
                    val res = DeltaFileManager.chmodPath(this, path, mode, recursive)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmFixMediaPerms" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.fixMediaPerms(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmListZip" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.listZipContents(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmExtractZip" -> {
                val zipPath = call.argument<String>("zipPath").orEmpty()
                val destDir = call.argument<String>("destDir").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.extractZip(this, zipPath, destDir)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmCompressZip" -> {
                val sources = (call.argument<List<*>>("sources") ?: emptyList<Any>()).mapNotNull { it?.toString() }
                val zipPath = call.argument<String>("zipPath").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.compressToZip(this, sources, zipPath)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmInstallApk" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.installApk(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmPullWorkspaceToMaster" -> {
                val path = call.argument<String>("path").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.pullWorkspaceToMaster(this, path)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmWatchStart" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.watchStart(this, pkg)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmWatchPoll" -> ioExec.execute {
                val res = DeltaFileManager.watchPoll(this)
                mainHandler.post { result.success(res) }
            }

            "fmWatchStop" -> ioExec.execute {
                val res = DeltaFileManager.watchStop()
                mainHandler.post { result.success(res) }
            }

            "fmWatchClear" -> ioExec.execute {
                val res = DeltaFileManager.watchClearLogs()
                mainHandler.post { result.success(res) }
            }

            "fmInspectKeys" -> {
                val pkg = call.argument<String>("pkg").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.inspectCloneKeys(this, pkg)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmApplyManualKey" -> {
                val key = call.argument<String>("key").orEmpty()
                ioExec.execute {
                    val res = DeltaFileManager.applyManualKeyToClone(this, key)
                    mainHandler.post { result.success(res) }
                }
            }

            "fmSyncAllNow" -> ioExec.execute {
                val res = DeltaFileManager.syncAllNow(this)
                mainHandler.post { result.success(res) }
            }

            else -> result.notImplemented()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_UPDATE_PERMISSION) {
            val (apk, result) = pendingUpdate ?: return
            pendingUpdate = null
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                result.success(mapOf("ok" to false, "message" to "Install permission denied. Allow ReLife to install unknown apps, then retry."))
                return
            }
            launchWork(ioExec) {
                val response = ReLifeInstallReceiver.requestInstall(this, apk)
                mainHandler.post { result.success(response) }
            }
            return
        }
        if (requestCode == REQ_DELTA_DOWNLOAD) {
            val res = pendingDeltaDownloadResult
            pendingDeltaDownloadResult = null
            if (res == null) return
            if (resultCode == Activity.RESULT_OK && data != null) {
                val path = data.getStringExtra(DeltaBrowserActivity.RESULT_APK_PATH).orEmpty()
                val name = data.getStringExtra(DeltaBrowserActivity.RESULT_APK_NAME).orEmpty()
                res.success(mapOf("ok" to true, "path" to path, "name" to name))
            } else {
                res.success(mapOf("ok" to false))
            }
            return
        }
        if (requestCode == REQ_PICK_APK) {
            val res = pendingPickResult
            pendingPickResult = null
            if (res == null) return
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri == null) {
                res.success(null)
                return
            }
            val name = ApkClonerEngine.queryDisplayNameFromUri(this, uri) ?: "picked.apk"
            res.success(mapOf("uri" to uri.toString(), "name" to name))
        }
    }
}
