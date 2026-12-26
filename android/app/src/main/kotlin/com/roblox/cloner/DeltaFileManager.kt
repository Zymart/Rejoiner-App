package com.roblox.cloner

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Built-in MT Manager / ZArchiver-class Root File Manager for ReLife.
// Supports full Android storage (/data/media/0, /storage/emulated/0, Android/data, Root /)
// plus ReLife Shared Master and per-clone Delta shortcuts.
// Writes under /data/media/ inherit parent dir owner (media_rw / ext_data_rw) + chmod 660/770
// so Android 10 sdcardfs and Android 11-15 FUSE never hit EACCES.
object DeltaFileManager {
    private const val MAX_READ_BYTES = 512 * 1024 // 512 KB text editor cap

    private data class WatchSnap(
        val size: Long,
        val mtime: Long,
        val perms: String,
        val owner: String,
        val seLinux: String
    )

    @Volatile private var watchActive = false
    @Volatile private var watchTargetPkg = ""
    @Volatile private var watchRoots: List<String> = emptyList()
    @Volatile private var watchTrackedCount = 0
    private val watchSnapshot = java.util.concurrent.ConcurrentHashMap<String, WatchSnap>()
    private val watchLogs = java.util.Collections.synchronizedList(mutableListOf<Map<String, Any?>>())
    private var watchExec: java.util.concurrent.ScheduledExecutorService? = null
    private val watchPollBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun nowTimeStamp(): String {
        val cal = java.util.Calendar.getInstance()
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY).toString().padLeftZero()
        val m = cal.get(java.util.Calendar.MINUTE).toString().padLeftZero()
        val s = cal.get(java.util.Calendar.SECOND).toString().padLeftZero()
        return "$h:$m:$s"
    }

    private fun String.padLeftZero(): String = if (length == 1) "0$this" else this

    private fun appendWatchLog(tag: String, message: String, kind: String, path: String? = null) {
        synchronized(watchLogs) {
            watchLogs.add(
                0,
                mapOf(
                    "time" to nowTimeStamp(),
                    "tag" to tag,
                    "kind" to kind,
                    "message" to message,
                    "path" to (path ?: "")
                )
            )
            if (watchLogs.size > 400) {
                watchLogs.subList(400, watchLogs.size).clear()
            }
        }
    }

    private fun masterDir(ctx: Context): File = File(ctx.noBackupFilesDir, "relife_shared_delta").apply {
        File(this, "autoexecute").mkdirs()
        File(this, "workspace").mkdirs()
    }

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun normalizePath(raw: String): String? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        val parts = mutableListOf<String>()
        for (seg in trimmed.split('/')) {
            when {
                seg.isEmpty() || seg == "." -> continue
                seg == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(seg)
            }
        }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    private fun isInsideMaster(ctx: Context, cleanPath: String): Boolean {
        val mPath = masterDir(ctx).canonicalPath.trimEnd('/')
        return cleanPath == mPath || cleanPath.startsWith("$mPath/")
    }

    private fun isDangerousRootDelete(cleanPath: String): Boolean {
        val p = cleanPath.trimEnd('/').ifEmpty { "/" }
        return p in setOf(
            "/", "/system", "/vendor", "/product", "/apex", "/proc", "/sys", "/dev",
            "/data", "/data/data", "/data/media", "/data/media/0",
            "/data/media/0/Android", "/data/media/0/Android/data",
            "/storage", "/storage/emulated", "/storage/emulated/0",
            "/storage/emulated/0/Android", "/storage/emulated/0/Android/data",
            "/sdcard", "/sdcard/Android", "/sdcard/Android/data"
        )
    }

    private fun resolveStorageRoot(): String {
        if (!RobloxInspector.isRootAvailable()) return "/storage/emulated/0"
        val out = RobloxInspector.execRoot(
            "if [ -d /data/media/0 ]; then echo /data/media/0; else echo /storage/emulated/0; fi",
            timeoutSec = 4L
        ).trim()
        return out.ifBlank { "/storage/emulated/0" }
    }

    private fun mediaFixSnippet(dstSq: String, parentSq: String, isDir: Boolean): String {
        val mode = if (isDir) "775" else "664"
        return "case $dstSq in /data/media/*) " +
            "owner=\$(stat -c '%u:%g' $parentSq 2>/dev/null) || owner=''; " +
            "case \"\$owner\" in ''|0:0|0:*) owner='1023:1023' ;; esac; " +
            "chown -R \"\$owner\" $dstSq 2>/dev/null || :; " +
            "if [ -d $dstSq ]; then find $dstSq -type d -exec chmod 775 {} + 2>/dev/null; find $dstSq -type f -exec chmod 664 {} + 2>/dev/null; " +
            "else chmod $mode $dstSq 2>/dev/null || :; fi; " +
            "chcon -R u:object_r:media_rw_data_file:s0 $dstSq 2>/dev/null || : ;; esac"
    }

    fun getOverview(ctx: Context): Map<String, Any?> {
        val rootOk = RobloxInspector.isRootAvailable()
        val storageRoot = resolveStorageRoot()
        val mDir = masterDir(ctx)
        val mAuto = File(mDir, "autoexecute")
        val mWorkspace = File(mDir, "workspace")
        val mLicense = File(mDir, "license")
        val masterScripts = mAuto.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
        val masterWorkspaceCount = mWorkspace.listFiles()?.size ?: 0

        val rawClones = RobloxInspector.listInstalledClones(ctx).filter { it["isDelta"] == true }.toMutableList()
        if (rawClones.none { it["pkg"] == "com.roblox.client" } && RobloxInspector.hasDeltaBase(ctx)) {
            runCatching {
                ctx.packageManager.getApplicationInfo("com.roblox.client", 0)
                rawClones.add(
                    mapOf(
                        "pkg" to "com.roblox.client",
                        "label" to "Roblox (Base)",
                        "slotNumber" to 0,
                        "isHeadless" to false
                    )
                )
            }
        }

        var hasOriginalShared = false
        var originalSharedPath = ""
        var originalSharedAuto = ""
        var originalSharedWorkspace = ""
        var originalSharedLicense = ""
        var originalSharedHasLicense = false
        var originalSharedAutoCount = 0
        var originalSharedWorkspaceCount = 0
        var storageFreeMb = 0L
        var storageTotalMb = 0L
        val cloneMeta = mutableMapOf<String, Map<String, String>>()

        if (rootOk) {
            val sb = StringBuilder()
            sb.appendLine("SROOT=${sq(storageRoot)}")
            sb.appendLine("DROOT=\"\$SROOT/Android/data\"")
            sb.appendLine("df -k \"\$SROOT\" 2>/dev/null | tail -n 1 | awk '{print \"DF|\" \$2 \"|\" \$4}'")
            sb.appendLine(
                "for sd in \"\$SROOT/Delta\" \"\$SROOT/delta\"; do " +
                    "if [ -d \"\$sd\" ] && [ ! -L \"\$sd\" ]; then " +
                    "au=''; ws=''; lc=''; hl=0; ac=0; wc=0; " +
                    "for a in \"\$sd\"/[Aa]uto[Ee]xecute; do [ -d \"\$a\" ] && au=\"\$a\" && break; done; " +
                    "if [ -n \"\$au\" ]; then ac=\$(ls -1A \"\$au\" 2>/dev/null | wc -l | tr -d ' '); fi; " +
                    "for w in \"\$sd\"/[Ww]orkspace; do [ -d \"\$w\" ] && ws=\"\$w\" && break; done; " +
                    "if [ -n \"\$ws\" ]; then wc=\$(ls -1A \"\$ws\" 2>/dev/null | wc -l | tr -d ' '); fi; " +
                    "for c in \"\$sd\"/[Ii]nternals/[Cc]ache \"\$sd\"/[Ee]xternals/[Ii]nternals/[Cc]ache; do " +
                    "if [ -d \"\$c\" ]; then lc=\"\$c/license\"; [ -s \"\$lc\" ] && hl=1; break; fi; done; " +
                    "echo \"SHARED|\$sd|\$au|\$lc|\$hl|\$ac|\$ws|\$wc\"; break; fi; done"
            )
            for (c in rawClones) {
                val pkg = c["pkg"]?.toString() ?: continue
                if (!Regex("""^[A-Za-z0-9_.]+$""").matches(pkg)) continue
                sb.appendLine(
                    "BASE=\"\$DROOT/$pkg/files\"; " +
                        "if [ -d \"\$BASE\" ]; then " +
                        "DR=\"\$BASE\"; AU=''; LC=''; WS=''; HL=0; AC=0; " +
                        "for p in \"\$BASE/gloop/external\" \"\$BASE/gloop/gloop/external\" \"\$BASE/gloop/Externals\" \"\$BASE/Delta\" \"\$BASE\"; do " +
                        "if [ -d \"\$p\" ]; then " +
                        "if [ \"\$DR\" = \"\$BASE\" ] && [ \"\$p\" != \"\$BASE\" ]; then DR=\"\$p\"; fi; " +
                        "if [ -z \"\$AU\" ]; then for a in \"\$p\"/[Aa]uto[Ee]xecute; do [ -d \"\$a\" ] && AU=\"\$a\" && break; done; fi; " +
                        "if [ -z \"\$WS\" ]; then for w in \"\$p\"/[Ww]orkspace; do [ -d \"\$w\" ] && WS=\"\$w\" && break; done; fi; " +
                        "if [ -z \"\$LC\" ]; then for d in \"\$p\"/[Ii]nternals/[Cc]ache \"\$p\"/[Ii]nternal/[Cc]ache \"\$p\"/[Cc]ache; do " +
                        "if [ -d \"\$d\" ]; then LC=\"\$d/license\"; [ -s \"\$LC\" ] && HL=1; break; fi; done; fi; " +
                        "fi; done; " +
                        "if [ -n \"\$AU\" ]; then AC=\$(ls -1A \"\$AU\" 2>/dev/null | wc -l | tr -d ' '); fi; " +
                        "echo \"CLONE|$pkg|1|\$DR|\$AU|\$LC|\$WS|\$HL|\$AC\"; " +
                        "else echo \"CLONE|$pkg|0|||||0|0\"; fi"
                )
            }
            val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
            for (line in out.lines()) {
                val cols = line.split('|')
                when {
                    cols.firstOrNull() == "DF" && cols.size >= 3 -> {
                        storageTotalMb = (cols[1].trim().toLongOrNull() ?: 0L) / 1024L
                        storageFreeMb = (cols[2].trim().toLongOrNull() ?: 0L) / 1024L
                    }
                    cols.firstOrNull() == "SHARED" && cols.size >= 8 -> {
                        hasOriginalShared = true
                        originalSharedPath = cols[1]
                        originalSharedAuto = cols[2]
                        originalSharedLicense = cols[3]
                        originalSharedHasLicense = cols[4] == "1"
                        originalSharedAutoCount = cols[5].toIntOrNull() ?: 0
                        originalSharedWorkspace = cols[6]
                        originalSharedWorkspaceCount = cols[7].toIntOrNull() ?: 0
                    }
                    cols.firstOrNull() == "CLONE" && cols.size >= 9 -> {
                        cloneMeta[cols[1]] = mapOf(
                            "spawned" to cols[2],
                            "deltaRoot" to cols[3],
                            "autoPath" to cols[4],
                            "licensePath" to cols[5],
                            "workspacePath" to cols[6],
                            "hasLicense" to cols[7],
                            "autoCount" to cols[8]
                        )
                    }
                }
            }
        }

        val cloneRows = rawClones.map { c ->
            val pkg = c["pkg"]?.toString().orEmpty()
            val meta = cloneMeta[pkg]
            val isLive = c["isHeadless"] == true || pkg.startsWith("com.roblox.live")
            mapOf(
                "pkg" to pkg,
                "label" to (c["label"]?.toString() ?: pkg),
                "slotNumber" to ((c["slotNumber"] as? Number)?.toInt() ?: 0),
                "isLive" to isLive,
                "folderSpawned" to (meta?.get("spawned") == "1"),
                "deltaRoot" to (meta?.get("deltaRoot").orEmpty()),
                "autoexecutePath" to (meta?.get("autoPath").orEmpty()),
                "licensePath" to (meta?.get("licensePath").orEmpty()),
                "workspacePath" to (meta?.get("workspacePath").orEmpty()),
                "hasLicense" to (meta?.get("hasLicense") == "1"),
                "autoexecuteCount" to (meta?.get("autoCount")?.toIntOrNull() ?: 0)
            )
        }

        return mapOf(
            "rootAvailable" to rootOk,
            "storageRoot" to storageRoot,
            "downloadPath" to "$storageRoot/Download",
            "androidDataPath" to "$storageRoot/Android/data",
            "storageFreeMb" to storageFreeMb,
            "storageTotalMb" to storageTotalMb,
            "hasOriginalSharedDelta" to hasOriginalShared,
            "originalSharedPath" to originalSharedPath,
            "originalSharedAutoPath" to originalSharedAuto,
            "originalSharedWorkspacePath" to originalSharedWorkspace,
            "originalSharedWorkspaceCount" to originalSharedWorkspaceCount,
            "originalSharedLicensePath" to originalSharedLicense,
            "originalSharedHasLicense" to originalSharedHasLicense,
            "originalSharedAutoCount" to originalSharedAutoCount,
            "masterPath" to mDir.canonicalPath,
            "masterAutoPath" to mAuto.canonicalPath,
            "masterWorkspacePath" to mWorkspace.canonicalPath,
            "masterWorkspaceCount" to masterWorkspaceCount,
            "masterLicensePath" to mLicense.canonicalPath,
            "masterHasLicense" to (mLicense.exists() && mLicense.length() > 0L),
            "masterScripts" to masterScripts,
            "clones" to cloneRows
        )
    }

    fun listDir(ctx: Context, rawPath: String, showHidden: Boolean = true): Map<String, Any?> {
        val clean = normalizePath(rawPath)
            ?: return mapOf("ok" to false, "error" to "Invalid path.", "entries" to emptyList<Any>())

        if (isInsideMaster(ctx, clean) || (!RobloxInspector.isRootAvailable() && File(clean).canRead())) {
            val dir = File(clean)
            if (!dir.exists() || !dir.isDirectory) {
                return mapOf("ok" to false, "error" to "Folder not found.", "path" to clean, "entries" to emptyList<Any>())
            }
            val list = (dir.listFiles() ?: emptyArray())
                .filter { showHidden || !it.name.startsWith(".") }
                .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .map { f ->
                    mapOf(
                        "name" to f.name,
                        "path" to f.absolutePath,
                        "isDir" to f.isDirectory,
                        "isLink" to false,
                        "size" to if (f.isFile) f.length() else 0L,
                        "modifiedSec" to (f.lastModified() / 1000L),
                        "perms" to (if (f.isDirectory) "0755" else "0644"),
                        "owner" to ""
                    )
                }
            return mapOf("ok" to true, "path" to clean, "entries" to list)
        }

        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required for $clean.", "path" to clean, "entries" to emptyList<Any>())
        }

        val p = sq(clean)
        val glob = if (clean == "/") {
            if (showHidden) "/* /.[!.]* /..?*" else "/*"
        } else {
            if (showHidden) "$p/* $p/.[!.]* $p/..?*" else "$p/*"
        }
        val cmd =
            "if [ ! -d $p ]; then echo 'ERR_NOT_DIR'; exit 0; fi; " +
                "for f in $glob; do " +
                "[ -e \"\$f\" ] || [ -L \"\$f\" ] || continue; " +
                "name=\"\${f##*/}\"; " +
                "if [ -d \"\$f\" ]; then t=D; sz=0; elif [ -L \"\$f\" ]; then t=L; sz=0; else t=F; sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || wc -c < \"\$f\" 2>/dev/null || echo 0); fi; " +
                "mt=\$(stat -c '%Y' \"\$f\" 2>/dev/null || echo 0); " +
                "pm=\$(stat -c '%a' \"\$f\" 2>/dev/null || echo ''); " +
                "ow=\$(stat -c '%u:%g' \"\$f\" 2>/dev/null || echo ''); " +
                "printf '%s|%s|%s|%s|%s|%s\\n' \"\$t\" \"\$sz\" \"\$mt\" \"\$pm\" \"\$ow\" \"\$name\"; " +
                "done"
        val out = RobloxInspector.execRoot(cmd, timeoutSec = 10L)
        if (out.trim() == "ERR_NOT_DIR") {
            return mapOf("ok" to false, "error" to "Folder not found.", "path" to clean, "entries" to emptyList<Any>())
        }
        val entries = mutableListOf<Map<String, Any?>>()
        val basePrefix = if (clean == "/") "" else clean.trimEnd('/')
        for (line in out.lines()) {
            val parts = line.split('|', limit = 6)
            if (parts.size < 6) continue
            val type = parts[0]
            val size = parts[1].trim().toLongOrNull() ?: 0L
            val mtime = parts[2].trim().toLongOrNull() ?: 0L
            val perms = parts[3].trim()
            val owner = parts[4].trim()
            val name = parts[5]
            if (name.isEmpty() || name == "." || name == "..") continue
            entries.add(
                mapOf(
                    "name" to name,
                    "path" to "$basePrefix/$name",
                    "isDir" to (type == "D"),
                    "isLink" to (type == "L"),
                    "size" to size,
                    "modifiedSec" to mtime,
                    "perms" to perms,
                    "owner" to owner
                )
            )
        }
        entries.sortWith(compareByDescending<Map<String, Any?>> { it["isDir"] == true }.thenBy { it["name"].toString().lowercase() })
        return mapOf("ok" to true, "path" to clean, "entries" to entries)
    }

    fun searchFiles(ctx: Context, rawRoot: String, query: String): Map<String, Any?> {
        val clean = normalizePath(rawRoot) ?: return mapOf("ok" to false, "error" to "Invalid path.", "entries" to emptyList<Any>())
        val q = query.trim()
        if (q.isEmpty()) return mapOf("ok" to true, "entries" to emptyList<Any>())
        if (!RobloxInspector.isRootAvailable()) {
            val rootDir = File(clean)
            if (!rootDir.canRead()) return mapOf("ok" to false, "error" to "Root required.", "entries" to emptyList<Any>())
            val hits = mutableListOf<Map<String, Any?>>()
            runCatching {
                rootDir.walkTopDown().maxDepth(5).forEach { f ->
                    if (hits.size < 120 && f.name.contains(q, ignoreCase = true) && f.absolutePath != clean) {
                        hits.add(
                            mapOf(
                                "name" to f.name,
                                "path" to f.absolutePath,
                                "isDir" to f.isDirectory,
                                "size" to if (f.isFile) f.length() else 0L,
                                "modifiedSec" to (f.lastModified() / 1000L),
                                "perms" to "",
                                "owner" to ""
                            )
                        )
                    }
                }
            }
            return mapOf("ok" to true, "entries" to hits)
        }
        val safePattern = q.replace(Regex("""['"`$\\;<>|&()]"""), "")
        if (safePattern.isEmpty()) return mapOf("ok" to true, "entries" to emptyList<Any>())
        val p = sq(clean)
        val pat = sq("*$safePattern*")
        val cmd =
            "find $p -maxdepth 5 -iname $pat 2>/dev/null | head -n 120 | while IFS= read -r f; do " +
                "[ -n \"\$f\" ] || continue; " +
                "if [ -d \"\$f\" ]; then t=D; sz=0; else t=F; sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || echo 0); fi; " +
                "mt=\$(stat -c '%Y' \"\$f\" 2>/dev/null || echo 0); " +
                "pm=\$(stat -c '%a' \"\$f\" 2>/dev/null || echo ''); " +
                "ow=\$(stat -c '%u:%g' \"\$f\" 2>/dev/null || echo ''); " +
                "printf '%s|%s|%s|%s|%s|%s\\n' \"\$t\" \"\$sz\" \"\$mt\" \"\$pm\" \"\$ow\" \"\$f\"; " +
                "done"
        val out = RobloxInspector.execRoot(cmd, timeoutSec = 12L)
        val entries = mutableListOf<Map<String, Any?>>()
        for (line in out.lines()) {
            val parts = line.split('|', limit = 6)
            if (parts.size < 6) continue
            val full = parts[5]
            if (full == clean || full.isBlank()) continue
            entries.add(
                mapOf(
                    "name" to full.substringAfterLast('/'),
                    "path" to full,
                    "isDir" to (parts[0] == "D"),
                    "isLink" to false,
                    "size" to (parts[1].trim().toLongOrNull() ?: 0L),
                    "modifiedSec" to (parts[2].trim().toLongOrNull() ?: 0L),
                    "perms" to parts[3].trim(),
                    "owner" to parts[4].trim()
                )
            )
        }
        return mapOf("ok" to true, "entries" to entries)
    }

    fun readFile(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = normalizePath(rawPath) ?: return mapOf("ok" to false, "error" to "Invalid path.")

        if (isInsideMaster(ctx, clean) || (!RobloxInspector.isRootAvailable() && File(clean).canRead())) {
            val f = File(clean)
            if (!f.exists() || !f.isFile) {
                return mapOf("ok" to true, "path" to clean, "content" to "", "size" to 0L, "exists" to false)
            }
            if (f.length() > MAX_READ_BYTES) {
                return mapOf("ok" to false, "error" to "File is too large for text editor (>512 KB).")
            }
            return mapOf("ok" to true, "path" to clean, "content" to f.readText(Charsets.UTF_8), "size" to f.length(), "exists" to true)
        }

        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required to read this file.")
        }
        val tmp = File.createTempFile("relife_fm_read_", ".tmp", ctx.cacheDir)
        return try {
            val p = sq(clean)
            val t = sq(tmp.absolutePath)
            val res = RobloxInspector.execRoot(
                "if [ ! -e $p ]; then echo 'NO_FILE'; exit 0; fi; " +
                    "if [ ! -f $p ]; then echo 'NOT_FILE'; exit 0; fi; " +
                    "sz=\$(stat -c '%s' $p 2>/dev/null || wc -c < $p 2>/dev/null || echo 0); " +
                    "if [ \"\$sz\" -gt $MAX_READ_BYTES ]; then echo 'TOO_BIG'; exit 0; fi; " +
                    "cat $p > $t 2>/dev/null && chmod 644 $t 2>/dev/null && echo 'OK' || echo 'READ_ERR'",
                timeoutSec = 8L
            ).trim()
            when (res) {
                "NO_FILE" -> mapOf("ok" to true, "path" to clean, "content" to "", "size" to 0L, "exists" to false)
                "NOT_FILE" -> mapOf("ok" to false, "error" to "Not a regular file.")
                "TOO_BIG" -> mapOf("ok" to false, "error" to "File is too large for text editor (>512 KB).")
                "OK" -> mapOf("ok" to true, "path" to clean, "content" to tmp.readText(Charsets.UTF_8), "size" to tmp.length(), "exists" to true)
                else -> mapOf("ok" to false, "error" to "Could not read file.")
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun writeFile(ctx: Context, rawPath: String, content: String): Map<String, Any?> {
        val clean = normalizePath(rawPath) ?: return mapOf("ok" to false, "error" to "Invalid path.")

        if (isInsideMaster(ctx, clean)) {
            val f = File(clean)
            return runCatching {
                f.parentFile?.mkdirs()
                f.writeText(content, Charsets.UTF_8)
                val mLicense = File(masterDir(ctx), "license").canonicalPath
                if (clean == mLicense && content.trim().length >= 4) {
                    DeltaCloneStorage.sync(ctx, dashboardKey = content.trim())
                }
                mapOf("ok" to true, "path" to clean, "message" to "Saved ${f.name}")
            }.getOrElse {
                mapOf("ok" to false, "error" to (it.message ?: "Write failed"))
            }
        }

        if (!RobloxInspector.isRootAvailable()) {
            return runCatching {
                val f = File(clean)
                f.parentFile?.mkdirs()
                f.writeText(content, Charsets.UTF_8)
                mapOf("ok" to true, "path" to clean, "message" to "Saved ${f.name}")
            }.getOrElse {
                mapOf("ok" to false, "error" to "Root access required to write this file.")
            }
        }
        val tmp = File.createTempFile("relife_fm_write_", ".tmp", ctx.cacheDir)
        return try {
            tmp.writeText(content, Charsets.UTF_8)
            val src = sq(tmp.absolutePath)
            val dst = sq(clean)
            val parent = sq(clean.substringBeforeLast('/').ifEmpty { "/" })
            val cmd =
                "if [ ! -d $parent ]; then echo 'NO_PARENT'; exit 0; fi; " +
                    "if [ -L $dst ]; then echo 'SYMLINK'; exit 0; fi; " +
                    "cat $src > $dst 2>/dev/null || { echo 'WRITE_ERR'; exit 0; }; " +
                    mediaFixSnippet(dst, parent, isDir = false) + "; " +
                    "echo 'OK'"
            val out = RobloxInspector.execRoot(cmd, timeoutSec = 8L).trim()
            if (out == "OK") {
                mapOf("ok" to true, "path" to clean, "message" to "Saved ${clean.substringAfterLast('/')}")
            } else {
                mapOf("ok" to false, "error" to "Save failed ($out).")
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun deletePaths(ctx: Context, rawPaths: List<String>): Map<String, Any?> {
        val cleaned = rawPaths.mapNotNull { normalizePath(it) }.distinct()
        if (cleaned.isEmpty()) return mapOf("ok" to false, "error" to "No targets selected.")
        if (cleaned.any { isDangerousRootDelete(it) }) {
            return mapOf("ok" to false, "error" to "Refused to delete a protected system/root directory.")
        }
        var deleted = 0
        val rootTargets = mutableListOf<String>()
        for (p in cleaned) {
            if (isInsideMaster(ctx, p)) {
                if (runCatching { File(p).deleteRecursively() }.getOrDefault(false)) deleted++
            } else {
                rootTargets.add(p)
            }
        }
        if (rootTargets.isNotEmpty()) {
            if (!RobloxInspector.isRootAvailable()) {
                for (p in rootTargets) {
                    if (runCatching { File(p).deleteRecursively() }.getOrDefault(false)) deleted++
                }
            } else {
                val sb = StringBuilder()
                for (p in rootTargets) {
                    sb.appendLine("rm -rf ${sq(p)} 2>/dev/null && echo D_OK")
                }
                val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 15L)
                deleted += out.lines().count { it.trim() == "D_OK" }
            }
        }
        return mapOf(
            "ok" to (deleted > 0),
            "deleted" to deleted,
            "message" to "Deleted $deleted/${cleaned.size} item(s)."
        )
    }

    fun createDir(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = normalizePath(rawPath) ?: return mapOf("ok" to false, "error" to "Invalid path.")
        if (isInsideMaster(ctx, clean) || !RobloxInspector.isRootAvailable()) {
            val ok = runCatching { File(clean).mkdirs() }.getOrDefault(false)
            return mapOf("ok" to ok, "path" to clean, "message" to if (ok) "Folder created" else "Could not create folder")
        }
        val dst = sq(clean)
        val parent = sq(clean.substringBeforeLast('/').ifEmpty { "/" })
        val out = RobloxInspector.execRoot(
            "mkdir -p $dst 2>/dev/null || { echo ERR; exit 0; }; " +
                mediaFixSnippet(dst, parent, isDir = true) + "; echo OK",
            timeoutSec = 6L
        ).trim()
        return if (out == "OK") {
            mapOf("ok" to true, "path" to clean, "message" to "Folder created")
        } else {
            mapOf("ok" to false, "error" to "Could not create folder.")
        }
    }

    fun renamePath(ctx: Context, rawSrc: String, newName: String): Map<String, Any?> {
        val src = normalizePath(rawSrc) ?: return mapOf("ok" to false, "error" to "Invalid source path.")
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName.contains('/') || cleanName == "." || cleanName == "..") {
            return mapOf("ok" to false, "error" to "Invalid name.")
        }
        if (isDangerousRootDelete(src)) {
            return mapOf("ok" to false, "error" to "Cannot rename a protected system folder.")
        }
        val parent = src.substringBeforeLast('/').ifEmpty { "/" }
        val dst = if (parent == "/") "/$cleanName" else "$parent/$cleanName"
        if (src == dst) return mapOf("ok" to true, "path" to dst, "message" to "Unchanged")

        if (isInsideMaster(ctx, src) && isInsideMaster(ctx, dst)) {
            val ok = runCatching { File(src).renameTo(File(dst)) }.getOrDefault(false)
            return mapOf("ok" to ok, "path" to dst, "message" to if (ok) "Renamed to $cleanName" else "Rename failed")
        }
        if (!RobloxInspector.isRootAvailable()) {
            val ok = runCatching { File(src).renameTo(File(dst)) }.getOrDefault(false)
            return mapOf("ok" to ok, "path" to dst, "message" to if (ok) "Renamed to $cleanName" else "Root required to rename")
        }
        val out = RobloxInspector.execRoot("mv -f ${sq(src)} ${sq(dst)} 2>/dev/null && echo OK || echo ERR", timeoutSec = 8L).trim()
        return if (out == "OK") {
            mapOf("ok" to true, "path" to dst, "message" to "Renamed to $cleanName")
        } else {
            mapOf("ok" to false, "error" to "Rename failed.")
        }
    }

    fun copyOrMove(ctx: Context, rawSources: List<String>, rawDestDir: String, move: Boolean): Map<String, Any?> {
        val destDir = normalizePath(rawDestDir) ?: return mapOf("ok" to false, "error" to "Invalid destination folder.")
        val sources = rawSources.mapNotNull { normalizePath(it) }.distinct()
        if (sources.isEmpty()) return mapOf("ok" to false, "error" to "Nothing to paste.")
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required for copy/move.")
        }
        val dstDirSq = sq(destDir)
        val sb = StringBuilder()
        sb.appendLine("if [ ! -d $dstDirSq ]; then echo NO_DEST; exit 0; fi")
        for (src in sources) {
            val name = src.substringAfterLast('/')
            if (name.isEmpty()) continue
            val dst = if (destDir == "/") "/$name" else "$destDir/$name"
            if (src == dst || dst.startsWith("$src/")) continue
            val srcSq = sq(src)
            val dstSq = sq(dst)
            val op = if (move) {
                "(mv -f $srcSq $dstSq 2>/dev/null || (cp -a $srcSq $dstSq 2>/dev/null && rm -rf $srcSq 2>/dev/null))"
            } else {
                "(cp -a $srcSq $dstSq 2>/dev/null || cp -r $srcSq $dstSq 2>/dev/null)"
            }
            sb.appendLine("if $op; then ${mediaFixSnippet(dstSq, dstDirSq, isDir = false)}; echo OP_OK; fi")
        }
        val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 30L)
        if (out.contains("NO_DEST")) return mapOf("ok" to false, "error" to "Destination folder not found.")
        val count = out.lines().count { it.trim() == "OP_OK" }
        val verb = if (move) "Moved" else "Copied"
        return mapOf("ok" to (count > 0), "count" to count, "message" to "$verb $count/${sources.size} item(s)!")
    }

    fun chmodPath(ctx: Context, rawPath: String, mode: String, recursive: Boolean = false): Map<String, Any?> {
        val clean = normalizePath(rawPath) ?: return mapOf("ok" to false, "error" to "Invalid path.")
        val cleanMode = mode.trim().removePrefix("0").ifEmpty { "660" }
        if (!Regex("""^[0-7]{3,4}$""").matches(cleanMode)) {
            return mapOf("ok" to false, "error" to "Invalid octal mode (example: 660, 644, 755).")
        }
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required for chmod.")
        }
        val flag = if (recursive) "-R " else ""
        val out = RobloxInspector.execRoot("chmod $flag$cleanMode ${sq(clean)} 2>/dev/null && echo OK || echo ERR", timeoutSec = 10L).trim()
        return if (out == "OK") {
            mapOf("ok" to true, "message" to "Permissions set to $cleanMode")
        } else {
            mapOf("ok" to false, "error" to "chmod failed.")
        }
    }

    fun fixMediaPerms(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = normalizePath(rawPath) ?: return mapOf("ok" to false, "error" to "Invalid path.")
        if (!RobloxInspector.isRootAvailable()) return mapOf("ok" to false, "error" to "Root required.")
        val dst = sq(clean)
        val parent = sq(clean.substringBeforeLast('/').ifEmpty { "/" })
        val out = RobloxInspector.execRoot(
            mediaFixSnippet(dst, parent, isDir = true) + "; echo OK",
            timeoutSec = 15L
        ).trim()
        return mapOf("ok" to (out == "OK"), "message" to if (out == "OK") "Fixed Android/data ownership & 0660/0770 permissions!" else "Fix failed.")
    }

    fun listZipContents(ctx: Context, rawZipPath: String): Map<String, Any?> {
        val clean = normalizePath(rawZipPath) ?: return mapOf("ok" to false, "error" to "Invalid archive path.")
        val stage = File.createTempFile("relife_zip_view_", ".zip", ctx.cacheDir)
        return try {
            val ready = copyPathToLocalFile(clean, stage)
            if (!ready) return mapOf("ok" to false, "error" to "Could not read archive.")
            val rows = mutableListOf<Map<String, Any?>>()
            ZipFile(stage).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements() && rows.size < 400) {
                    val ze = en.nextElement()
                    rows.add(
                        mapOf(
                            "name" to ze.name,
                            "isDir" to ze.isDirectory,
                            "size" to ze.size.coerceAtLeast(0L),
                            "compressedSize" to ze.compressedSize.coerceAtLeast(0L)
                        )
                    )
                }
            }
            mapOf("ok" to true, "entries" to rows, "count" to rows.size)
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "Invalid ZIP/APK archive"))
        } finally {
            runCatching { stage.delete() }
        }
    }

    fun extractZip(ctx: Context, rawZipPath: String, rawDestDir: String): Map<String, Any?> {
        val cleanZip = normalizePath(rawZipPath) ?: return mapOf("ok" to false, "error" to "Invalid archive path.")
        val destDir = normalizePath(rawDestDir) ?: return mapOf("ok" to false, "error" to "Invalid destination.")
        val stageZip = File.createTempFile("relife_unzip_", ".zip", ctx.cacheDir)
        val stageOut = File(ctx.cacheDir, "relife_unzip_out_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            if (!copyPathToLocalFile(cleanZip, stageZip)) {
                return mapOf("ok" to false, "error" to "Could not read archive.")
            }
            var extracted = 0
            val outCanon = stageOut.canonicalPath + File.separator
            ZipInputStream(BufferedInputStream(FileInputStream(stageZip))).use { zis ->
                var ze: ZipEntry? = zis.nextEntry
                while (ze != null) {
                    val outFile = File(stageOut, ze.name)
                    if (!outFile.canonicalPath.startsWith(outCanon)) {
                        ze = zis.nextEntry
                        continue
                    }
                    if (ze.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                            zis.copyTo(bos, 16384)
                        }
                        extracted++
                    }
                    zis.closeEntry()
                    ze = zis.nextEntry
                }
            }
            if (isInsideMaster(ctx, destDir) || !RobloxInspector.isRootAvailable()) {
                val target = File(destDir).apply { mkdirs() }
                stageOut.copyRecursively(target, overwrite = true)
                return mapOf("ok" to true, "count" to extracted, "message" to "Extracted $extracted file(s)!")
            }
            val dstSq = sq(destDir)
            val parentSq = sq(destDir.substringBeforeLast('/').ifEmpty { "/" })
            val srcSq = sq(stageOut.absolutePath)
            val out = RobloxInspector.execRoot(
                "mkdir -p $dstSq && cp -a $srcSq/. $dstSq/ 2>/dev/null && " +
                    mediaFixSnippet(dstSq, parentSq, isDir = true) + " && echo OK || echo ERR",
                timeoutSec = 30L
            ).trim()
            if (out == "OK") {
                mapOf("ok" to true, "count" to extracted, "message" to "Extracted $extracted file(s) to ${destDir.substringAfterLast('/')}!")
            } else {
                mapOf("ok" to false, "error" to "Could not copy extracted files to destination.")
            }
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "Extract failed"))
        } finally {
            runCatching { stageZip.delete() }
            runCatching { stageOut.deleteRecursively() }
        }
    }

    fun compressToZip(ctx: Context, rawSources: List<String>, rawZipPath: String): Map<String, Any?> {
        val sources = rawSources.mapNotNull { normalizePath(it) }.distinct()
        val zipPath = normalizePath(rawZipPath) ?: return mapOf("ok" to false, "error" to "Invalid zip path.")
        if (sources.isEmpty()) return mapOf("ok" to false, "error" to "No files selected to zip.")
        val stageIn = File(ctx.cacheDir, "relife_zip_in_${System.currentTimeMillis()}").apply { mkdirs() }
        val stageZip = File.createTempFile("relife_zip_out_", ".zip", ctx.cacheDir)
        return try {
            val sb = StringBuilder()
            for (s in sources) {
                if (isInsideMaster(ctx, s) || !RobloxInspector.isRootAvailable()) {
                    val f = File(s)
                    if (f.exists()) f.copyRecursively(File(stageIn, f.name), overwrite = true)
                } else {
                    sb.appendLine("cp -a ${sq(s)} ${sq(stageIn.absolutePath)}/ 2>/dev/null")
                }
            }
            if (sb.isNotEmpty()) {
                sb.appendLine("chmod -R a+rX ${sq(stageIn.absolutePath)} 2>/dev/null")
                RobloxInspector.execRoot(sb.toString(), timeoutSec = 25L)
            }
            var added = 0
            ZipOutputStream(BufferedOutputStream(FileOutputStream(stageZip))).use { zos ->
                fun addRecursive(file: File, baseRel: String) {
                    val rel = if (baseRel.isEmpty()) file.name else "$baseRel/${file.name}"
                    if (file.isDirectory) {
                        val kids = file.listFiles() ?: emptyArray()
                        if (kids.isEmpty()) {
                            zos.putNextEntry(ZipEntry("$rel/"))
                            zos.closeEntry()
                        } else {
                            for (k in kids) addRecursive(k, rel)
                        }
                    } else if (file.isFile) {
                        zos.putNextEntry(ZipEntry(rel))
                        FileInputStream(file).use { it.copyTo(zos, 16384) }
                        zos.closeEntry()
                        added++
                    }
                }
                (stageIn.listFiles() ?: emptyArray()).forEach { addRecursive(it, "") }
            }
            if (added == 0) return mapOf("ok" to false, "error" to "No readable files found to compress.")
            if (isInsideMaster(ctx, zipPath) || !RobloxInspector.isRootAvailable()) {
                val outF = File(zipPath)
                outF.parentFile?.mkdirs()
                stageZip.copyTo(outF, overwrite = true)
                return mapOf("ok" to true, "count" to added, "message" to "Compressed $added file(s) into ${outF.name}!")
            }
            val dstSq = sq(zipPath)
            val parentSq = sq(zipPath.substringBeforeLast('/').ifEmpty { "/" })
            val out = RobloxInspector.execRoot(
                "cat ${sq(stageZip.absolutePath)} > $dstSq 2>/dev/null && " +
                    mediaFixSnippet(dstSq, parentSq, isDir = false) + " && echo OK || echo ERR",
                timeoutSec = 20L
            ).trim()
            if (out == "OK") {
                mapOf("ok" to true, "count" to added, "message" to "Compressed $added file(s) into ${zipPath.substringAfterLast('/')}!")
            } else {
                mapOf("ok" to false, "error" to "Could not write zip file.")
            }
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to (t.message ?: "Compress failed"))
        } finally {
            runCatching { stageIn.deleteRecursively() }
            runCatching { stageZip.delete() }
        }
    }

    fun installApk(ctx: Context, rawApkPath: String): Map<String, Any?> {
        val clean = normalizePath(rawApkPath) ?: return mapOf("ok" to false, "error" to "Invalid APK path.")
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required for silent APK install.")
        }
        val tmpStage = "/data/local/tmp/relife_fm_install_${System.currentTimeMillis()}.apk"
        val out = RobloxInspector.execRoot(
            "rm -f '$tmpStage'; " +
                "cat ${sq(clean)} > '$tmpStage' 2>/dev/null || cp -f ${sq(clean)} '$tmpStage' 2>/dev/null; " +
                "chmod 644 '$tmpStage' 2>/dev/null; " +
                "pm install -r -g -d '$tmpStage' 2>&1 || pm install -r '$tmpStage' 2>&1; " +
                "rm -f '$tmpStage'",
            timeoutSec = 90L
        )
        val ok = out.contains("Success", ignoreCase = true)
        return mapOf(
            "ok" to ok,
            "message" to if (ok) "Installed ${clean.substringAfterLast('/')}!" else "Install failed: ${out.lines().lastOrNull { it.isNotBlank() }.orEmpty()}"
        )
    }

    private fun copyPathToLocalFile(cleanPath: String, dest: File): Boolean {
        val f = File(cleanPath)
        if (f.exists() && f.canRead()) {
            f.copyTo(dest, overwrite = true)
            return dest.exists() && dest.length() > 0L
        }
        if (!RobloxInspector.isRootAvailable()) return false
        val res = RobloxInspector.execRoot(
            "cat ${sq(cleanPath)} > ${sq(dest.absolutePath)} 2>/dev/null && chmod 644 ${sq(dest.absolutePath)} 2>/dev/null && echo OK",
            timeoutSec = 15L
        ).trim()
        return res == "OK" && dest.exists() && dest.length() > 0L
    }

    // Copies all files/folders from a clone's Workspace (or original /sdcard/Delta/Workspace)
    // into ReLife Shared Master workspace/ and immediately syncs them across all detected clones.
    fun pullWorkspaceToMaster(ctx: Context, rawSrcWorkspace: String): Map<String, Any?> {
        val src = normalizePath(rawSrcWorkspace) ?: return mapOf("ok" to false, "message" to "Invalid workspace path.")
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "message" to "Root access required to pull Workspace.")
        }
        val mWs = File(masterDir(ctx), "workspace").apply { mkdirs() }
        val srcSq = sq(src)
        val dstSq = sq(mWs.absolutePath)
        val pullOut = RobloxInspector.execRoot(
            "if [ ! -d $srcSq ]; then echo NO_SRC; exit 0; fi; " +
                "cp -a $srcSq/. $dstSq/ 2>/dev/null || cp -r $srcSq/. $dstSq/ 2>/dev/null; " +
                "chmod -R a+rwX $dstSq 2>/dev/null || :; echo OK",
            timeoutSec = 20L
        ).trim()
        if (pullOut == "NO_SRC") return mapOf("ok" to false, "message" to "Source Workspace folder not found.")
        val syncRes = syncAllNow(ctx)
        val count = mWs.listFiles()?.size ?: 0
        return mapOf(
            "ok" to (syncRes["ok"] == true),
            "message" to "Pulled $count Workspace item(s) into ReLife Shared Master & synced to all clones!"
        )
    }

    // Syncs Delta key, Setup Rejoiner scripts, custom AutoExecute scripts, AND Shared Workspace
    // inside ReLife Shared Master to every detected clone folder + original Shared Delta.
    fun syncAllNow(ctx: Context): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "message" to "Root access required to sync clone folders.")
        }
        val mDir = masterDir(ctx)
        val mLicense = File(mDir, "license")
        val masterKey = if (mLicense.exists()) mLicense.readText().trim() else ""
        val storageRes = DeltaCloneStorage.sync(ctx, dashboardKey = masterKey, scanLegacy = true)

        val customFiles = File(mDir, "autoexecute").listFiles()
            ?.filter { it.isFile && !it.name.startsWith("relife_") && it.length() <= MAX_READ_BYTES }
            ?: emptyList()
        val masterWsDir = File(mDir, "workspace")
        val hasWorkspaceItems = (masterWsDir.listFiles()?.isNotEmpty() == true)

        var customSynced = 0
        var wsSynced = 0
        if (customFiles.isNotEmpty() || hasWorkspaceItems) {
            val overview = getOverview(ctx)
            val autoTargetDirs = mutableListOf<String>()
            val wsTargetDirs = mutableListOf<String>()
            val origAuto = overview["originalSharedAutoPath"]?.toString().orEmpty()
            if (origAuto.isNotBlank()) autoTargetDirs.add(origAuto)
            val origWs = overview["originalSharedWorkspacePath"]?.toString().orEmpty()
            if (origWs.isNotBlank()) wsTargetDirs.add(origWs)
            @Suppress("UNCHECKED_CAST")
            val clones = overview["clones"] as? List<Map<String, Any?>> ?: emptyList()
            for (c in clones) {
                val auto = c["autoexecutePath"]?.toString().orEmpty()
                if (auto.isNotBlank()) autoTargetDirs.add(auto)
                val ws = c["workspacePath"]?.toString().orEmpty()
                if (ws.isNotBlank()) wsTargetDirs.add(ws)
            }
            val sb = StringBuilder()
            if (customFiles.isNotEmpty()) {
                for (dir in autoTargetDirs.distinct()) {
                    val dSq = sq(dir)
                    for (cf in customFiles) {
                        val safeName = cf.name.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                        val dst = "$dir/$safeName"
                        val dstSq = sq(dst)
                        val srcSq = sq(cf.absolutePath)
                        sb.appendLine(
                            "if [ -d $dSq ] && [ ! -L $dstSq ]; then " +
                                "cat $srcSq > $dstSq 2>/dev/null && (" +
                                mediaFixSnippet(dstSq, dSq, isDir = false) +
                                ") && echo C_OK; fi"
                        )
                    }
                }
            }
            if (hasWorkspaceItems) {
                val wsSrcSq = sq(masterWsDir.absolutePath)
                for (wDir in wsTargetDirs.distinct()) {
                    val wSq = sq(wDir)
                    val parentSq = sq(wDir.substringBeforeLast('/').ifEmpty { "/" })
                    sb.appendLine(
                        "if [ -d $wSq ] && [ ! -L $wSq ]; then " +
                            "(cp -a $wsSrcSq/. $wSq/ 2>/dev/null || cp -r $wsSrcSq/. $wSq/ 2>/dev/null) && (" +
                            mediaFixSnippet(wSq, parentSq, isDir = true) +
                            ") && echo WS_OK; fi"
                    )
                }
            }
            if (sb.isNotEmpty()) {
                val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 20L)
                customSynced = out.lines().count { it.trim() == "C_OK" }
                wsSynced = out.lines().count { it.trim() == "WS_OK" }
            }
        }

        val warn = storageRes.warning
        val parts = mutableListOf("Delta key & scripts")
        if (customSynced > 0) parts.add("$customSynced custom .lua")
        if (wsSynced > 0) parts.add("Workspace ($wsSynced clone(s))")
        val msg = if (warn.isNotEmpty()) warn else "Synced ${parts.joinToString(" + ")}!"
        return mapOf(
            "ok" to warn.isEmpty(),
            "message" to msg,
            "missingKeys" to storageRes.missingKeys.toList(),
            "keyApplied" to storageRes.keyApplied
        )
    }

    // ---- LIVE FILE WATCHER & DIAGNOSTIC CONSOLE ----

    private fun buildWatchRoots(pkg: String): List<String> {
        val sRoot = resolveStorageRoot()
        val roots = mutableListOf<String>()
        if (pkg == "ALL" || pkg.isBlank()) {
            roots.add("$sRoot/Delta")
            roots.add("$sRoot/delta")
        } else if (Regex("""^[A-Za-z0-9_.]+$""").matches(pkg)) {
            roots.add("$sRoot/Android/data/$pkg")
            roots.add("/data/data/$pkg")
            roots.add("$sRoot/Delta")
            roots.add("$sRoot/delta")
        }
        return roots
    }

    private fun scanSnapshotForRoots(roots: List<String>, pkgFilter: String): Map<String, WatchSnap> {
        val sb = StringBuilder()
        val isAll = pkgFilter == "ALL" || pkgFilter.isBlank()
        for (r in roots) {
            val rSq = sq(r)
            if (isAll && r.endsWith("/Android/data")) {
                sb.appendLine(
                    "for d in $rSq/com.roblox.*; do [ -d \"\$d\" ] || continue; " +
                        "find \"\$d\" -maxdepth 7 -type f 2>/dev/null; done | head -n 900 | " +
                        "while IFS= read -r f; do " +
                        "sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || echo 0); " +
                        "mt=\$(stat -c '%Y' \"\$f\" 2>/dev/null || echo 0); " +
                        "pm=\$(stat -c '%a' \"\$f\" 2>/dev/null || echo ''); " +
                        "ow=\$(stat -c '%u:%g' \"\$f\" 2>/dev/null || echo ''); " +
                        "ctx=\$(ls -Zd \"\$f\" 2>/dev/null | awk '{print \$1}'); " +
                        "printf 'SNAP|%s|%s|%s|%s|%s|%s\\n' \"\$sz\" \"\$mt\" \"\$pm\" \"\$ow\" \"\$ctx\" \"\$f\"; done"
                )
            } else {
                // Exclude noisy Chromium/ART cache dirs inside /data/data/<pkg> so key/config changes stand out clearly
                sb.appendLine(
                    "if [ -d $rSq ]; then " +
                        "find $rSq -maxdepth 7 \\( -name 'app_webview' -o -name 'code_cache' -o -name 'oat' -o -name 'lib' -o -name 'http' -o -name 'textures' -o -name 'sounds' \\) -prune -o -type f -print 2>/dev/null | head -n 900 | " +
                        "while IFS= read -r f; do " +
                        "sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || echo 0); " +
                        "mt=\$(stat -c '%Y' \"\$f\" 2>/dev/null || echo 0); " +
                        "pm=\$(stat -c '%a' \"\$f\" 2>/dev/null || echo ''); " +
                        "ow=\$(stat -c '%u:%g' \"\$f\" 2>/dev/null || echo ''); " +
                        "ctx=\$(ls -Zd \"\$f\" 2>/dev/null | awk '{print \$1}'); " +
                        "printf 'SNAP|%s|%s|%s|%s|%s|%s\\n' \"\$sz\" \"\$mt\" \"\$pm\" \"\$ow\" \"\$ctx\" \"\$f\"; done; fi"
                )
            }
        }
        val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 15L)
        val map = LinkedHashMap<String, WatchSnap>()
        for (line in out.lines()) {
            if (!line.startsWith("SNAP|")) continue
            val parts = line.split('|', limit = 7)
            if (parts.size < 7) continue
            val sz = parts[1].trim().toLongOrNull() ?: 0L
            val mt = parts[2].trim().toLongOrNull() ?: 0L
            val pm = parts[3].trim()
            val ow = parts[4].trim()
            val se = parts[5].trim()
            val path = parts[6]
            if (path.isNotBlank()) {
                map[path] = WatchSnap(sz, mt, pm, ow, se)
            }
        }
        return map
    }

    private fun readTinyPreview(path: String, size: Long): String {
        if (size <= 0L) return "(empty 0B)"
        if (size > 4096L) return "(${size}B)"
        val raw = RobloxInspector.execRoot(
            "head -c 160 ${sq(path)} 2>/dev/null | tr '\\000-\\010\\013\\014\\016-\\037' '?'",
            timeoutSec = 3L
        ).replace("\r", "").replace("\n", "\\n").trim()
        return if (raw.isEmpty()) "(binary ${size}B)" else raw.take(120)
    }

    fun watchStart(ctx: Context, pkg: String): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root (su) required for live file watcher.")
        }
        watchStopInternal(logStop = false)
        val target = pkg.trim().ifBlank { "ALL" }
        if (target != "ALL" && target !in RobloxInspector.deltaPackages(ctx) &&
            !(target == "com.roblox.client" && RobloxInspector.hasDeltaBase(ctx))) {
            return mapOf("ok" to false, "error" to "Only Delta folders are supported.")
        }
        val roots = buildWatchRoots(target)
        val snap = scanSnapshotForRoots(roots, target)
        watchSnapshot.clear()
        watchSnapshot.putAll(snap)
        watchTargetPkg = target
        watchRoots = roots
        watchTrackedCount = snap.size
        watchActive = true

        appendWatchLog(
            "WATCH",
            "Watching ${snap.size} files in [${roots.joinToString(", ")}]. Now leave File Manager, go into Roblox/Delta, enter your key manually, then come back here!",
            "WATCH"
        )

        snap.entries
            .filter { (p, _) ->
                val l = p.lowercase()
                l.contains("license") || l.endsWith("/key") || (l.contains("delta") && l.contains("cache"))
            }
            .take(15)
            .forEach { (p, s) ->
                appendWatchLog(
                    "EXIST",
                    "$p\n${s.size}B | ${s.perms} | ${s.owner} | ${s.seLinux}\n-> ${readTinyPreview(p, s.size)}",
                    "INFO",
                    p
                )
            }

        val exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        watchExec = exec
        exec.scheduleWithFixedDelay({
            if (!watchActive) return@scheduleWithFixedDelay
            if (!watchPollBusy.compareAndSet(false, true)) return@scheduleWithFixedDelay
            try {
                pollWatchDiffInternal()
            } catch (_: Throwable) {
            } finally {
                watchPollBusy.set(false)
            }
        }, 2L, 2L, java.util.concurrent.TimeUnit.SECONDS)

        return watchGetState()
    }

    private fun pollWatchDiffInternal() {
        if (!watchActive) return
        val next = scanSnapshotForRoots(watchRoots, watchTargetPkg)
        watchTrackedCount = next.size

        for ((path, cur) in next) {
            val prev = watchSnapshot[path]
            if (prev == null) {
                val prevTxt = readTinyPreview(path, cur.size)
                appendWatchLog(
                    "+NEW",
                    "$path\n0B -> ${cur.size}B | ${cur.perms} | ${cur.owner} | ${cur.seLinux}\n-> $prevTxt",
                    "CREATED",
                    path
                )
            } else if (prev.size != cur.size || prev.mtime != cur.mtime || prev.perms != cur.perms || prev.owner != cur.owner) {
                val isPermsOnly = prev.size == cur.size && prev.mtime == cur.mtime
                val kind = if (isPermsOnly) "PERMS" else "MODIFIED"
                val tag = if (isPermsOnly) "~PRM" else "~MOD"
                val detail = if (isPermsOnly) {
                    "${prev.perms} ${prev.owner} -> ${cur.perms} ${cur.owner}"
                } else {
                    readTinyPreview(path, cur.size)
                }
                appendWatchLog(
                    tag,
                    "$path\n${prev.size}B -> ${cur.size}B | ${cur.perms} | ${cur.owner} | ${cur.seLinux}\n-> $detail",
                    kind,
                    path
                )
            }
        }
        for ((path, prev) in watchSnapshot) {
            if (!next.containsKey(path)) {
                appendWatchLog(
                    "-DEL",
                    "$path\n${prev.size}B -> 0B | ${prev.perms} | ${prev.owner}\n-> (deleted)",
                    "DELETED",
                    null
                )
            }
        }
        watchSnapshot.clear()
        watchSnapshot.putAll(next)
    }

    fun watchGetState(): Map<String, Any?> {
        val logsCopy = synchronized(watchLogs) { watchLogs.toList() }
        return mapOf(
            "ok" to true,
            "active" to watchActive,
            "target" to watchTargetPkg.ifBlank { "ALL" },
            "trackedCount" to watchTrackedCount,
            "logs" to logsCopy
        )
    }

    fun watchClearLogs(): Map<String, Any?> {
        synchronized(watchLogs) { watchLogs.clear() }
        return watchGetState()
    }

    private fun watchStopInternal(logStop: Boolean) {
        watchActive = false
        runCatching { watchExec?.shutdownNow() }
        watchExec = null
        watchSnapshot.clear()
        if (logStop) {
            appendWatchLog("STOP", "Stopped background file watcher.", "INFO")
        }
    }

    fun watchStop(): Map<String, Any?> {
        watchStopInternal(logStop = true)
        return watchGetState()
    }

    fun watchPoll(ctx: Context): Map<String, Any?> = watchGetState()

    fun inspectCloneKeys(ctx: Context, pkg: String): Map<String, Any?> {
        if (pkg.trim() !in listOf("", "ALL") && pkg.trim() !in RobloxInspector.deltaPackages(ctx) &&
            !(pkg.trim() == "com.roblox.client" && RobloxInspector.hasDeltaBase(ctx))) {
            return mapOf("ok" to false, "error" to "Only Delta folders are supported.")
        }
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root (su) required.")
        }
        val target = pkg.trim().ifBlank { "ALL" }
        val roots = buildWatchRoots(target)
        val snap = scanSnapshotForRoots(roots, target)
        val hits = snap.entries
            .filter { (p, _) ->
                val l = p.lowercase()
                l.contains("licen") || l.contains("/cache/") || l.contains("plato") ||
                    l.contains("auth") || l.contains("token") || l.endsWith("/key") || l.contains("delta") && l.endsWith(".txt")
            }
            .take(40)
            .map { (p, s) ->
                mapOf(
                    "path" to p,
                    "size" to s.size,
                    "perms" to s.perms,
                    "owner" to s.owner,
                    "seLinux" to s.seLinux,
                    "preview" to readTinyPreview(p, s.size)
                )
            }
        return mapOf("ok" to true, "target" to target, "totalFiles" to snap.size, "hits" to hits)
    }

    fun applyManualKeyToClone(ctx: Context, rawKey: String): Map<String, Any?> {
        val cleanKey = rawKey.filterNot { it.isWhitespace() }
        if (cleanKey.length < 4) {
            return mapOf("ok" to false, "message" to "Key is too short (min 4 characters).")
        }
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "message" to "Root (su) required.")
        }
        val res = DeltaCloneStorage.sync(ctx, dashboardKey = cleanKey, scanLegacy = true)
        val ok = res.warning.isEmpty()
        return mapOf(
            "ok" to ok,
            "keyApplied" to res.keyApplied,
            "message" to if (ok) "Applied key (${cleanKey.take(10)}...) to Master + all detected clones!" else res.warning,
            "missingKeys" to res.missingKeys.toList(),
            "keyErrors" to res.keyErrors.toList()
        )
    }
}
