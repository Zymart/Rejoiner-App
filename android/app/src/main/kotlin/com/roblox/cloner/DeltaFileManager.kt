package com.roblox.cloner

import android.content.Context
import java.io.File

/**
 * Built-in Root-powered Delta File Manager for ReLife.
 * Gives full control over:
 *  1) ReLife Shared Master (ctx.noBackupFilesDir/relife_shared_delta)
 *  2) Original Shared Delta (/data/media/0/Delta or /storage/emulated/0/Delta) when present
 *  3) Every installed Roblox/Delta clone's Android/data/<pkg>/files folder
 *
 * All writes under /data/media/* inherit the parent directory's owner (media_rw / ext_data_rw)
 * and use chmod 660 so Android 10 sdcardfs and Android 11-15 FUSE never hit EACCES.
 */
object DeltaFileManager {
    private const val MAX_READ_BYTES = 256 * 1024 // 256 KB text cap

    private fun masterDir(ctx: Context): File = File(ctx.noBackupFilesDir, "relife_shared_delta").apply {
        File(this, "autoexecute").mkdirs()
    }

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun allowedRoots(ctx: Context): List<String> {
        val mPath = masterDir(ctx).canonicalPath.trimEnd('/')
        val roots = mutableListOf(
            mPath,
            "/data/media/0/Delta",
            "/data/media/0/delta",
            "/storage/emulated/0/Delta",
            "/storage/emulated/0/delta",
            "/data/media/0/Android/data/com.roblox.",
            "/storage/emulated/0/Android/data/com.roblox."
        )
        return roots
    }

    private fun isProtectedRoot(ctx: Context, cleanPath: String): Boolean {
        val mPath = masterDir(ctx).canonicalPath.trimEnd('/')
        val p = cleanPath.trimEnd('/')
        if (p == mPath || p == "$mPath/autoexecute") return true
        if (p == "/data/media/0/Delta" || p == "/data/media/0/delta" ||
            p == "/storage/emulated/0/Delta" || p == "/storage/emulated/0/delta"
        ) return true
        if (Regex("""^/(data/media/0|storage/emulated/0)/Android/data/com\.roblox\.[A-Za-z0-9_]+(/files)?$""").matches(p)) {
            return true
        }
        return false
    }

    private fun sanitizePath(ctx: Context, raw: String): String? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        val parts = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) return null
        val normalized = "/" + parts.joinToString("/")
        val roots = allowedRoots(ctx)
        val ok = roots.any { root ->
            if (root.endsWith(".")) {
                normalized.startsWith(root)
            } else {
                normalized == root || normalized.startsWith("$root/")
            }
        }
        return if (ok) normalized else null
    }

    private fun isInsideMaster(ctx: Context, cleanPath: String): Boolean {
        val mPath = masterDir(ctx).canonicalPath.trimEnd('/')
        return cleanPath == mPath || cleanPath.startsWith("$mPath/")
    }

    fun getOverview(ctx: Context): Map<String, Any?> {
        val rootOk = RobloxInspector.isRootAvailable()
        val mDir = masterDir(ctx)
        val mAuto = File(mDir, "autoexecute")
        val mLicense = File(mDir, "license")
        val masterScripts = mAuto.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()

        val rawClones = RobloxInspector.listInstalledClones(ctx).toMutableList()
        if (rawClones.none { it["pkg"] == "com.roblox.client" }) {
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
        var originalSharedLicense = ""
        var originalSharedHasLicense = false
        var originalSharedAutoCount = 0
        val cloneMeta = mutableMapOf<String, Map<String, String>>()

        if (rootOk) {
            val sb = StringBuilder()
            sb.appendLine("if [ -d /data/media/0 ]; then SROOT=/data/media/0; else SROOT=/storage/emulated/0; fi")
            sb.appendLine("DROOT=\"\$SROOT/Android/data\"")
            // Probe original Shared Delta
            sb.appendLine(
                "for sd in \"\$SROOT/Delta\" \"\$SROOT/delta\"; do " +
                    "if [ -d \"\$sd\" ] && [ ! -L \"\$sd\" ]; then " +
                    "au=''; lc=''; hl=0; ac=0; " +
                    "for a in \"\$sd\"/[Aa]uto[Ee]xecute; do [ -d \"\$a\" ] && au=\"\$a\" && break; done; " +
                    "if [ -n \"\$au\" ]; then ac=\$(ls -1A \"\$au\" 2>/dev/null | wc -l | tr -d ' '); fi; " +
                    "for c in \"\$sd\"/[Ii]nternals/[Cc]ache \"\$sd\"/[Ee]xternals/[Ii]nternals/[Cc]ache; do " +
                    "if [ -d \"\$c\" ]; then lc=\"\$c/license\"; [ -s \"\$lc\" ] && hl=1; break; fi; done; " +
                    "echo \"SHARED|\$sd|\$au|\$lc|\$hl|\$ac\"; break; fi; done"
            )
            // Probe each installed clone in one batched root pass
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
                if (cols.firstOrNull() == "SHARED" && cols.size >= 6) {
                    hasOriginalShared = true
                    originalSharedPath = cols[1]
                    originalSharedAuto = cols[2]
                    originalSharedLicense = cols[3]
                    originalSharedHasLicense = cols[4] == "1"
                    originalSharedAutoCount = cols[5].toIntOrNull() ?: 0
                } else if (cols.firstOrNull() == "CLONE" && cols.size >= 9) {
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
            "hasOriginalSharedDelta" to hasOriginalShared,
            "originalSharedPath" to originalSharedPath,
            "originalSharedAutoPath" to originalSharedAuto,
            "originalSharedLicensePath" to originalSharedLicense,
            "originalSharedHasLicense" to originalSharedHasLicense,
            "originalSharedAutoCount" to originalSharedAutoCount,
            "masterPath" to mDir.canonicalPath,
            "masterAutoPath" to mAuto.canonicalPath,
            "masterLicensePath" to mLicense.canonicalPath,
            "masterHasLicense" to (mLicense.exists() && mLicense.length() > 0L),
            "masterScripts" to masterScripts,
            "clones" to cloneRows
        )
    }

    fun listDir(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = sanitizePath(ctx, rawPath)
            ?: return mapOf("ok" to false, "error" to "Path outside allowed Delta folders.", "entries" to emptyList<Any>())

        if (isInsideMaster(ctx, clean)) {
            val dir = File(clean)
            if (!dir.exists() || !dir.isDirectory) {
                return mapOf("ok" to false, "error" to "Folder not found.", "path" to clean, "entries" to emptyList<Any>())
            }
            val list = (dir.listFiles() ?: emptyArray())
                .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .map { f ->
                    mapOf(
                        "name" to f.name,
                        "path" to f.canonicalPath,
                        "isDir" to f.isDirectory,
                        "size" to if (f.isFile) f.length() else 0L,
                        "modifiedSec" to (f.lastModified() / 1000L)
                    )
                }
            return mapOf("ok" to true, "path" to clean, "entries" to list)
        }

        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required to browse Android/data.", "path" to clean, "entries" to emptyList<Any>())
        }

        val p = sq(clean)
        val cmd =
            "if [ ! -d $p ]; then echo 'ERR_NOT_DIR'; exit 0; fi; " +
                "for f in $p/* $p/.[!.]* $p/..?*; do " +
                "[ -e \"\$f\" ] || continue; " +
                "name=\"\${f##*/}\"; " +
                "if [ -d \"\$f\" ]; then t=D; sz=0; else t=F; sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || wc -c < \"\$f\" 2>/dev/null || echo 0); fi; " +
                "mt=\$(stat -c '%Y' \"\$f\" 2>/dev/null || echo 0); " +
                "printf '%s|%s|%s|%s\\n' \"\$t\" \"\$sz\" \"\$mt\" \"\$name\"; " +
                "done"
        val out = RobloxInspector.execRoot(cmd, timeoutSec = 8L)
        if (out.trim() == "ERR_NOT_DIR") {
            return mapOf("ok" to false, "error" to "Folder not found.", "path" to clean, "entries" to emptyList<Any>())
        }
        val entries = mutableListOf<Map<String, Any?>>()
        for (line in out.lines()) {
            val idx1 = line.indexOf('|')
            if (idx1 <= 0) continue
            val idx2 = line.indexOf('|', idx1 + 1)
            if (idx2 <= 0) continue
            val idx3 = line.indexOf('|', idx2 + 1)
            if (idx3 <= 0) continue
            val type = line.substring(0, idx1)
            val size = line.substring(idx1 + 1, idx2).trim().toLongOrNull() ?: 0L
            val mtime = line.substring(idx2 + 1, idx3).trim().toLongOrNull() ?: 0L
            val name = line.substring(idx3 + 1)
            if (name.isEmpty() || name == "." || name == "..") continue
            entries.add(
                mapOf(
                    "name" to name,
                    "path" to "${clean.trimEnd('/')}/$name",
                    "isDir" to (type == "D"),
                    "size" to size,
                    "modifiedSec" to mtime
                )
            )
        }
        entries.sortWith(compareByDescending<Map<String, Any?>> { it["isDir"] == true }.thenBy { it["name"].toString().lowercase() })
        return mapOf("ok" to true, "path" to clean, "entries" to entries)
    }

    fun readFile(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = sanitizePath(ctx, rawPath)
            ?: return mapOf("ok" to false, "error" to "Path outside allowed Delta folders.")

        if (isInsideMaster(ctx, clean)) {
            val f = File(clean)
            if (!f.exists() || !f.isFile) {
                return mapOf("ok" to true, "path" to clean, "content" to "", "size" to 0L, "exists" to false)
            }
            if (f.length() > MAX_READ_BYTES) {
                return mapOf("ok" to false, "error" to "File is too large to edit (>256 KB).")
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
                "TOO_BIG" -> mapOf("ok" to false, "error" to "File is too large to edit (>256 KB).")
                "OK" -> mapOf("ok" to true, "path" to clean, "content" to tmp.readText(Charsets.UTF_8), "size" to tmp.length(), "exists" to true)
                else -> mapOf("ok" to false, "error" to "Could not read file.")
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun writeFile(ctx: Context, rawPath: String, content: String): Map<String, Any?> {
        val clean = sanitizePath(ctx, rawPath)
            ?: return mapOf("ok" to false, "error" to "Path outside allowed Delta folders.")

        if (isInsideMaster(ctx, clean)) {
            val f = File(clean)
            return runCatching {
                f.parentFile?.mkdirs()
                f.writeText(content, Charsets.UTF_8)
                // If user edited ReLife Shared Master license directly, sync key to all clones too!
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
            return mapOf("ok" to false, "error" to "Root access required to write this file.")
        }
        val tmp = File.createTempFile("relife_fm_write_", ".tmp", ctx.cacheDir)
        return try {
            tmp.writeText(content, Charsets.UTF_8)
            val src = sq(tmp.absolutePath)
            val dst = sq(clean)
            val parent = sq(clean.substringBeforeLast('/'))
            val cmd =
                "if [ ! -d $parent ]; then echo 'NO_PARENT'; exit 0; fi; " +
                    "if [ -L $dst ]; then echo 'SYMLINK'; exit 0; fi; " +
                    "cat $src > $dst 2>/dev/null || { echo 'WRITE_ERR'; exit 0; }; " +
                    "case $dst in /data/media/*) " +
                    "owner=\$(stat -c '%u:%g' $parent 2>/dev/null) || owner=''; " +
                    "[ -n \"\$owner\" ] && chown \"\$owner\" $dst 2>/dev/null || :; " +
                    "chmod 660 $dst 2>/dev/null || : ;; " +
                    "*) chmod 644 $dst 2>/dev/null || : ;; esac; " +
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

    fun deletePath(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = sanitizePath(ctx, rawPath)
            ?: return mapOf("ok" to false, "error" to "Path outside allowed Delta folders.")
        if (isProtectedRoot(ctx, clean)) {
            return mapOf("ok" to false, "error" to "Cannot delete a protected Delta root folder.")
        }
        if (isInsideMaster(ctx, clean)) {
            val f = File(clean)
            val ok = runCatching { f.deleteRecursively() }.getOrDefault(false)
            return mapOf("ok" to ok, "message" to if (ok) "Deleted ${f.name}" else "Delete failed.")
        }
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required.")
        }
        val p = sq(clean)
        val out = RobloxInspector.execRoot("rm -rf $p 2>/dev/null && echo OK || echo ERR", timeoutSec = 8L).trim()
        return if (out == "OK") {
            mapOf("ok" to true, "message" to "Deleted ${clean.substringAfterLast('/')}")
        } else {
            mapOf("ok" to false, "error" to "Could not delete target.")
        }
    }

    fun createDir(ctx: Context, rawPath: String): Map<String, Any?> {
        val clean = sanitizePath(ctx, rawPath)
            ?: return mapOf("ok" to false, "error" to "Path outside allowed Delta folders.")
        if (isInsideMaster(ctx, clean)) {
            val ok = File(clean).mkdirs()
            return mapOf("ok" to ok, "path" to clean, "message" to if (ok) "Folder created" else "Could not create folder")
        }
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "error" to "Root access required.")
        }
        val dst = sq(clean)
        val parent = sq(clean.substringBeforeLast('/'))
        val out = RobloxInspector.execRoot(
            "mkdir -p $dst 2>/dev/null || { echo ERR; exit 0; }; " +
                "case $dst in /data/media/*) " +
                "owner=\$(stat -c '%u:%g' $parent 2>/dev/null) || owner=''; " +
                "[ -n \"\$owner\" ] && chown \"\$owner\" $dst 2>/dev/null || :; " +
                "chmod 770 $dst 2>/dev/null || : ;; esac; " +
                "echo OK",
            timeoutSec = 6L
        ).trim()
        return if (out == "OK") {
            mapOf("ok" to true, "path" to clean, "message" to "Folder created")
        } else {
            mapOf("ok" to false, "error" to "Could not create folder.")
        }
    }

    /**
     * Syncs the Delta key, Setup Rejoiner scripts, AND any custom user scripts inside
     * ReLife Shared Master's autoexecute/ folder to every detected clone folder + original Shared Delta.
     */
    fun syncAllNow(ctx: Context): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "message" to "Root access required to sync clone folders.")
        }
        val mDir = masterDir(ctx)
        val mLicense = File(mDir, "license")
        val masterKey = if (mLicense.exists()) mLicense.readText().trim() else ""
        val storageRes = DeltaCloneStorage.sync(ctx, dashboardKey = masterKey, scanLegacy = true)

        // Also copy any custom user-added scripts from relife_shared_delta/autoexecute/ (excluding relife_*.lua)
        val customFiles = File(mDir, "autoexecute").listFiles()
            ?.filter { it.isFile && !it.name.startsWith("relife_") && it.length() <= MAX_READ_BYTES }
            ?: emptyList()
        var customSynced = 0
        if (customFiles.isNotEmpty()) {
            val overview = getOverview(ctx)
            val targetDirs = mutableListOf<String>()
            val origAuto = overview["originalSharedAutoPath"]?.toString().orEmpty()
            if (origAuto.isNotBlank()) targetDirs.add(origAuto)
            @Suppress("UNCHECKED_CAST")
            val clones = overview["clones"] as? List<Map<String, Any?>> ?: emptyList()
            for (c in clones) {
                val auto = c["autoexecutePath"]?.toString().orEmpty()
                if (auto.isNotBlank()) targetDirs.add(auto)
            }
            if (targetDirs.isNotEmpty()) {
                val sb = StringBuilder()
                for (dir in targetDirs.distinct()) {
                    val dSq = sq(dir)
                    for (cf in customFiles) {
                        val safeName = cf.name.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                        val dst = "$dir/$safeName"
                        val dstSq = sq(dst)
                        val srcSq = sq(cf.absolutePath)
                        sb.appendLine(
                            "if [ -d $dSq ] && [ ! -L $dstSq ]; then " +
                                "cat $srcSq > $dstSq 2>/dev/null && (" +
                                "case $dstSq in /data/media/*) " +
                                "o=\$(stat -c '%u:%g' $dSq 2>/dev/null) || o=''; " +
                                "[ -n \"\$o\" ] && chown \"\$o\" $dstSq 2>/dev/null || :; " +
                                "chmod 660 $dstSq 2>/dev/null || : ;; esac) && echo C_OK; fi"
                        )
                    }
                }
                val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
                customSynced = out.lines().count { it.trim() == "C_OK" }
            }
        }

        val warn = storageRes.warning
        val msg = when {
            warn.isNotEmpty() -> warn
            customSynced > 0 -> "Synced Delta key, Setup Rejoiner & $customSynced custom script copy(s)!"
            else -> "Synced Delta key & Setup Rejoiner scripts to all detected clones!"
        }
        return mapOf(
            "ok" to warn.isEmpty(),
            "message" to msg,
            "missingKeys" to storageRes.missingKeys.toList(),
            "keyApplied" to storageRes.keyApplied
        )
    }
}
