package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One serialized pass for settings changes, monitor ticks and dashboard submissions. */
object DeltaCloneStorage {
    data class Result(
        val warning: String = "",
        val missingKeys: Set<String> = emptySet(),
        val keyConflicts: Set<String> = emptySet(),
        val keyErrors: Set<String> = emptySet(),
        val scriptErrors: Set<String> = emptySet(),
        val keyApplied: Boolean = false
    )

    private val packageName = Regex("[A-Za-z0-9_]+([.][A-Za-z0-9_]+)+")
    private val receipt = Regex("""[A-Za-z0-9_.]+:(gloop(/gloop)?|Delta(/gloop(/gloop)?)?|[.])/(([Ee]xternals?(/[Ii]nternals?)?|[Ii]nternals?)/)?[Cc]ache""")

    // A clone can create Autoexecute and Cache at different points during startup.
    // Share one bounded set of retries across launches. Each pass reloads the saved
    // settings and the installed packages, even for clones that are still signed out.
    private val checks = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var pending = emptyList<ScheduledFuture<*>>()

    fun cancelLaunchChecks() = synchronized(checks) {
        pending.forEach { it.cancel(false) }
        pending = emptyList()
    }

    fun checkAfterLaunch(ctx: Context) = synchronized(checks) {
        val app = ctx.applicationContext
        cancelLaunchChecks()
        pending = listOf(4L, 22L, 90L).map { seconds ->
            checks.schedule(Runnable { sync(app, scanLegacy = true) }, seconds, TimeUnit.SECONDS)
        }
    }

    // Delivery data stays outside the shared ReLife config and Android backups.
    private fun stateFile(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "delta-delivery.json"))

    private fun readState(file: AtomicFile): JSONObject = try {
        JSONObject(String(file.readFully(), Charsets.UTF_8))
    } catch (_: org.json.JSONException) {
        JSONObject()
    } catch (_: java.io.FileNotFoundException) {
        JSONObject()
    }

    @Synchronized
    fun clearKey(ctx: Context) {
        stateFile(ctx).delete()
        AtomicFile(File(ctx.noBackupFilesDir, "buang-import.json")).delete()
        runCatching { File(ctx.noBackupFilesDir, "relife_shared_delta/license").delete() }
        DeltaKeyHelper.clearAutoEnterHistory()
    }

    @Synchronized
    fun getSavedKey(ctx: Context): String {
        val stateKey = readState(stateFile(ctx)).optString("key").trim()
        if (stateKey.length >= 4) return stateKey
        val masterLicense = File(ctx.noBackupFilesDir, "relife_shared_delta/license")
        return runCatching {
            if (masterLicense.exists()) masterLicense.readText().trim() else ""
        }.getOrDefault("")
    }

    @Synchronized
    fun savedScriptKeys(ctx: Context): List<String> {
        val keys = readState(stateFile(ctx)).optJSONObject("scriptKeys") ?: return emptyList()
        return listOf("buang", "nousigi").filter { ScriptLoader.validKey(keys.optString(it)) }
    }

    @Synchronized
    fun updateScriptKeys(ctx: Context, edits: Map<*, *>) {
        if (edits.isEmpty()) return
        require(LicenseManager.isLicensedInSession())
        val file = stateFile(ctx)
        val state = readState(file)
        val keys = state.optJSONObject("scriptKeys") ?: JSONObject()
        for ((id, value) in edits) {
            require(id is String && ScriptLoader.acceptsKey(id) && value is String)
            if (value.isEmpty()) {
                keys.remove(id)
            } else {
                require(ScriptLoader.validKey(value))
                keys.put(id, value)
            }
        }
        save(file, state.put("scriptKeys", keys))
        if (edits.containsKey("buang")) AtomicFile(File(ctx.noBackupFilesDir, "buang-import.json")).delete()
    }

    @Suppress("DEPRECATION")
    private fun isReLifeClone(ctx: Context, pkg: String): Boolean = runCatching {
        val cert = ctx.assets.open("cloner_cert.der").use { it.readBytes() }
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            pm.hasSigningCertificate(pkg, cert, PackageManager.CERT_INPUT_RAW_X509)
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
                ?.any { it.toByteArray().contentEquals(cert) } == true
        }
    }.getOrDefault(false)

    private fun save(file: AtomicFile, state: JSONObject) {
        val stream = file.startWrite()
        try {
            stream.write(state.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized
    fun sync(
        ctx: Context,
        installed: List<Map<String, Any?>>? = null,
        dashboardKey: String = "",
        scanLegacy: Boolean = false
    ): Result {
        val staged = mutableListOf<File>()
        return try {
            fun stage(content: String): String {
                val file = File.createTempFile("relife_", ".tmp", ctx.cacheDir)
                staged.add(file)
                file.writeText(content)
                return file.absolutePath
            }

            val file = stateFile(ctx)
            val state = readState(file)
            val scriptKeys = state.optJSONObject("scriptKeys")
            val submitted = dashboardKey.filterNot { it.isWhitespace() }
            if (submitted.length >= 4 && submitted != state.optString("key")) {
                state.put("key", submitted)
                state.remove("delivered")
                save(file, state)
                DeltaKeyHelper.clearAutoEnterHistory()
            }
            if (!RobloxInspector.isRootAvailable()) return Result("Clone file sync requires root access.")
            val key = state.optString("key")
            val keyPath = if (key.isEmpty()) "" else stage(key)
            val replaceAll = submitted.isNotEmpty() && submitted == key
            if (replaceAll) DeltaKeyHelper.clearAutoEnterHistory()

            // Maintain ReLife's built-in Shared Master store (source of truth for all existing
            // and newly spawned clone folders when no built-in /sdcard/Delta shared folder exists).
            val masterDir = File(ctx.noBackupFilesDir, "relife_shared_delta")
            val masterAutoDir = File(masterDir, "autoexecute")
            val masterWorkspaceDir = File(masterDir, "workspace")
            runCatching {
                masterAutoDir.mkdirs()
                masterWorkspaceDir.mkdirs()
                val masterLicense = File(masterDir, "license")
                if (key.isNotEmpty()) {
                    if (!masterLicense.exists() || masterLicense.readText() != key) {
                        masterLicense.writeText(key)
                    }
                }
            }

            // Reload under the same lock so an older monitor tick cannot undo a more recent save.
            val cfg = RejoinerEngine.loadConfig(ctx)
            val shared = cfg.sharedScripts
            fun scriptFor(pkg: String) = if (cfg.scriptMode == "different") cfg.perCloneScripts[pkg] ?: shared else shared
            val rawClones = (installed ?: RobloxInspector.listInstalledClones(ctx)).toMutableList()
            // Also include uncloned base com.roblox.client if installed so users running base Delta get AutoExecute too.
            if (rawClones.none { it["pkg"] == "com.roblox.client" } && RobloxInspector.hasDeltaBase(ctx)) {
                runCatching {
                    ctx.packageManager.getApplicationInfo("com.roblox.client", 0)
                    rawClones.add(
                        mapOf(
                            "pkg" to "com.roblox.client",
                            "isDelta" to true,
                            "isClonedByUs" to false
                        )
                    )
                }
            }
            val clones = rawClones.filter { it["isDelta"] == true }
            if (clones.isEmpty()) return Result()
            val loaders = mutableMapOf<String, String>()
            val cmd = StringBuilder(ctx.assets.open("sync_clone_storage.sh").bufferedReader().use { it.readText() }
                .replace("\r\n", "\n")).appendLine()
            // Prefer real ext4/f2fs /data/media/0/Android/data over FUSE-isolated /storage/emulated/0/Android/data
            // so Android 11-15 UGPhone/Seaphone root shells ALWAYS see every clone's Autoexecute folder!
            cmd.appendLine("if [ -d /data/media/0/Android/data ]; then data_root=/data/media/0/Android/data; else data_root=/storage/emulated/0/Android/data; fi")
            cmd.appendLine("replace_all=${if (replaceAll) 1 else 0}")
            cmd.appendLine("license_only=0")
            cmd.appendLine("scan_legacy=${if (scanLegacy) 1 else 0}")
            if (scanLegacy) {
                cmd.appendLine("rm -f '/data/media/0/Delta/Autoexecute/relife_selected_script.lua' '/storage/emulated/0/Delta/Autoexecute/relife_selected_script.lua' 2>/dev/null || :")
            }
            // Build the full shared script selection (including keyed Buang/Nousigi, 00_relife_antilag.lua,
            // BigFroot, HinaHub, and Custom scripts) for UGPhone & other cloud phones that use a shared
            // /sdcard/Delta folder, as well as ReLife's built-in Shared Master mirror.
            val sharedSelection = if (cfg.scriptMode != "different" || shared.scripts.values.any { it }) {
                shared
            } else {
                cfg.perCloneScripts.values.firstOrNull { it.scripts.values.any { en -> en } } ?: shared
            }
            val sharedDeltaFiles = linkedMapOf<String, String>()
            for ((id, enabled) in sharedSelection.scripts) {
                if (!enabled) continue
                val content = if (id == "custom") {
                    ScriptLoader.buildCustom(true, sharedSelection.customScript)
                } else {
                    val scriptKey = if (ScriptLoader.acceptsKey(id)) scriptKeys?.optString(id).orEmpty() else ""
                    ScriptLoader.build(id, true, scriptKey)
                } ?: continue
                sharedDeltaFiles[id] = loaders.getOrPut(content) { stage(content) }
            }
            val sharedSrc = sharedDeltaFiles.values.joinToString(",")
            val sharedIds = sharedDeltaFiles.keys.joinToString(",")
            // Mirror current Setup Rejoiner scripts into ReLife Shared Master store.
            runCatching {
                val activeIds = mutableSetOf<String>()
                for ((id, enabled) in sharedSelection.scripts) {
                    if (!enabled) continue
                    val content = if (id == "custom") {
                        ScriptLoader.buildCustom(true, sharedSelection.customScript)
                    } else {
                        val scriptKey = if (ScriptLoader.acceptsKey(id)) scriptKeys?.optString(id).orEmpty() else ""
                        ScriptLoader.build(id, true, scriptKey)
                    } ?: continue
                    activeIds.add(id)
                    val target = File(masterAutoDir, ScriptLoader.fileName(id))
                    if (!target.exists() || target.readText() != content) target.writeText(content)
                }
                masterAutoDir.listFiles()?.forEach { f ->
                    val name = f.name
                    if (name == "00_relife_antilag.lua") {
                        if ("antilag" !in activeIds) f.delete()
                    } else if (name.startsWith("relife_") && name.endsWith(".lua")) {
                        val id = name.removePrefix("relife_").removeSuffix(".lua")
                        if (id !in activeIds) f.delete()
                    }
                }
            }
            // UGPhone / shared-folder cloud phones: prefer /storage/emulated/0 when /storage/emulated/0/Delta
            // exists so writes go through FUSE and Delta sees script/key updates immediately (no stale FUSE cache).
            // SeaPhone / Redfinger / VSPhone have no shared Delta folder, so sync_shared_delta is a fast no-op
            // and all syncing routes through Android/data/<pkg>/files/... below.
            cmd.appendLine(
                "if [ -d /storage/emulated/0/Delta ] || [ -d /storage/emulated/0/delta ]; then shared_root=/storage/emulated/0; " +
                    "elif [ -d /data/media/0/Delta ] || [ -d /data/media/0/delta ]; then shared_root=/data/media/0; " +
                    "else shared_root=/storage/emulated/0; fi"
            )
            cmd.appendLine("sync_shared_delta \"\$shared_root\" '$sharedSrc' '$keyPath' '$sharedIds'")
            val keySkipped = mutableSetOf<String>()
            // Package names alone do not establish that two clones belong to the
            // same installation family. Never transfer a file between signers.
            val families = mutableListOf<MutableMap<String, String>>()
            for (clone in clones) {
                val pkg = clone["pkg"] as? String ?: continue
                if (!packageName.matches(pkg)) continue
                val eligible = clone["isDelta"] == true
                val selection = scriptFor(pkg)
                // Each entry has its own key and staged file. Pass only allowlisted IDs and
                // app-private paths to the shell. Reconcile the whole selection in one pass.
                val trusted by lazy { clone["isClonedByUs"] == true && isReLifeClone(ctx, pkg) }
                val files = linkedMapOf<String, String>()
                for ((id, enabled) in selection.scripts) {
                    if (!enabled) continue
                    val content = if (id == "custom") {
                        ScriptLoader.buildCustom(true, selection.customScript)
                    } else {
                        val scriptKey = if (ScriptLoader.acceptsKey(id)) scriptKeys?.optString(id).orEmpty() else ""
                        val useKey = scriptKey.isEmpty() || trusted
                        if (!useKey) keySkipped.add(pkg)
                        ScriptLoader.build(id, true, if (useKey) scriptKey else "")
                    } ?: continue
                    files[id] = loaders.getOrPut(content) { stage(content) }
                }
                val src = files.values.joinToString(",")
                val loaderId = files.keys.joinToString(",")
                if (!eligible) {
                    cmd.appendLine("sync_clone '$pkg' '$src' '' '$loaderId'")
                    continue
                }
                val family = families.firstOrNull { group ->
                    runCatching {
                        ctx.packageManager.checkSignatures(group.keys.first(), pkg) == PackageManager.SIGNATURE_MATCH
                    }.getOrDefault(false)
                } ?: linkedMapOf<String, String>().also { families.add(it) }
                family[pkg] = "'$pkg' '$src' '$loaderId'"
            }
            for (group in families) {
                cmd.appendLine("sync_family '$keyPath' ${group.values.joinToString(" ")}")
            }
            // Never use a com.roblox.* wildcard. Normal Roblox has no Delta workspace.
            if (masterWorkspaceDir.listFiles()?.isNotEmpty() == true) {
                val workspaces = clones.mapNotNull { it["pkg"] as? String }.filter(packageName::matches)
                    .joinToString(" ") { pkg ->
                        val root = "\"\$data_root\"/$pkg/files"
                        "$root/gloop/external/[Ww]orkspace $root/gloop/gloop/external/[Ww]orkspace $root/[Dd]elta/[Ww]orkspace"
                    }
                val wsSrc = masterWorkspaceDir.absolutePath.replace("'", "'\\''")
                cmd.appendLine("ws_src='$wsSrc'")
                cmd.appendLine(
                    "for w in \"\$shared_root\"/[Dd]elta/[Ww]orkspace \"\$shared_root\"/[Dd]elta/[Ee]xternal/[Ww]orkspace \"\$shared_root\"/[Dd]elta/[Ee]xternals/[Ww]orkspace $workspaces; do " +
                        "[ -d \"\$w\" ] && [ ! -L \"\$w\" ] || continue; " +
                        "cp -rn \"\$ws_src\"/. \"\$w\"/ 2>/dev/null || cp -a \"\$ws_src\"/. \"\$w\"/ 2>/dev/null || :; " +
                        "case \"\$w\" in /data/media/*) " +
                        "ow=\$(stat -c '%u:%g' \"\$w\" 2>/dev/null) || ow=''; " +
                        "case \"\$ow\" in ''|0:0|0:*) ow='1023:1023' ;; esac; " +
                        "chown -R \"\$ow\" \"\$w\" 2>/dev/null || :; " +
                        "find \"\$w\" -type d -exec chmod 775 {} + 2>/dev/null; " +
                        "find \"\$w\" -type f -exec chmod 664 {} + 2>/dev/null; " +
                        "chcon -R u:object_r:media_rw_data_file:s0 \"\$w\" 2>/dev/null || : ;; esac; done"
                )
            }
            cmd.appendLine("echo sync_done")
            val lines = RobloxInspector.execRoot(cmd.toString(), timeoutSec = 15L).lines().toSet()
            if ("sync_done" !in lines) return Result("Clone storage sync timed out. Retrying on the next check.")

            fun values(prefix: String) = lines.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }.toSet()
            val confirmed = values("delivered:").filter { receipt.matches(it) }.toSet()
            val rawMissing = values("missing:")
            val perCloneCaches = values("cache:").filter { it != "shared_delta" }.toSet()
            val missingKeys = if ("shared_delta" in rawMissing && perCloneCaches.isEmpty()) {
                clones.mapNotNull { it["pkg"] as? String }.filter(packageName::matches).toSet()
            } else {
                rawMissing.filter { it != "shared_delta" }.toSet()
            }
            val keyConflicts = values("key_conflict:")
            val scriptErrors = values("script_error:")
            val keyErrors = values("key_error:")
            val errors = scriptErrors + keyErrors
            val warning = when {
                errors.isNotEmpty() -> "Could not update ${errors.size} clone(s). Will retry automatically."
                keySkipped.isNotEmpty() -> "Script key skipped for ${keySkipped.size} unverified clone(s)."
                "legacy_failed" in lines -> "Could not remove the previous shared loader."
                else -> ""
            }
            Result(
                warning = warning,
                missingKeys = missingKeys,
                keyConflicts = keyConflicts,
                keyErrors = keyErrors,
                scriptErrors = scriptErrors,
                keyApplied = replaceAll && confirmed.isNotEmpty() &&
                    keyErrors.isEmpty()
            )
        } catch (_: Exception) {
            Result("Clone storage sync failed. Retrying on the next check.")
        } finally {
            staged.forEach { it.delete() }
        }
    }
}
