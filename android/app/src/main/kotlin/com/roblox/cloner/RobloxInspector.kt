package com.roblox.cloner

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

    private val SU_CANDIDATES = listOf(
        "su",
        "/system/xbin/su",
        "/system/bin/su",
        "/sbin/su",
        "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/magisk/su"
    )

    fun isRootAvailable(forceRecheck: Boolean = false): Boolean {
        if (!forceRecheck && rootShellAvailable == true) return true
        for (bin in SU_CANDIDATES) {
            if (bin.startsWith("/") && !File(bin).exists()) continue
            val ok = runCatching {
                val p = ProcessBuilder(bin, "-c", "id").redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText()
                val done = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
                if (!done) p.destroyForcibly()
                done && out.contains("uid=0")
            }.getOrDefault(false)
            if (ok) {
                rootSuBinary = bin
                rootShellAvailable = true
                return true
            }
        }
        rootShellAvailable = false
        return false
    }

    fun execRoot(cmd: String, timeoutSec: Long = 35L): String {
        val bin = if (rootShellAvailable == true) rootSuBinary else {
            if (isRootAvailable()) rootSuBinary else "su"
        }
        return runCatching {
            val p = ProcessBuilder(bin, "-c", cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            val done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            out.trim()
        }.getOrDefault("")
    }

    fun scanInstalledRobloxSources(ctx: Context): List<Map<String, Any?>> {
        val pm = ctx.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(PackageManager.GET_META_DATA) }.getOrDefault(emptyList())
        val out = mutableListOf<Map<String, Any?>>()

        for (pi in pkgs) {
            val pkg = pi.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val ai = pi.applicationInfo ?: continue
            val meta = ai.metaData
            val isClonedByUs = meta?.containsKey("com.robloxcloner.slot_number") == true
            val isRobloxPkg = pkg == "com.roblox.client" || pkg.startsWith("com.roblox.")
            val isSystemApp = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            val hasLauncher = pm.getLaunchIntentForPackage(pkg) != null
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)
            val looksRoblox = isRobloxPkg ||
                label.contains("roblox", ignoreCase = true) ||
                label.contains("rolbox", ignoreCase = true) ||
                label.contains("delta", ignoreCase = true)

            // Exclude non-launchable OS components and already-cloned slots from source picker
            if (isClonedByUs || (isRobloxPkg && pkg != "com.roblox.client")) continue
            if (isSystemApp && !looksRoblox) continue
            if (!hasLauncher && !looksRoblox) continue

            val apkFile = File(ai.sourceDir)
            val isDelta = detectDeltaInsideApk(apkFile)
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
                    "isRoblox" to looksRoblox,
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

    fun scanApkFilesOnStorage(ctx: Context? = null): List<Map<String, Any?>> {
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
                results.add(
                    mapOf(
                        "name" to f.name,
                        "path" to path,
                        "sizeMb" to (f.length() / (1024.0 * 1024.0)),
                        "isDelta" to (nameLo.contains("delta") || detectDeltaInsideApk(f))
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

        val label = runCatching { pi?.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() ?: f.nameWithoutExtension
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
            "isDelta" to detectDeltaInsideApk(f),
            "iconB64" to iconB64
        )
    }

    fun listInstalledClonesWithLiveTelemetry(ctx: Context): List<Map<String, Any?>> {
        val pm = ctx.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(PackageManager.GET_META_DATA) }.getOrDefault(emptyList())
        val installed = mutableListOf<Map<String, Any?>>()
        for (pi in pkgs) {
            val pkg = pi.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val ai = pi.applicationInfo ?: continue
            val meta = ai.metaData
            val isClonedByUs = meta?.containsKey("com.robloxcloner.slot_number") == true
            val isRobloxClone = pkg.startsWith("com.roblox.") && pkg != "com.roblox.client"
            if (!isClonedByUs && !isRobloxClone) continue

            val apkFile = File(ai.sourceDir)
            val isAppCloner = detectAppClonerInsideApk(apkFile)
            val slot = meta?.getInt("com.robloxcloner.slot_number", guessSlotNumber(pkg)) ?: guessSlotNumber(pkg)
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)
            val iconB64 = drawableToBase64(runCatching { ai.loadIcon(pm) }.getOrNull())
            installed.add(
                mapOf(
                    "pkg" to pkg,
                    "label" to label,
                    "versionName" to (pi.versionName ?: ""),
                    "sizeMb" to ((apkFile.length().coerceAtLeast(0L)) / (1024.0 * 1024.0)),
                    "isDelta" to detectDeltaInsideApk(apkFile),
                    "isClonedByUs" to isClonedByUs,
                    "isAppCloner" to isAppCloner,
                    "slotNumber" to slot,
                    "floatingEnabled" to (meta?.getBoolean("com.robloxcloner.floating", isClonedByUs || isAppCloner) ?: false),
                    "iconB64" to iconB64
                )
            )
        }
        val sortedInstalled = installed.sortedBy { (it["slotNumber"] as? Int) ?: 99 }
        val root = isRootAvailable()
        val liveMem = if (root && sortedInstalled.isNotEmpty()) readLiveMemoryMb(sortedInstalled.map { it["pkg"].toString() }) else emptyMap()
        val savedBounds = if (root && sortedInstalled.isNotEmpty()) readSavedFloatingBoundsMap(sortedInstalled.map { it["pkg"].toString() }) else emptyMap()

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

        val dm = ctx.resources.displayMetrics
        val w = max(dm.widthPixels, dm.heightPixels)
        val h = min(dm.widthPixels, dm.heightPixels)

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
            "densityDpi" to dm.densityDpi,
            "deltaExists" to deltaDir.exists(),
            "deltaLicensed" to (licenseFile.exists() && licenseFile.length() > 8L),
            "autoexecCount" to autoexecCount,
            "workspaceCount" to workspaceCount
        )
    }

    fun computeSlotBounds(ctx: Context, slotIndex: Int, totalSlots: Int): Rect {
        val dm = ctx.resources.displayMetrics
        val density = dm.density
        val liveW = max(360, dm.widthPixels)
        val liveH = max(360, dm.heightPixels)
        val headerH = max(28, (38f * density).roundToInt())
        val statusBarH = max(18, (24f * density).roundToInt())
        val minW = max(200, (180f * density).roundToInt())
        val minH = max(150, (130f * density).roundToInt())

        val total = totalSlots.coerceAtLeast(1)
        val idx = slotIndex.coerceAtLeast(0)
        val gap = max(6, (6f * density).roundToInt())
        val topEdge = statusBarH + gap
        val bottomEdge = liveH - max(16, (28f * density).roundToInt())

        if (total <= 1) {
            val w = max(minW, (liveW * 0.78f).roundToInt())
            val h = max(minH, ((bottomEdge - topEdge - headerH) * 0.72f).roundToInt())
            val l = max(gap, (liveW - w) / 2)
            val t = max(topEdge + headerH, (liveH - h) / 2)
            return Rect(l, t, l + w, t + h)
        }

        val isLandscape = liveW >= liveH
        val cols = if (isLandscape) (if (total <= 4) 2 else 3) else (if (total <= 2) 1 else 2)
        val rows = (total + cols - 1) / cols
        val usableH = max(headerH + minH, bottomEdge - topEdge)
        val cellW = max(minW, (liveW - gap * (cols + 1)) / cols)
        val rowTotalH = max(headerH + minH, (usableH - gap * (rows - 1)) / rows)

        val r = (idx / cols) % rows
        val c = idx % cols
        val l = gap + c * (cellW + gap)
        val t = topEdge + r * (rowTotalH + gap) + headerH
        val right = l + cellW
        val bot = max(t + minH, topEdge + r * (rowTotalH + gap) + rowTotalH)
        return Rect(l, t, right, bot)
    }

    fun writeCloneFloatingBounds(pkg: String, r: Rect) {
        if (!isRootAvailable()) return
        val prefFile = "/data/data/$pkg/shared_prefs/${pkg}_preferences.xml"
        val sh = """
            pref='$prefFile'
            tmp="${'$'}pref.tmp"
            mkdir -p "/data/data/$pkg/shared_prefs"
            {
              printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n'
              if [ -f "${'$'}pref" ]; then
                grep -vE '<\?xml|<map|</map>|name="(app_cloner_(current|original)_window|free_form_window)_(left|top|right|bottom)"' "${'$'}pref" 2>/dev/null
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
        if (pkgs.isEmpty()) return 0
        val sorted = pkgs.sorted()
        val total = when (preset) {
            "1x1" -> 1
            "1x2" -> 2
            "2x2" -> 4
            "3x2" -> 6
            else -> sorted.size.coerceAtLeast(1)
        }
        var applied = 0
        sorted.forEachIndexed { idx, pkg ->
            val rect = if (preset == "1x1") {
                computeSlotBounds(ctx, 0, 1)
            } else {
                computeSlotBounds(ctx, idx, total)
            }
            if (isRootAvailable()) {
                execRoot("am force-stop '$pkg' >/dev/null 2>&1")
                writeCloneFloatingBounds(pkg, rect)
                execRoot("appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1")
                launchPackage(ctx, pkg)
                applied++
            }
        }
        return applied
    }

    fun launchPackage(ctx: Context, pkg: String): Boolean {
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

    private fun detectDeltaInsideApk(apk: File): Boolean {
        if (!apk.exists() || apk.length() < 1024L) return false
        return runCatching {
            ZipFile(apk).use { z ->
                z.getEntry("classes4.dex") != null ||
                    z.getEntry("assets/gloop.so") != null ||
                    z.entries().asSequence().any { it.name.contains("delta", ignoreCase = true) || it.name.contains("gloop", ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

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
