package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Resolves and automatically downloads Delta / Roblox APKs from:
 * - Google Drive public folders (`https://drive.google.com/drive/folders/...`) -> auto-picks newest `.apk`!
 * - Google Drive single file links (`https://drive.google.com/file/d/...` / `open?id=...`) -> handles >100MB virus-scan confirm form!
 * - Direct HTTPS `.apk` links (CDN / GitHub Releases / custom host).
 */
object DeltaDriveDownloader {
    private const val PREFS = "delta_cloner_source"
    private const val KEY_SOURCE_URL = "source_url"
    private const val KEY_WEBSITE_DEFAULT_URL = "website_default_url"
    private const val KEY_LAST_FILE_ID = "last_dl_file_id"
    private const val KEY_LAST_NAME = "last_dl_name"
    private const val KEY_LAST_VER = "last_dl_ver"
    private const val KEY_LAST_LEN = "last_dl_len"
    private const val KEY_LAST_ETAG = "last_dl_etag"

    data class RemoteApkProbe(
        val ok: Boolean,
        val sourceKind: String, // "drive_folder" | "drive_file" | "direct" | "none"
        val fileId: String = "",
        val fileName: String = "",
        val version: String = "",
        val contentLength: Long = -1L,
        val etag: String = "",
        val downloadUrl: String = "",
        val error: String = ""
    )

    data class DownloadResult(
        val ok: Boolean,
        val apkPath: String = "",
        val fileName: String = "",
        val version: String = "",
        val message: String = ""
    )

    fun getSavedSourceUrl(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var custom = prefs.getString(KEY_SOURCE_URL, "")?.trim().orEmpty()
        if (custom.isBlank()) {
            val restored = LicenseManager.readVaultValue("customDriveUrl")
            if (restored.isNotBlank()) {
                custom = restored
                prefs.edit().putString(KEY_SOURCE_URL, restored).apply()
            }
        }
        if (custom.isNotBlank()) return custom

        val webDefault = prefs.getString(KEY_WEBSITE_DEFAULT_URL, "")?.trim().orEmpty()
        if (webDefault.isNotBlank()) return webDefault
        return LicenseManager.readVaultValue("websiteDriveUrl")
    }

    fun setSavedSourceUrl(ctx: Context, url: String) {
        val clean = url.trim()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SOURCE_URL, clean).apply()
        LicenseManager.writeVaultField("customDriveUrl", clean)
    }

    fun setWebsiteDefaultUrl(ctx: Context, url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_WEBSITE_DEFAULT_URL, clean).apply()
        LicenseManager.writeVaultField("websiteDriveUrl", clean)
    }

    fun getLastDownloadedMeta(ctx: Context): Map<String, Any?> {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return mapOf(
            "fileId" to p.getString(KEY_LAST_FILE_ID, "").orEmpty(),
            "name" to p.getString(KEY_LAST_NAME, "").orEmpty(),
            "version" to p.getString(KEY_LAST_VER, "").orEmpty(),
            "size" to p.getLong(KEY_LAST_LEN, -1L),
            "etag" to p.getString(KEY_LAST_ETAG, "").orEmpty()
        )
    }

    private fun saveDownloadedMeta(ctx: Context, fileId: String, name: String, ver: String, size: Long, etag: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_FILE_ID, fileId)
            .putString(KEY_LAST_NAME, name)
            .putString(KEY_LAST_VER, ver)
            .putLong(KEY_LAST_LEN, size)
            .putString(KEY_LAST_ETAG, etag)
            .apply()
    }

    fun probeSource(rawUrl: String): RemoteApkProbe {
        val url = rawUrl.trim()
        if (url.isEmpty()) {
            return RemoteApkProbe(ok = false, sourceKind = "none", error = "No download link configured")
        }

        val folderId = extractDriveFolderId(url)
        if (folderId != null) {
            return probeDriveFolder(folderId)
        }

        val fileId = extractDriveFileId(url)
        if (fileId != null) {
            return probeDriveFile(fileId)
        }

        return probeDirectUrl(url)
    }

    fun downloadLatestApk(
        ctx: Context,
        rawUrl: String,
        onProgress: (percent: Int, detail: String) -> Unit
    ): DownloadResult {
        return downloadLatestApkInternal(ctx, rawUrl, allowPublicMove = true, onProgress = onProgress)
    }

    /**
     * Self-update helper: always downloads into app-private storage (`filesDir/relife_updates`)
     * so `ZipFile` and `PackageManager.getPackageArchiveInfo` never fail under scoped storage
     * (e.g. Seaphone / Redfinger / Android 11+ FUSE mounts).
     */
    fun downloadApkPrivate(
        ctx: Context,
        rawUrl: String,
        onProgress: (percent: Int, detail: String) -> Unit
    ): DownloadResult {
        return downloadLatestApkInternal(ctx, rawUrl, allowPublicMove = false, onProgress = onProgress)
    }

    private fun downloadLatestApkInternal(
        ctx: Context,
        rawUrl: String,
        allowPublicMove: Boolean,
        onProgress: (percent: Int, detail: String) -> Unit
    ): DownloadResult {
        return try {
            val url = rawUrl.trim()
            if (url.isEmpty()) {
                return DownloadResult(ok = false, message = "Set your Google Drive link first.")
            }

            onProgress(3, "Checking Drive / update link...")
            // MediaFire links and signed URLs can reject HEAD or expire between requests.
            val probe = if (!allowPublicMove && extractDriveFileId(url) == null && extractDriveFolderId(url) == null) {
                require(URL(url).protocol == "https") { "ReLife updates require HTTPS." }
                RemoteApkProbe(ok = true, sourceKind = "direct", fileName = "ReLife.apk", downloadUrl = url)
            } else probeSource(url)
            if (!probe.ok || probe.downloadUrl.isBlank()) {
                return DownloadResult(ok = false, message = probe.error.ifBlank { "Could not resolve APK from link." })
            }

            val dlName = (probe.fileName.takeIf { it.isNotBlank() } ?: "Delta-Latest.apk").let {
                if (it.lowercase().endsWith(".apk")) it else "$it.apk"
            }

            val targetDir = if (allowPublicMove) {
                // Always download into app-private storage first so cloning & ZipFile never hit
                // Android 11+ scoped-storage / Seaphone FUSE `Permission denied` errors!
                File(ctx.filesDir, "delta_downloads").apply { mkdirs() }
            } else {
                File(ctx.filesDir, "relife_updates").apply { mkdirs() }
            }
            val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            val cookies = LinkedHashMap<String, String>()
            var activeConn = openFollowingRedirects(probe.downloadUrl, ua, cookies)

            // If Google Drive served the virus-scan confirmation HTML instead of the binary APK, parse & follow the confirm form!
            val cType = activeConn.contentType.orEmpty().lowercase()
            if (probe.sourceKind.startsWith("drive") && (cType.contains("text/html") || cType.contains("text/plain"))) {
                val html = activeConn.inputStream.bufferedReader().use { it.readText() }
                activeConn.disconnect()
                val confirmUrl = extractDriveConfirmDownloadUrl(html, probe.fileId)
                    ?: throw IllegalStateException("Google Drive permission denied or file is not shared ('Anyone with the link').")
                onProgress(6, "Bypassing Drive large-file scan prompt...")
                activeConn = openFollowingRedirects(confirmUrl, ua, cookies)
            }

            if (!allowPublicMove && ReLifeUpdate.isMediaFire(activeConn.url) &&
                activeConn.contentType.orEmpty().contains("text/html", ignoreCase = true)) {
                val page = try {
                    activeConn.inputStream.bufferedReader().use { reader ->
                        val buffer = CharArray(8192)
                        val html = StringBuilder()
                        while (html.length < 1024 * 1024) {
                            val read = reader.read(buffer)
                            if (read < 0) break
                            html.append(buffer, 0, read)
                        }
                        html.toString()
                    }
                } finally {
                    activeConn.disconnect()
                }
                val direct = ReLifeUpdate.downloadLink(page)
                    ?: throw IllegalStateException("No public APK download button on the MediaFire page.")
                onProgress(6, "Downloading ReLife from MediaFire...")
                activeConn = openFollowingRedirects(direct, ua, cookies)
            }

            val code = activeConn.responseCode
            if (code !in 200..299) {
                activeConn.disconnect()
                throw IllegalStateException("Download failed (HTTP $code). Make sure Drive link is shared publicly.")
            }

            val hdrName = extractFileNameFromHeader(activeConn.getHeaderField("Content-Disposition"))
            val resolvedName = if (!allowPublicMove) "ReLife.apk" else hdrName?.takeIf { it.lowercase().endsWith(".apk") } ?: dlName
            val totalLen = activeConn.contentLengthLong.takeIf { it > 0L } ?: probe.contentLength
            val etag = activeConn.getHeaderField("ETag")?.trim().orEmpty().ifBlank { probe.etag }

            val hdrOutFile = File(targetDir, resolvedName)
            // Use a unique temp file per download attempt so overlapping polls/taps can NEVER clobber each other's .part file!
            val uniqueTag = "${System.currentTimeMillis()}_${java.lang.Thread.currentThread().id}"
            val hdrPartFile = File(targetDir, "$resolvedName.$uniqueTag.part")
            if (hdrPartFile.exists()) hdrPartFile.delete()

            var downloaded = 0L
            try {
                activeConn.inputStream.use { inp ->
                    FileOutputStream(hdrPartFile).use { out ->
                        val buf = ByteArray(65536)
                        var checkedMagic = false
                        var lastUiMs = 0L
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            if (!checkedMagic) {
                                checkedMagic = true
                                // Every valid APK is a ZIP archive starting with 'PK\x03\x04'
                                if (r < 4 || buf[0] != 0x50.toByte() || buf[1] != 0x4B.toByte()) {
                                    throw IllegalStateException("Link returned a webpage instead of an APK. Check Drive sharing ('Anyone with the link').")
                                }
                            }
                            out.write(buf, 0, r)
                            downloaded += r
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 200L) {
                                lastUiMs = now
                                val mbDown = downloaded / (1024 * 1024)
                                val mbTot = if (totalLen > 0L) totalLen / (1024 * 1024) else 0L
                                val pct = if (totalLen > 0L) (8 + ((downloaded * 90L) / totalLen).toInt()).coerceIn(8, 98) else 50
                                val msg = if (mbTot > 0L) {
                                    "Downloading $resolvedName... $mbDown / $mbTot MB"
                                } else {
                                    "Downloading $resolvedName... $mbDown MB"
                                }
                                onProgress(pct, msg)
                            }
                        }
                        out.flush()
                        runCatching { out.fd.sync() }
                    }
                }
            } catch (t: Throwable) {
                hdrPartFile.delete()
                throw t
            }
            activeConn.disconnect()

            val diskSize = if (hdrPartFile.exists()) hdrPartFile.length() else -1L
            if (diskSize < 5L * 1024L * 1024L || (!allowPublicMove && totalLen > 0 && diskSize != totalLen)) {
                hdrPartFile.delete()
                throw IllegalStateException("Downloaded APK is incomplete (stream=$downloaded bytes, disk=$diskSize bytes)")
            }

            hdrOutFile.delete()
            val renamed = hdrPartFile.renameTo(hdrOutFile)
            var outFile = if (renamed) hdrOutFile else hdrPartFile

            // Keep `outFile` in app-private storage so `ApkClonerEngine` always has direct read
            // access on Seaphone / Redfinger / Android 11+ without scoped-storage Permission denied.
            // (If cleanupTempAndSourceApks runs after cloning, it deletes this private copy cleanly.)

            val parsedVer = readApkVersion(ctx, outFile.absolutePath)
                .ifBlank { probe.version }
                .ifBlank { extractVersionFromText(outFile.name) }

            if (allowPublicMove) {
                saveDownloadedMeta(ctx, probe.fileId, outFile.name, parsedVer, outFile.length(), etag)
                if (parsedVer.isNotBlank()) DeltaUpdateDetector.recordSeenOnlineVersion(ctx, parsedVer)
            }

            onProgress(100, "Downloaded ${outFile.name} (v${parsedVer.ifBlank { "?" }})")
            DownloadResult(
                ok = true,
                apkPath = outFile.absolutePath,
                fileName = outFile.name,
                version = parsedVer,
                message = "Downloaded ${outFile.name}"
            )
        } catch (t: Throwable) {
            onProgress(0, t.message ?: "Download failed")
            DownloadResult(ok = false, message = t.message ?: t.javaClass.simpleName)
        }
    }

    fun extractDriveFolderId(url: String): String? {
        Regex("""drive\.google\.com/drive/(?:u/\d+/)?folders/([A-Za-z0-9_-]{12,})""").find(url)?.let {
            return it.groupValues[1]
        }
        return null
    }

    fun extractDriveFileId(url: String): String? {
        Regex("""drive\.google\.com/file/d/([A-Za-z0-9_-]{12,})""").find(url)?.let {
            return it.groupValues[1]
        }
        Regex("""drive\.(?:usercontent\.)?google\.com/(?:uc|download|open)\?[^#]*\bid=([A-Za-z0-9_-]{12,})""").find(url)?.let {
            return it.groupValues[1]
        }
        return null
    }

    private fun probeDriveFolder(folderId: String): RemoteApkProbe {
        return runCatching {
            val embedUrl = "https://drive.google.com/embeddedfolderview?id=$folderId#list"
            val html = httpGetText(embedUrl)
            val entries = mutableListOf<Triple<String, String, String>>() // fileId, name, ver

            // Parse flip-entry rows in Google Drive embedded folder view
            val entryRx = Regex("""id="entry-([A-Za-z0-9_-]{12,})"[\s\S]{0,600}?class="flip-entry-title">([^<]+)<""")
            for (m in entryRx.findAll(html)) {
                val fid = m.groupValues[1]
                val name = unescapeHtml(m.groupValues[2].trim())
                if (name.lowercase().endsWith(".apk")) {
                    entries.add(Triple(fid, name, extractVersionFromText(name)))
                }
            }

            // Fallback: inspect standard Drive folder page if embeddedfolderview returned none
            if (entries.isEmpty()) {
                val fullHtml = httpGetText("https://drive.google.com/drive/folders/$folderId")
                val jsonRx = Regex("""\["([A-Za-z0-9_-]{20,})",\["$folderId"\],"([^"]+\.apk)"""", RegexOption.IGNORE_CASE)
                for (m in jsonRx.findAll(fullHtml)) {
                    val fid = m.groupValues[1]
                    val name = m.groupValues[2].trim()
                    entries.add(Triple(fid, name, extractVersionFromText(name)))
                }
            }

            if (entries.isEmpty()) {
                return RemoteApkProbe(
                    ok = false,
                    sourceKind = "drive_folder",
                    error = "No public .apk file found in Drive folder (ensure folder is 'Anyone with the link')."
                )
            }

            val best = entries.maxWithOrNull { a, b ->
                val cmpVer = DeltaUpdateDetector.compareVersions(a.third, b.third)
                if (cmpVer != 0) cmpVer else a.second.compareTo(b.second, ignoreCase = true)
            }!!

            val dlUrl = "https://drive.usercontent.google.com/download?id=${best.first}&export=download&confirm=t"
            RemoteApkProbe(
                ok = true,
                sourceKind = "drive_folder",
                fileId = best.first,
                fileName = best.second,
                version = best.third,
                downloadUrl = dlUrl
            )
        }.getOrElse {
            RemoteApkProbe(ok = false, sourceKind = "drive_folder", error = "Drive folder read failed: ${it.message}")
        }
    }

    private fun probeDriveFile(fileId: String): RemoteApkProbe {
        return runCatching {
            val dlUrl = "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
            val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
            val cookies = LinkedHashMap<String, String>()
            val c = openFollowingRedirects(dlUrl, ua, cookies, method = "GET")
            val cType = c.contentType.orEmpty().lowercase()
            var fileName = extractFileNameFromHeader(c.getHeaderField("Content-Disposition")).orEmpty()
            var len = c.contentLengthLong
            val etag = c.getHeaderField("ETag")?.trim().orEmpty()

            if (cType.contains("text/html")) {
                val html = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                // Large-file Drive scan page contains exact filename & size!
                if (fileName.isBlank()) {
                    fileName = Regex("""class="uc-name-size"[^>]*>\s*<a[^>]*>([^<]+)</a>""").find(html)?.groupValues?.get(1)?.trim()
                        ?: Regex("""([A-Za-z0-9._-]+\.apk)""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
                        ?: "Delta-Latest.apk"
                }
                val confirmUrl = extractDriveConfirmDownloadUrl(html, fileId) ?: dlUrl
                val ver = extractVersionFromText(fileName)
                return RemoteApkProbe(
                    ok = true,
                    sourceKind = "drive_file",
                    fileId = fileId,
                    fileName = unescapeHtml(fileName),
                    version = ver,
                    contentLength = len,
                    etag = etag,
                    downloadUrl = confirmUrl
                )
            } else {
                c.disconnect()
                if (c.responseCode !in 200..299) {
                    return RemoteApkProbe(ok = false, sourceKind = "drive_file", error = "Drive returned HTTP ${c.responseCode}")
                }
                if (fileName.isBlank()) fileName = "Delta-Latest.apk"
                val ver = extractVersionFromText(fileName)
                return RemoteApkProbe(
                    ok = true,
                    sourceKind = "drive_file",
                    fileId = fileId,
                    fileName = fileName,
                    version = ver,
                    contentLength = len,
                    etag = etag,
                    downloadUrl = dlUrl
                )
            }
        }.getOrElse {
            RemoteApkProbe(ok = false, sourceKind = "drive_file", error = "Drive file check failed: ${it.message}")
        }
    }

    private fun probeDirectUrl(url: String): RemoteApkProbe {
        return runCatching {
            val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
            val cookies = LinkedHashMap<String, String>()
            val c = openFollowingRedirects(url, ua, cookies, method = "HEAD")
            val code = c.responseCode
            val name = extractFileNameFromHeader(c.getHeaderField("Content-Disposition"))
                ?: url.substringAfterLast('/').substringBefore('?').takeIf { it.lowercase().endsWith(".apk") }
                ?: "Delta-Latest.apk"
            val len = c.contentLengthLong
            val etag = c.getHeaderField("ETag")?.trim().orEmpty()
            c.disconnect()
            if (code in 200..399) {
                RemoteApkProbe(
                    ok = true,
                    sourceKind = "direct",
                    fileName = name,
                    version = extractVersionFromText(name),
                    contentLength = len,
                    etag = etag,
                    downloadUrl = url
                )
            } else {
                RemoteApkProbe(ok = false, sourceKind = "direct", error = "URL check returned HTTP $code")
            }
        }.getOrElse {
            RemoteApkProbe(ok = false, sourceKind = "direct", error = "URL check failed: ${it.message}")
        }
    }

    private fun openFollowingRedirects(
        startUrl: String,
        ua: String,
        cookies: MutableMap<String, String>,
        method: String = "GET"
    ): HttpURLConnection {
        var cur = startUrl
        for (i in 0 until 8) {
            val conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                useCaches = false
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 45_000
                setRequestProperty("User-Agent", ua)
                if (cookies.isNotEmpty()) {
                    setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }
            }
            conn.headerFields["Set-Cookie"]?.forEach { sc ->
                val pair = sc.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq > 0) cookies[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location")
                val next = URL(URL(cur), loc)
                if (URL(cur).protocol == "https" && next.protocol != "https") {
                    throw IllegalStateException("Refusing an insecure download redirect.")
                }
                if (!next.host.equals(URL(cur).host, true)) cookies.clear()
                cur = next.toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun extractDriveConfirmDownloadUrl(html: String, fileId: String): String? {
        val formMatch = Regex("""<form[^>]+id="download-form"[^>]+action="([^"]+)"[^>]*>([\s\S]*?)</form>""", RegexOption.IGNORE_CASE).find(html)
        if (formMatch != null) {
            val action = unescapeHtml(formMatch.groupValues[1])
            val body = formMatch.groupValues[2]
            val params = mutableListOf<String>()
            val inputRx = Regex("""<input[^>]+name="([^"]+)"[^>]+value="([^"]*)"[^>]*>""", RegexOption.IGNORE_CASE)
            for (m in inputRx.findAll(body)) {
                val k = URLEncoder.encode(unescapeHtml(m.groupValues[1]), "UTF-8")
                val v = URLEncoder.encode(unescapeHtml(m.groupValues[2]), "UTF-8")
                params.add("$k=$v")
            }
            if (params.isNotEmpty()) {
                val sep = if (action.contains("?")) "&" else "?"
                return "$action$sep${params.joinToString("&")}"
            }
        }
        val confirmMatch = Regex("""confirm=([0-9A-Za-z_-]+)""").find(html)
        if (confirmMatch != null) {
            val uuidMatch = Regex("""uuid=([0-9A-Za-z_-]+)""").find(html)
            val uuidPart = if (uuidMatch != null) "&uuid=${uuidMatch.groupValues[1]}" else ""
            return "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=${confirmMatch.groupValues[1]}$uuidPart"
        }
        return null
    }

    private fun extractFileNameFromHeader(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;\r\n"]+)""").find(cd)?.let {
            return runCatching { URLDecoder.decode(it.groupValues[1].trim(), "UTF-8") }.getOrNull()
        }
        Regex("""filename\s*=\s*"([^"]+)"""").find(cd)?.let { return it.groupValues[1].trim() }
        Regex("""filename\s*=\s*([^;\r\n]+)""").find(cd)?.let { return it.groupValues[1].trim() }
        return null
    }

    private fun extractVersionFromText(text: String): String {
        return Regex("""\b(2\.\d{3,4}\.\d{3,4})\b""").find(text)?.groupValues?.get(1)
            ?: Regex("""\b(\d+\.\d+\.\d+)\b""").find(text)?.groupValues?.get(1)
            ?: ""
    }

    private fun readApkVersion(ctx: Context, path: String): String {
        return runCatching {
            ctx.packageManager.getPackageArchiveInfo(path, 0)?.versionName.orEmpty()
        }.getOrDefault("")
    }

    private fun httpGetText(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
        }
        return try {
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else ""
        } finally {
            c.disconnect()
        }
    }

    private fun unescapeHtml(s: String): String {
        return s.replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }
}
