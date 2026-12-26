package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks whether a newer Delta / Roblox APK update is available either:
 * 1) Already downloaded locally in `/storage/emulated/0/Download` (`Delta-*.apk`), OR
 * 2) Published online (checks Google Play Roblox Android version, deltaexploits.gg, & WEAO status),
 * and compares it cleanly against installed clones (`com.roblox.clien*`) & base Roblox (`com.roblox.client`).
 */
object DeltaUpdateDetector {
    private const val PREF_NAME = "delta_cloner_updates"
    private const val KEY_SEEN_REMOTE_VER = "seen_remote_ver"

    fun recordSeenOnlineVersion(ctx: Context, version: String) {
        val clean = version.trim()
        if (clean.isEmpty()) return
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SEEN_REMOTE_VER, clean).apply()
    }

    fun checkForUpdates(ctx: Context, checkRemote: Boolean = true): Map<String, Any?> {
        val pm = ctx.packageManager
        val clones = RobloxInspector.listInstalledClones(ctx).filter { it["isDelta"] == true && it["isClonedByUs"] == true }
        val installedBasePkg = if (RobloxInspector.hasDeltaBase(ctx)) {
            runCatching { pm.getPackageInfo("com.roblox.client", 0) }.getOrNull()
        } else null
        val baseVer = installedBasePkg?.versionName.orEmpty()

        val cloneVersions = clones.mapNotNull { it["versionName"]?.toString()?.takeIf { v -> v.isNotBlank() } }
        val lowestCloneVer = cloneVersions.minWithOrNull { a, b -> compareVersions(a, b) } ?: ""
        val highestCloneVer = cloneVersions.maxWithOrNull { a, b -> compareVersions(a, b) } ?: ""
        val currentInstalledVer = lowestCloneVer.ifBlank { baseVer }

        // Check local downloaded Delta APKs in storage + app external files
        val localApks = RobloxInspector.scanApkFilesOnStorage(ctx).toMutableList()
        val appDlDir = File(ctx.filesDir, "delta_downloads")
        if (appDlDir.exists()) {
            appDlDir.listFiles()?.filter { it.isFile && it.name.lowercase().endsWith(".apk") }?.forEach { f ->
                localApks.add(
                    mapOf(
                        "name" to f.name,
                        "path" to f.absolutePath,
                        "sizeMb" to (f.length() / (1024.0 * 1024.0)),
                        "isDelta" to runCatching { RobloxEdition.hasDeltaMarker(f) }.getOrDefault(false)
                    )
                )
            }
        }

        var bestLocalApkPath = ""
        var bestLocalApkName = ""
        var bestLocalVer = ""

        for (apkMap in localApks) {
            if (apkMap["isDelta"] != true) continue
            val path = apkMap["path"]?.toString() ?: continue
            val name = apkMap["name"]?.toString() ?: File(path).name
            val f = File(path)
            if (!f.exists() || f.length() < 10L * 1024L * 1024L) continue
            val pi = runCatching { pm.getPackageArchiveInfo(path, 0) }.getOrNull()
            if (pi?.packageName != "com.roblox.client") continue
            val vName = pi?.versionName?.takeIf { it.isNotBlank() }
                ?: Regex("""(\d+\.\d+\.\d+)""").find(name)?.groupValues?.get(1)
                ?: ""
            if (vName.isNotBlank() && (bestLocalVer.isBlank() || compareVersions(vName, bestLocalVer) > 0)) {
                bestLocalVer = vName
                bestLocalApkPath = path
                bestLocalApkName = name
            }
        }

        // Check configured Google Drive / Direct APK Link first!
        val sourceUrl = DeltaDriveDownloader.getSavedSourceUrl(ctx)
        var driveVer = ""
        var driveFileName = ""
        var driveSize = -1L
        var driveEtag = ""
        var driveFileId = ""
        var driveError = ""
        var driveUpdateAvailable = false

        if (checkRemote && sourceUrl.isNotBlank()) {
            val probe = DeltaDriveDownloader.probeSource(sourceUrl)
            if (probe.ok) {
                driveVer = probe.version
                driveFileName = probe.fileName
                driveSize = probe.contentLength
                driveEtag = probe.etag
                driveFileId = probe.fileId
                val lastMeta = DeltaDriveDownloader.getLastDownloadedMeta(ctx)
                val lastFileId = lastMeta["fileId"]?.toString().orEmpty()
                val lastName = lastMeta["name"]?.toString().orEmpty()
                val lastVer = lastMeta["version"]?.toString().orEmpty()
                val lastSize = (lastMeta["size"] as? Long) ?: -1L
                val lastEtag = lastMeta["etag"]?.toString().orEmpty()

                val refVer = listOf(bestLocalVer, currentInstalledVer, lastVer)
                    .filter { it.isNotBlank() }
                    .maxWithOrNull { a, b -> compareVersions(a, b) }
                    .orEmpty()

                val installedIsAlreadyLatest = driveVer.isNotBlank() &&
                    currentInstalledVer.isNotBlank() &&
                    compareVersions(driveVer, currentInstalledVer) <= 0

                val newerByVersion = driveVer.isNotBlank() && (refVer.isBlank() || compareVersions(driveVer, refVer) > 0)
                val neverDownloadedYet = bestLocalApkPath.isBlank() && clones.isEmpty()

                // Strictly compare versions when both installed clones and Drive APK have version names!
                // Never trigger false "update available" from ETag/fileId/filename drift after app updates.
                driveUpdateAvailable = when {
                    installedIsAlreadyLatest -> false
                    newerByVersion -> true
                    neverDownloadedYet -> true
                    driveVer.isBlank() -> (driveFileId.isNotBlank() && lastFileId.isNotBlank() && driveFileId != lastFileId) ||
                        (driveSize > 0L && lastSize > 0L && driveSize != lastSize)
                    else -> false
                }
            } else {
                driveError = probe.error
            }
        }

        // Check remote online Roblox / Delta version cleanly
        var onlineRobloxVer = ""
        var onlineSource = ""
        val cachedRemote = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SEEN_REMOTE_VER, "").orEmpty()

        if (checkRemote) {
            val playVer = fetchPlayStoreRobloxVersion()
            val weaoVer = fetchWeaoVersions()
            val candidates = listOf(
                driveVer to "Google Drive",
                playVer to "Roblox Official",
                weaoVer to "WEAO Tracker",
                cachedRemote to "Cached"
            ).filter { it.first.isNotBlank() }

            val best = candidates.maxWithOrNull { a, b -> compareVersions(a.first, b.first) }
            if (best != null) {
                onlineRobloxVer = best.first
                onlineSource = best.second
                recordSeenOnlineVersion(ctx, onlineRobloxVer)
            }
        } else {
            onlineRobloxVer = cachedRemote
            onlineSource = if (cachedRemote.isNotBlank()) "Cached" else ""
        }

        val localUpdateReady = clones.isNotEmpty() && bestLocalVer.isNotBlank() &&
            lowestCloneVer.isNotBlank() && compareVersions(bestLocalVer, lowestCloneVer) > 0

        val referenceVer = listOf(bestLocalVer, currentInstalledVer)
            .filter { it.isNotBlank() }
            .maxWithOrNull { a, b -> compareVersions(a, b) } ?: ""

        val onlineUpdateAvailable = driveUpdateAvailable || (
            onlineRobloxVer.isNotBlank() &&
                (referenceVer.isBlank() || compareVersions(onlineRobloxVer, referenceVer) > 0)
            )

        val outdatedClonePkgs = if (bestLocalVer.isNotBlank()) {
            clones.filter {
                val cv = it["versionName"]?.toString().orEmpty()
                cv.isBlank() || compareVersions(bestLocalVer, cv) > 0
            }.map { it["pkg"].toString() }
        } else {
            emptyList()
        }

        return mapOf(
            "installedBaseVer" to baseVer,
            "lowestCloneVer" to lowestCloneVer,
            "highestCloneVer" to highestCloneVer,
            "bestLocalApkPath" to bestLocalApkPath,
            "bestLocalApkName" to bestLocalApkName,
            "bestLocalVer" to bestLocalVer,
            "onlineVer" to onlineRobloxVer,
            "onlineSource" to onlineSource,
            "localUpdateReady" to localUpdateReady,
            "onlineUpdateAvailable" to onlineUpdateAvailable,
            "outdatedClonePkgs" to outdatedClonePkgs,
            "cloneCount" to clones.size,
            "sourceUrl" to sourceUrl,
            "driveFileName" to driveFileName,
            "driveVer" to driveVer,
            "driveUpdateAvailable" to driveUpdateAvailable,
            "driveError" to driveError
        )
    }

    fun compareVersions(a: String, b: String): Int {
        val pa = Regex("""\d+""").findAll(a).mapNotNull { it.value.toLongOrNull() }.toList()
        val pb = Regex("""\d+""").findAll(b).mapNotNull { it.value.toLongOrNull() }.toList()
        if (pa.isEmpty() && pb.isEmpty()) return 0
        if (pa.isEmpty()) return -1
        if (pb.isEmpty()) return 1
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0L }
            val vb = pb.getOrElse(i) { 0L }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun fetchPlayStoreRobloxVersion(): String {
        return runCatching {
            val html = httpGet("https://play.google.com/store/apps/details?id=com.roblox.client&hl=en&gl=US", "Mozilla/5.0")
            Regex("""\b(2\.\d{3,4}\.\d{3,4})\b""").findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .maxWithOrNull { a, b -> compareVersions(a, b) }
                .orEmpty()
        }.getOrDefault("")
    }

    private fun fetchWeaoVersions(): String {
        return runCatching {
            val rawCur = httpGet("https://weao.gg/api/versions/current", "WEAO-3PService")
            val androidCur = runCatching { JSONObject(rawCur).optString("Android", "") }.getOrDefault("")
            val rawDelta = httpGet("https://weao.gg/api/status/exploits/delta", "WEAO-3PService")
            val deltaVer = runCatching { JSONObject(rawDelta).optString("version", "") }.getOrDefault("")
            listOf(androidCur, deltaVer).filter { it.isNotBlank() }.maxWithOrNull { a, b -> compareVersions(a, b) }.orEmpty()
        }.getOrDefault("")
    }

    private fun fetchDeltaSiteVersion(): String {
        return runCatching {
            val html = httpGet("https://deltaexploits.gg/delta-executor-android", "Mozilla/5.0")
            val vn = httpGet("https://gloopup.net/Delta/android_vn/", "Mozilla/5.0")
            Regex("""\b(2\.\d{3,4}\.\d{3,4})\b""").findAll("$html\n$vn")
                .map { it.groupValues[1] }
                .distinct()
                .maxWithOrNull { a, b -> compareVersions(a, b) }
                .orEmpty()
        }.getOrDefault("")
    }

    private fun httpGet(url: String, ua: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Accept", "*/*")
        }
        return try {
            if (c.responseCode in 200..299) {
                c.inputStream.bufferedReader().use { it.readText() }
            } else ""
        } finally {
            c.disconnect()
        }
    }
}
