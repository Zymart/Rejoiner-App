package com.roblox.cloner

import com.robloxcloner.runtime.CloneGrid
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Inspects installed Roblox / Delta base APKs, active cloned packages, live floating bounds,
 * root availability, overlay/storage permissions, and shared `/sdcard/Delta/` executor directories.
 */
object RobloxInspector {

    @Volatile
    private var rootShellAvailable: Boolean? = null
    @Volatile
    private var rootSuBinary: String = "su"
    @Volatile
    private var rootUseSuZeroMode: Boolean = false

    private val SU_CANDIDATES = listOf(
        "su",
        "/system/xbin/su",
        "/system/bin/su",
        "/sbin/su",
        "/su/bin/su",
        "/vendor/bin/su",
        "/product/bin/su",
        "/odm/bin/su",
        "/debug_ramdisk/su",
        "/data/adb/ap/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/magisk/su",
        "/magisk/.core/bin/su",
        "/system/xbin/daemonsu",
        "/data/local/tmp/su"
    )

    private fun runSuProbe(args: List<String>, timeoutSec: Long = 10L): String {
        return runCatching {
            val p = ProcessBuilder(args).redirectErrorStream(true).start()
            val sb = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { sb.append(it).append('\n') }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            reader.join(600L)
            if (done) sb.toString() else ""
        }.getOrDefault("")
    }

    fun isRootAvailable(forceRecheck: Boolean = false): Boolean {
        if (!forceRecheck && rootShellAvailable == true) return true
        for (bin in SU_CANDIDATES) {
            if (bin.startsWith("/") && !File(bin).exists()) continue
            // Standard `su -c id` (Magisk, KernelSU, APatch, UGPhone, most cloud phones)
            if (runSuProbe(listOf(bin, "-c", "id")).contains("uid=0")) {
                rootSuBinary = bin
                rootUseSuZeroMode = false
                rootShellAvailable = true
                return true
            }
            // Fallback `su 0 sh -c id` (Redfinger / VSPhone / AOSP images rejecting `-c`)
            if (runSuProbe(listOf(bin, "0", "sh", "-c", "id")).contains("uid=0")) {
                rootSuBinary = bin
                rootUseSuZeroMode = true
                rootShellAvailable = true
                return true
            }
        }
        rootShellAvailable = false
        return false
    }

    fun startRootProcess(cmd: String): Process? {
        val bin = if (rootShellAvailable == true) rootSuBinary else {
            if (isRootAvailable()) rootSuBinary else "su"
        }
        val args = if (rootUseSuZeroMode) {
            listOf(bin, "0", "sh", "-c", cmd)
        } else {
            listOf(bin, "-c", cmd)
        }
        return runCatching {
            ProcessBuilder(args).redirectErrorStream(true).start()
        }.getOrNull()
    }

    fun execRoot(cmd: String, timeoutSec: Long = 35L): String {
        val bin = if (rootShellAvailable == true) rootSuBinary else {
            if (isRootAvailable()) rootSuBinary else "su"
        }
        val args = if (rootUseSuZeroMode) {
            listOf(bin, "0", "sh", "-c", cmd)
        } else {
            listOf(bin, "-c", cmd)
        }
        return runCatching {
            val p = ProcessBuilder(args).redirectErrorStream(true).start()
            val sb = StringBuilder()
            try {
                // Close stdin immediately so sub-commands never hang waiting for input and FD never leaks.
                runCatching { p.outputStream.close() }
                val reader = Thread {
                    runCatching {
                        p.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { sb.append(it).append('\n') }
                        }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                val done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
                if (!done) {
                    p.destroyForcibly()
                }
                reader.join(1000L)
                sb.toString().trim()
            } finally {
                runCatching { p.outputStream.close() }
                runCatching { p.inputStream.close() }
                runCatching { p.errorStream.close() }
                runCatching { p.destroyForcibly() }
            }
        }.getOrDefault("")
    }

    fun scanInstalledRobloxSources(ctx: Context): List<Map<String, Any?>> {
        val pm = ctx.packageManager
        val pkgs = listOfNotNull(runCatching { pm.getPackageInfo("com.roblox.client", PackageManager.GET_META_DATA) }.getOrNull())
        val out = mutableListOf<Map<String, Any?>>()

        for (pi in pkgs) {
            val pkg = pi.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val ai = pi.applicationInfo ?: continue
            val meta = ai.metaData
            val isClonedByUs = meta?.containsKey("com.robloxcloner.slot_number") == true
            if (isClonedByUs || pkg != "com.roblox.client") continue
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)

            val apkFile = File(ai.sourceDir)
            val isDelta = runCatching { hasDeltaMarker(ai) }.getOrNull() ?: continue
            val iconB64 = drawableToBase64(runCatching { ai.loadIcon(pm) }.getOrNull())
            val vCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()

            out.add(
                mapOf(
                    "pkg" to pkg,
                    "label" to label,
                    "versionName" to (pi.versionName ?: ""),
                    "versionCode" to vCode,
                    "apkPath" to ai.sourceDir,
                    "sizeMb" to ((apkFile.length().coerceAtLeast(0L)) / (1024.0 * 1024.0)),
                    "splitCount" to (ai.splitSourceDirs?.size ?: 0),
                    "isDelta" to isDelta,
                    "isRoblox" to true,
                    "isClone" to false,
                    "isClonedByUs" to false,
                    "isAppCloner" to detectAppClonerInsideApk(apkFile),
                    "slotNumber" to 1,
                    "floatingEnabled" to false,
                    "iconB64" to iconB64
                )
            )
        }
        return out.sortedWith(
            compareByDescending<Map<String, Any?>> { it["isRoblox"] == true }
                .thenByDescending { it["isDelta"] == true }
                .thenBy { it["label"].toString().lowercase() }
        )
    }

    fun scanApkFilesOnStorage(ctx: Context): List<Map<String, Any?>> {
        val roots = mutableListOf(
            File("/storage/emulated/0/Download"),
            File("/storage/emulated/0/Downloads"),
            File("/storage/emulated/0/Delta"),
            File("/storage/emulated/0/Documents"),
            File("/storage/emulated/0")
        )
        ctx?.let { roots.add(0, File(it.filesDir, "delta_downloads")) }
        val seen = HashSet<String>()
        val results = mutableListOf<Map<String, Any?>>()
        for (dir in roots) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = dir.listFiles()?.filter { it.isFile && it.name.lowercase().endsWith(".apk") } ?: continue
            for (f in files) {
                val path = f.absolutePath
                if (!seen.add(path)) continue
                if (f.length() < 10L * 1024L * 1024L) continue // Skip tiny unrelated APKs
                val nameLo = f.name.lowercase()
                val looksRoblox = nameLo.contains("roblox") || nameLo.contains("rolbox") || nameLo.contains("delta") || nameLo.contains("clien")
                if (!looksRoblox && dir.absolutePath == "/storage/emulated/0") continue
                val pi = runCatching { ctx.packageManager.getPackageArchiveInfo(path, 0) }.getOrNull() ?: continue
                if (pi.packageName != "com.roblox.client") continue
                val isDelta = runCatching { RobloxEdition.hasDeltaMarker(f) }.getOrNull() ?: continue
                results.add(
                    mapOf(
                        "pkg" to pi.packageName,
                        "versionName" to pi.versionName,
                        "name" to f.name,
                        "path" to path,
                        "sizeMb" to (f.length() / (1024.0 * 1024.0)),
                        "isDelta" to isDelta
                    )
                )
            }
        }
        return results.sortedByDescending { it["name"].toString() }
    }

    fun inspectApkFile(ctx: Context, path: String): Map<String, Any?> {
        val f = File(path)
        if (!f.exists()) return mapOf("ok" to false, "error" to "File not found: $path")
        val pm = ctx.packageManager
        val pi: PackageInfo? = runCatching {
            pm.getPackageArchiveInfo(path, PackageManager.GET_META_DATA)?.also {
                it.applicationInfo?.sourceDir = path
                it.applicationInfo?.publicSourceDir = path
            }
        }.getOrNull()

        if (pi?.packageName != "com.roblox.client") return mapOf("ok" to false, "error" to "Select a Roblox APK.")
        val isDelta = runCatching { RobloxEdition.hasDeltaMarker(f) }.getOrNull()
            ?: return mapOf("ok" to false, "error" to "Cannot inspect APK.")
        val label = runCatching { pi.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: f.nameWithoutExtension
        val iconB64 = runCatching { pi?.applicationInfo?.loadIcon(pm)?.let { drawableToBase64(it) } }.getOrNull()
        val vCode = pi?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
        } ?: 0L

        return mapOf(
            "ok" to true,
            "path" to path,
            "pkg" to (pi?.packageName ?: "com.roblox.client"),
            "label" to label,
            "versionName" to (pi?.versionName ?: "Unknown"),
            "versionCode" to vCode,
            "sizeMb" to (f.length() / (1024.0 * 1024.0)),
            "isDelta" to isDelta,
            "iconB64" to iconB64
        )
    }

    private data class CachedCloneMeta(
        val sourceDir: String,
        val lastUpdateTime: Long,
        val label: String,
        val versionName: String,
        val sizeMb: Double,
        val isDelta: Boolean,
        val isClonedByUs: Boolean,
        val isAppCloner: Boolean,
        val slotNumber: Int,
        val floatingEnabled: Boolean,
        val isHeadless: Boolean,
        val iconB64: String?
    )

    private val cloneMetaCache = java.util.concurrent.ConcurrentHashMap<String, CachedCloneMeta>()

    // Use the installed-clone scan. Never reopen a large APK on the input thread.
    fun isNormalClone(pkg: String): Boolean =
        cloneMetaCache[pkg]?.let { it.isClonedByUs && !it.isDelta } == true

    private val cloneScanLock = Any()
    @Volatile
    private var lastLiveMemMap: Map<String, Int> = emptyMap()
    @Volatile
    private var lastLiveMemAtMs: Long = 0L

    private var scannedAt: Long = -1L
    private var recentClones = emptyList<Map<String, Any?>>()

    fun listInstalledClones(ctx: Context, forStatus: Boolean = false): List<Map<String, Any?>> = synchronized(cloneScanLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (forStatus && scannedAt >= 0 && now - scannedAt < 15_000L) return@synchronized recentClones
        val pm = ctx.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(PackageManager.GET_META_DATA) }.getOrDefault(emptyList())
        val scanPrefs = ctx.applicationContext.getSharedPreferences("relife_apk_scan_cache", Context.MODE_PRIVATE)
        var scanPrefsEditor: android.content.SharedPreferences.Editor? = null
        val installed = mutableListOf<Map<String, Any?>>()
        val seenPkgs = HashSet<String>()
        for (pi in pkgs) {
            val pkg = pi.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val ai = pi.applicationInfo ?: continue
            val meta = ai.metaData
            val isClonedByUs = meta?.containsKey("com.robloxcloner.slot_number") == true
            val isRobloxClone = pkg.startsWith("com.roblox.") && pkg != "com.roblox.client"
            if (!isClonedByUs && !isRobloxClone) continue

            seenPkgs.add(pkg)
            val srcDir = ai.sourceDir.orEmpty()
            val updatedAt = pi.lastUpdateTime
            val cached = cloneMetaCache[pkg]
            val entry = if (cached != null && cached.sourceDir == srcDir && cached.lastUpdateTime == updatedAt) {
                cached
            } else {
                // Only scan the large 200MB APK zip ONCE per install/update (persisted across restarts)!
                val apkFile = File(srcDir)
                val cacheKey = "v2_${pkg}_$updatedAt"
                val persisted = scanPrefs.getString(cacheKey, null)
                val isAppCloner: Boolean
                val isDelta: Boolean
                if (persisted != null) {
                    val parts = persisted.split('|')
                    isDelta = parts.getOrNull(0) == "1"
                    isAppCloner = parts.getOrNull(1) == "1"
                } else {
                    isAppCloner = if (isClonedByUs) false else detectAppClonerInsideApk(apkFile)
                    isDelta = runCatching { hasDeltaMarker(ai) }.getOrDefault(false)
                    if (scanPrefsEditor == null) scanPrefsEditor = scanPrefs.edit()
                    scanPrefsEditor?.putString(cacheKey, "${if (isDelta) "1" else "0"}|${if (isAppCloner) "1" else "0"}")
                }
                val slot = meta?.getInt("com.robloxcloner.slot_number", guessSlotNumber(pkg)) ?: guessSlotNumber(pkg)
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)
                val iconB64 = drawableToBase64(runCatching { ai.loadIcon(pm) }.getOrNull())
                val isHeadless = meta?.getBoolean("com.robloxcloner.headless", false) == true ||
                    pkg.startsWith("com.roblox.live")
                val fresh = CachedCloneMeta(
                    sourceDir = srcDir,
                    lastUpdateTime = updatedAt,
                    label = label,
                    versionName = pi.versionName ?: "",
                    sizeMb = (apkFile.length().coerceAtLeast(0L)) / (1024.0 * 1024.0),
                    isDelta = isDelta,
                    isClonedByUs = isClonedByUs,
                    isAppCloner = isAppCloner,
                    slotNumber = slot,
                    floatingEnabled = !isHeadless && (meta?.getBoolean("com.robloxcloner.floating", isClonedByUs || isAppCloner) ?: false),
                    isHeadless = isHeadless,
                    iconB64 = iconB64
                )
                cloneMetaCache[pkg] = fresh
                fresh
            }

            installed.add(
                mapOf(
                    "pkg" to pkg,
                    "label" to entry.label,
                    "versionName" to entry.versionName,
                    "sizeMb" to entry.sizeMb,
                    "isDelta" to entry.isDelta,
                    "isClonedByUs" to entry.isClonedByUs,
                    "isAppCloner" to entry.isAppCloner,
                    "slotNumber" to entry.slotNumber,
                    "floatingEnabled" to entry.floatingEnabled,
                    "isHeadless" to entry.isHeadless,
                    "iconB64" to entry.iconB64
                )
            )
        }
        scanPrefsEditor?.apply()
        cloneMetaCache.keys.retainAll(seenPkgs)

        scannedAt = now
        recentClones = installed.sortedBy { (it["slotNumber"] as? Int) ?: 99 }
        recentClones
    }

    fun listInstalledClonesWithLiveTelemetry(
        ctx: Context,
        includeBounds: Boolean = false,
        forceMemRefresh: Boolean = false,
        forStatus: Boolean = false
    ): List<Map<String, Any?>> {
        val sortedInstalled = listInstalledClones(ctx, forStatus)
        val root = isRootAvailable()
        val now = System.currentTimeMillis()
        val liveMem = if (root && sortedInstalled.isNotEmpty()) {
            if (forceMemRefresh || lastLiveMemAtMs == 0L || (now - lastLiveMemAtMs) >= 8_000L) {
                val freshMem = readLiveMemoryMb(sortedInstalled.map { it["pkg"].toString() })
                lastLiveMemMap = freshMem
                lastLiveMemAtMs = now
                freshMem
            } else {
                lastLiveMemMap
            }
        } else {
            emptyMap()
        }
        val savedBounds = if (includeBounds && root && sortedInstalled.isNotEmpty()) {
            readSavedFloatingBoundsMap(sortedInstalled.map { it["pkg"].toString() })
        } else {
            emptyMap()
        }

        return sortedInstalled.map { item ->
            val pkg = item["pkg"].toString()
            val ram = liveMem[pkg] ?: 0
            val rect = savedBounds[pkg]
            item.toMutableMap().apply {
                put("ramMb", ram)
                put("isRunning", ram > 0)
                put("bounds", rect?.let { mapOf("left" to it.left, "top" to it.top, "right" to it.right, "bottom" to it.bottom) })
            }
        }
    }

    /**
     * Reads primary PID + VmRSS MB + CPU ticks (utime+stime) for all clones in ONE lightweight root call.
     * Returns `null` if the root shell timed out under heavy load (sentinel missing), so callers
     * never falsely declare loading clones dead when `su` is momentarily busy.
     */
    fun readBatchProcessStatsChecked(pkgs: List<String>): Map<String, Triple<Int, Int, Long>>? {
        if (!isRootAvailable() || pkgs.isEmpty()) return emptyMap()
        val body = pkgs.joinToString("; ") { p ->
            val safe = p.replace("'", "")
            "pid=\$(pidof '$safe' 2>/dev/null | awk '{print \$1}'); " +
                "if [ -n \"\$pid\" ]; then " +
                "echo -800 > \"/proc/\$pid/oom_score_adj\" 2>/dev/null; " +
                "rss=0; while read -r k v _; do [ \"\$k\" = 'VmRSS:' ] && { rss=\$((v / 1024)); break; }; done < \"/proc/\$pid/status\" 2>/dev/null; " +
                "st=\$(cat \"/proc/\$pid/stat\" 2>/dev/null); " +
                "echo '$safe':\"\$pid\":\"\$rss\":\"\$st\"; fi"
        }
        val cmd = "$body; echo __RELIFE_PS_OK__"
        val out = execRoot(cmd, timeoutSec = 14L)
        if (!out.contains("__RELIFE_PS_OK__")) return null
        val res = HashMap<String, Triple<Int, Int, Long>>()
        for (line in out.lines()) {
            if (line.trim() == "__RELIFE_PS_OK__") continue
            val idx1 = line.indexOf(':')
            if (idx1 <= 0) continue
            val idx2 = line.indexOf(':', idx1 + 1)
            if (idx2 <= idx1) continue
            val idx3 = line.indexOf(':', idx2 + 1)
            if (idx3 <= idx2) continue
            val pkg = line.substring(0, idx1).trim()
            val pid = line.substring(idx1 + 1, idx2).trim().toIntOrNull() ?: 0
            val rss = line.substring(idx2 + 1, idx3).trim().toIntOrNull() ?: 0
            val statRaw = line.substring(idx3 + 1)
            val ticks = parseCpuTicksFromStat(statRaw)
            if (pid > 0) {
                res[pkg] = Triple(pid, rss, ticks)
            }
        }
        // Keep lastLiveMemMap warm so UI polling stays zero-cost!
        val memOnly = HashMap<String, Int>()
        res.forEach { (k, v) -> memOnly[k] = v.second }
        lastLiveMemMap = memOnly
        lastLiveMemAtMs = System.currentTimeMillis()
        return res
    }

    fun readBatchProcessStats(pkgs: List<String>): Map<String, Triple<Int, Int, Long>> =
        readBatchProcessStatsChecked(pkgs) ?: emptyMap()

    private fun parseCpuTicksFromStat(raw: String): Long {
        val closeParen = raw.lastIndexOf(')')
        if (closeParen < 0 || closeParen + 2 >= raw.length) return -1L
        val parts = raw.substring(closeParen + 2).trim().split(Regex("\\s+"))
        if (parts.size < 15) return -1L
        val utime = parts[11].toLongOrNull() ?: return -1L
        val stime = parts[12].toLongOrNull() ?: return -1L
        return utime + stime
    }

    fun getSystemReadiness(ctx: Context): Map<String, Any?> {
        val root = isRootAvailable()
        var overlay = if (Build.VERSION.SDK_INT >= 23) Settings.canDrawOverlays(ctx) else true
        var allFiles = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
        if (root && (!overlay || !allFiles)) {
            execRoot(
                "appops set '${ctx.packageName}' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                    "appops set '${ctx.packageName}' MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1; " +
                    "dumpsys deviceidle whitelist +'${ctx.packageName}' >/dev/null 2>&1"
            )
            overlay = if (Build.VERSION.SDK_INT >= 23) Settings.canDrawOverlays(ctx) else true
            allFiles = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
        }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryExempt = if (Build.VERSION.SDK_INT >= 23) pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true else true

        val m = getRealScreenMetrics(ctx)
        val w = max(m.width, m.height)
        val h = min(m.width, m.height)

        val deltaDir = File("/storage/emulated/0/Delta")
        val licenseFile = File("/storage/emulated/0/Delta/Internals/Cache/license")
        val autoexecCount = File("/storage/emulated/0/Delta/Autoexecute").listFiles()?.size ?: 0
        val workspaceCount = File("/storage/emulated/0/Delta/Workspace").listFiles()?.size ?: 0

        return mapOf(
            "root" to root,
            "overlay" to overlay,
            "allFiles" to allFiles,
            "batteryExempt" to batteryExempt,
            "screenW" to w,
            "screenH" to h,
            "densityDpi" to m.densityDpi,
            "deltaExists" to deltaDir.exists(),
            "deltaLicensed" to (licenseFile.exists() && licenseFile.length() > 8L),
            "autoexecCount" to autoexecCount,
            "workspaceCount" to workspaceCount
        )
    }

    data class ScreenMetrics(
        val width: Int,
        val height: Int,
        val density: Float,
        val densityDpi: Int,
        val statusBarH: Int,
        val navBarH: Int,
        val insetLeft: Int = 0,
        val insetRight: Int = 0
    )

    fun getRealScreenMetrics(ctx: Context): ScreenMetrics {
        val dm = ctx.resources.displayMetrics
        val density = dm.density
        var w = dm.widthPixels
        var h = dm.heightPixels
        runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            if (wm != null) {
                val p = android.graphics.Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(p)
                if (p.x > 0 && p.y > 0) {
                    w = p.x
                    h = p.y
                }
            }
        }
        val liveW = max(360, w)
        val liveH = max(360, h)
        val isLandscape = liveW >= liveH

        val statusBarH = runCatching {
            val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) ctx.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0).let { if (it > 0) it else max(18, (24f * density).roundToInt()) }

        val navBarH = runCatching {
            val showId = ctx.resources.getIdentifier("config_showNavigationBar", "bool", "android")
            if (showId > 0 && !ctx.resources.getBoolean(showId)) return@runCatching 0
            val name = if (isLandscape) "navigation_bar_height_landscape" else "navigation_bar_height"
            var id = ctx.resources.getIdentifier(name, "dimen", "android")
            if (id <= 0 && isLandscape) {
                id = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            }
            if (id > 0) ctx.resources.getDimensionPixelSize(id) else (48f * density).roundToInt()
        }.getOrDefault((48f * density).roundToInt()).coerceIn(0, liveH / 5)

        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = runCatching {
                val wm = ctx.getSystemService(android.view.WindowManager::class.java) ?: return@runCatching null
                val display = wm.maximumWindowMetrics
                if (display.bounds.width() != liveW || display.bounds.height() != liveH) return@runCatching null
                val bars = display.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
                )
                ScreenMetrics(liveW, liveH, density, dm.densityDpi, bars.top.coerceIn(0, liveH / 6),
                    bars.bottom.coerceIn(0, liveH / 5), bars.left.coerceIn(0, liveW / 8), bars.right.coerceIn(0, liveW / 8))
            }.getOrNull()
            if (metrics != null) return metrics
        }
        return ScreenMetrics(liveW, liveH, density, dm.densityDpi, statusBarH, navBarH)
    }

    fun computeSlotBounds(m: ScreenMetrics, slotIndex: Int, totalSlots: Int, columns: Int = 0): Rect {
        val density = CloneGrid.layoutDensity(m.width, m.height, m.density)
        val margin = max(4, (4f * density).roundToInt())
        val top = m.statusBarH + margin
        val bottom = m.height - m.navBarH - max(4, (6f * density).roundToInt())
        val tile = if (columns > 0) {
            CloneGrid.arrange(m.insetLeft + margin, top, m.width - m.insetRight - margin, bottom, density, slotIndex, totalSlots, columns)
        } else {
            CloneGrid.tile(m.height >= m.width, m.insetLeft + margin, top, m.width - m.insetRight - margin, bottom, density, slotIndex, totalSlots)
        }
        return Rect(tile.left, tile.top, tile.right, tile.bottom)
    }

    fun writeCloneFloatingBounds(pkg: String, r: Rect, screenW: Int, screenH: Int, index: Int, count: Int) {
        if (!isRootAvailable()) return
        val prefFile = "/data/data/$pkg/shared_prefs/${pkg}_preferences.xml"
        val sizeLines = if (screenW > 0 && screenH > 0) {
            """
              printf '    <int name="relife_tile_index" value="$index" />\n'
              printf '    <int name="relife_tile_count" value="$count" />\n'
              printf '    <int name="app_cloner_window_screen_w" value="$screenW" />\n'
              printf '    <int name="app_cloner_window_screen_h" value="$screenH" />\n'
            """.trimIndent()
        } else ""
        val sh = """
            pref='$prefFile'
            tmp="${'$'}pref.tmp"
            mkdir -p "/data/data/$pkg/shared_prefs"
            {
              printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n'
              if [ -f "${'$'}pref" ]; then
                grep -vE '<\?xml|<map|</map>|name="(app_cloner_(current|original)_window|free_form_window)_(left|top|right|bottom)"|name="app_cloner_window_screen_(w|h)"|name="relife_tile_(index|count)"' "${'$'}pref" 2>/dev/null
              fi
              printf '    <int name="app_cloner_current_window_left" value="${r.left}" />\n'
              printf '    <int name="app_cloner_current_window_top" value="${r.top}" />\n'
              printf '    <int name="app_cloner_current_window_right" value="${r.right}" />\n'
              printf '    <int name="app_cloner_current_window_bottom" value="${r.bottom}" />\n'
              printf '    <int name="app_cloner_original_window_left" value="${r.left}" />\n'
              printf '    <int name="app_cloner_original_window_top" value="${r.top}" />\n'
              printf '    <int name="app_cloner_original_window_right" value="${r.right}" />\n'
              printf '    <int name="app_cloner_original_window_bottom" value="${r.bottom}" />\n'
              printf '    <int name="free_form_window_left" value="${r.left}" />\n'
              printf '    <int name="free_form_window_top" value="${r.top}" />\n'
              printf '    <int name="free_form_window_right" value="${r.right}" />\n'
              printf '    <int name="free_form_window_bottom" value="${r.bottom}" />\n'
$sizeLines
              printf '</map>\n'
            } > "${'$'}tmp" && mv "${'$'}tmp" "${'$'}pref"
            uid=${'$'}(stat -c '%u:%g' "/data/data/$pkg" 2>/dev/null)
            [ -n "${'$'}uid" ] && chown ${'$'}uid "/data/data/$pkg/shared_prefs" "${'$'}pref" 2>/dev/null
            chmod 660 "${'$'}pref" 2>/dev/null
            restorecon "${'$'}pref" 2>/dev/null
        """.trimIndent()
        execRoot(sh)
    }

    fun applyGridPresetAndArrange(ctx: Context, pkgs: List<String>, preset: String): Int {
        // Floating presets force-stop tasks before repositioning. Live sessions keep
        // their own displays and must never be rearranged through this path.
        if (pkgs.isEmpty() || LiveDashboard.enabled()) return 0
        // Flutter supplies the installed slot order. Package suffixes are not sequential.
        val sorted = pkgs.distinct()
        val m = getRealScreenMetrics(ctx)
        val columns = when (preset) {
            "2x2" -> 2
            "3x2" -> 3
            else -> 1
        }
        val total = max(sorted.size, when (preset) {
            "1x2" -> 2
            "2x2" -> 4
            "3x2" -> 6
            else -> 1
        })
        var applied = 0
        sorted.forEachIndexed { idx, pkg ->
            if (LiveDashboard.enabled()) return applied
            if (LiveDashboard.hosting(pkg)) return@forEachIndexed
            val rect = computeSlotBounds(m, idx, total, columns)
            if (isRootAvailable()) {
                execRoot("am force-stop '$pkg' >/dev/null 2>&1")
                writeCloneFloatingBounds(pkg, rect, m.width, m.height, idx, sorted.size)
                execRoot("appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1")
                launchPackage(ctx, pkg)
                applied++
            }
        }
        if (applied > 0 && deltaPackages(ctx).isNotEmpty()) DeltaCloneStorage.checkAfterLaunch(ctx)
        return applied
    }

    fun launchPackage(ctx: Context, pkg: String, preferLive: Boolean = true): Boolean {
        if (preferLive) LiveDashboard.launch(ctx, pkg, "")?.let { return it }
        if (isRootAvailable()) {
            execRoot("appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; monkey -p '$pkg' -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
            return true
        }
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        return true
    }

    fun stopPackage(pkg: String): Boolean {
        if (!isRootAvailable()) return false
        execRoot("am force-stop '$pkg'")
        return true
    }

    fun clearPackageCache(pkg: String): Boolean {
        if (!isRootAvailable()) return false
        execRoot("rm -rf '/data/data/$pkg/cache/'* '/data/data/$pkg/code_cache/'* 2>/dev/null")
        return true
    }

    fun uninstallPackage(ctx: Context, pkg: String): Boolean {
        if (isRootAvailable()) {
            val res = execRoot("pm uninstall '$pkg' 2>&1")
            if (res.contains("Success", ignoreCase = true)) return true
        }
        return runCatching {
            val i = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            true
        }.getOrDefault(false)
    }

    /**
     * Checks `dumpsys window windows` in a single root call to find which clone packages
     * actually have a visible/on-screen Activity window right now (vs sitting closed/hidden in Recents).
     * Returns `null` if dumpsys output is unavailable/unparseable so callers fail-open safely.
     */
    fun readVisibleClonePackages(pkgs: List<String>): Set<String>? {
        if (!isRootAvailable() || pkgs.isEmpty()) return null
        val out = execRoot("dumpsys window windows 2>/dev/null", timeoutSec = 8L)
        if (out.isBlank() || (!out.contains("Window #") && !out.contains("Window{"))) {
            return null
        }

        val targetSet = pkgs.toSet()
        val visible = mutableSetOf<String>()
        val headerRegex = Regex("""Window\{[^}]+\s([a-zA-Z0-9._]+)/""")
        val chunks = out.split(Regex("(?=\\s*Window #\\d+\\s+Window\\{)"))

        for (chunk in chunks) {
            val firstLine = chunk.lineSequence().firstOrNull() ?: continue
            val pkg = headerRegex.find(firstLine)?.groupValues?.get(1) ?: continue
            if (pkg !in targetSet) continue

            // Ignore invisible / hidden / non-application helper windows
            if (chunk.contains("ty=APPLICATION_OVERLAY") || chunk.contains("ty=TOAST")) continue
            val isExplicitlyHidden =
                chunk.contains("mViewVisibility=0x8") ||
                    chunk.contains("mViewVisibility=0x4") ||
                    chunk.contains("mHidden=true")
            if (isExplicitlyHidden) continue

            val hasLiveSurface =
                chunk.contains("mHasSurface=true") ||
                    chunk.contains("isOnScreen=true") ||
                    chunk.contains("isVisible=true") ||
                    (chunk.contains("mViewVisibility=0x0") && chunk.contains("ty=BASE_APPLICATION"))
            if (hasLiveSurface) {
                visible.add(pkg)
            }
        }
        // Fallback for Android 12–15 / Redfinger / VSPhone custom ROMs using `visible-apps`
        if (visible.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val visOut = execRoot("dumpsys window visible-apps 2>/dev/null", timeoutSec = 5L)
            if (visOut.isNotBlank()) {
                for (pkg in targetSet) {
                    if (visOut.contains("$pkg/")) visible.add(pkg)
                }
            }
        }
        return visible
    }

    private fun readLiveMemoryMb(pkgs: List<String>): Map<String, Int> {
        val cmd = pkgs.joinToString("; ") { p ->
            "for pid in \$(pidof '$p' 2>/dev/null); do " +
                "rss=0; while read -r k v _; do [ \"\$k\" = 'VmRSS:' ] && { rss=\$((v / 1024)); break; }; done < \"/proc/\$pid/status\" 2>/dev/null; " +
                "echo '$p':\"\$rss\"; done"
        }
        val out = execRoot(cmd)
        val res = HashMap<String, Int>()
        for (line in out.lines()) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            val p = line.substring(0, i).trim()
            val mb = line.substring(i + 1).trim().toIntOrNull() ?: 0
            if (mb > (res[p] ?: -1)) res[p] = mb
        }
        return res
    }

    private fun readSavedFloatingBoundsMap(pkgs: List<String>): Map<String, Rect> {
        val out = HashMap<String, Rect>()
        for (pkg in pkgs) {
            val xml = execRoot("cat '/data/data/$pkg/shared_prefs/${pkg}_preferences.xml' 2>/dev/null")
            if (xml.isBlank()) continue
            fun readInt(k: String): Int? = Regex("""name="$k"\s+value="(-?\d+)"""").find(xml)?.groupValues?.get(1)?.toIntOrNull()
            val l = readInt("app_cloner_current_window_left") ?: continue
            val t = readInt("app_cloner_current_window_top") ?: continue
            val r = readInt("app_cloner_current_window_right") ?: continue
            val b = readInt("app_cloner_current_window_bottom") ?: continue
            if ((r - l) >= 120 && (b - t) >= 100) out[pkg] = Rect(l, t, r, b)
        }
        return out
    }

    fun playingOnPhone(ctx: Context): Boolean {
        val focus = execRoot(
            "dumpsys window displays 2>/dev/null | grep -E 'Display: mDisplayId=|mCurrentFocus=.*com[.]roblox[.]'",
            timeoutSec = 3L
        )
        val pkg = FullscreenGame.phonePackage(focus) ?: return false
        if (pkg == ctx.packageName) return false
        return pkg == "com.roblox.client" || listInstalledClones(ctx, forStatus = true).any { it["pkg"] == pkg }
    }

    fun hasDeltaMarker(ai: android.content.pm.ApplicationInfo): Boolean =
        RobloxEdition.hasDeltaMarker(File(ai.sourceDir)) ||
            ai.splitSourceDirs.orEmpty().any { RobloxEdition.hasDeltaMarker(File(it)) }

    @Volatile private var baseEdition: Pair<String, Boolean>? = null

    fun hasDeltaBase(ctx: Context): Boolean = runCatching {
        val info = ctx.packageManager.getPackageInfo("com.roblox.client", 0)
        val ai = info.applicationInfo ?: return false
        val key = "${ai.sourceDir}:${info.lastUpdateTime}"
        baseEdition?.takeIf { it.first == key }?.second ?: hasDeltaMarker(ai).also { baseEdition = key to it }
    }.getOrDefault(false)

    fun deltaPackages(ctx: Context): List<String> = listInstalledClones(ctx)
        .filter { it["isDelta"] == true }.map { it["pkg"].toString() }

    private fun detectAppClonerInsideApk(apk: File): Boolean {
        if (!apk.exists() || apk.length() < 1024L) return false
        return runCatching {
            ZipFile(apk).use { z ->
                z.getEntry("cloneSettings.json") != null
            }
        }.getOrDefault(false)
    }

    private fun guessSlotNumber(pkg: String): Int {
        val suffix = pkg.removePrefix("com.roblox.")
        val presets = mapOf("clienv" to 1, "clienw" to 2, "clienx" to 3, "clieny" to 4, "clienz" to 5, "clienu" to 6)
        presets[suffix]?.let { return it }
        val num = Regex("""(\d+)$""").find(suffix)?.groupValues?.get(1)?.toIntOrNull()
        return num ?: 1
    }

    private fun drawableToBase64(d: Drawable?): String? {
        if (d == null) return null
        return runCatching {
            val bmp = if (d is BitmapDrawable && d.bitmap != null) {
                Bitmap.createScaledBitmap(d.bitmap, 96, 96, true)
            } else {
                val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                d.setBounds(0, 0, 96, 96)
                d.draw(c)
                b
            }
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, bos)
            bmp.recycle()
            Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }
}
