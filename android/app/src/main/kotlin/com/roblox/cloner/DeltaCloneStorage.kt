package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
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
        val keyApplied: Boolean = false,
        val licenseReport: String = "",
        val buangReport: String = ""
    )

    private val packageName = Regex("[A-Za-z0-9_]+([.][A-Za-z0-9_]+)+")
    private val receipt = Regex("""[A-Za-z0-9_.]+:(gloop(/gloop)?|Delta|[.])/([Ee]xternals?(/[Ii]nternals?)?|[Ii]nternals?)(/[Cc]ache)?""")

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
        pending = listOf(1L, 4L, 10L, 22L, 45L, 90L).map { seconds ->
            checks.schedule(Runnable { sync(app) }, seconds, TimeUnit.SECONDS)
        }
    }

    // Keep the submitted Delta key out of the public configuration vault and Android backups.
    private fun stateFile(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "delta-delivery.json"))

    @Synchronized
    fun clearKey(ctx: Context) {
        stateFile(ctx).delete()
        BuangKeyFile.clear(ctx)
    }

    @Synchronized
    fun buangFile(ctx: Context, action: String, uri: android.net.Uri? = null): String {
        return try {
            when (action) {
                "forget" -> {
                    BuangKeyFile.clear(ctx)
                    return "Import removed. Existing clone files were kept."
                }
                "import" -> BuangKeyFile.importFile(ctx, requireNotNull(uri))?.let { return it }
                "sync", "status" -> Unit
                else -> return "Unknown file action."
            }
            val active = BuangKeyFile.active(ctx) ?: return "No unexpired Buang file imported."
            val status = "File expires ${active.second}."
            if (action == "status") return status
            val result = sync(ctx, buangOnly = true)
            "$status\n${result.buangReport.ifBlank { result.warning }}"
        } catch (_: Exception) {
            "Could not process the Buang file."
        }
    }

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
        scanLegacy: Boolean = false,
        licenseOnly: Boolean = false,
        buangOnly: Boolean = false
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
            val state = try {
                JSONObject(String(file.readFully(), Charsets.UTF_8))
            } catch (_: org.json.JSONException) {
                // Corrupt saved state must not block discovery of existing files.
                JSONObject()
            } catch (_: java.io.FileNotFoundException) {
                JSONObject()
            }
            val submitted = dashboardKey.filterNot { it.isWhitespace() }
            if (submitted.length >= 4 && submitted != state.optString("key")) {
                state.put("key", submitted)
                state.remove("delivered")
                save(file, state)
            }
            if (!RobloxInspector.isRootAvailable()) return Result("Clone file sync requires root access.")
            val key = state.optString("key")
            val keyPath = if (buangOnly || key.isEmpty()) "" else stage(key)
            val replaceAll = submitted.isNotEmpty() && submitted == key

            // Reload under the same lock so an older monitor tick cannot undo a more recent save.
            val cfg = RejoinerEngine.loadConfig(ctx)
            val shared = RejoinerEngine.CloneScript(cfg.selectedScript, cfg.scriptAutoExecute)
            fun scriptFor(pkg: String) = if (cfg.scriptMode == "different") cfg.perCloneScripts[pkg] ?: shared else shared
            val clones = installed ?: RobloxInspector.listInstalledClones(ctx)
            val loaders = mutableMapOf<String, String>()
            val cmd = StringBuilder(ctx.assets.open("sync_clone_storage.sh").bufferedReader().use { it.readText() }
                .replace("\r\n", "\n")).appendLine()
            cmd.appendLine("data_root=/storage/emulated/0/Android/data")
            cmd.appendLine("replace_all=${if (replaceAll) 1 else 0}")
            cmd.appendLine("license_only=${if (licenseOnly) 1 else 0}")
            cmd.appendLine("scan_legacy=${if (scanLegacy) 1 else 0}")
            if (scanLegacy) {
                cmd.appendLine("rm -f '/storage/emulated/0/Delta/Autoexecute/relife_selected_script.lua' || echo legacy_failed")
            }
            val buang = if (licenseOnly) null else BuangKeyFile.active(ctx)
            val targets = if (buang == null) emptyList() else clones.mapNotNull { clone ->
                val pkg = clone["pkg"] as? String ?: return@mapNotNull null
                if (clone["isClonedByUs"] != true || !packageName.matches(pkg)) return@mapNotNull null
                val choice = scriptFor(pkg)
                if (choice.autoExecute && choice.scriptId.equals("buang", true) && BuangKeyFile.isReLifeClone(ctx, pkg)) pkg else null
            }
            if (buangOnly && targets.isEmpty()) {
                return Result(buangReport = "Select Buang with AutoExecute for your ReLife clones in Setup.")
            }
            cmd.appendLine("buang_only=${if (buangOnly) 1 else 0}")
            if (buang != null && targets.isNotEmpty()) {
                cmd.appendLine("buang_source='${buang.first.absolutePath}'")
                cmd.appendLine("buang_targets='|${targets.joinToString("|")}|'")
            }
            // Package names alone do not establish that two clones belong to the
            // same installation family. Never transfer a file between signers.
            val families = mutableListOf<MutableMap<String, String>>()
            for (clone in clones) {
                val pkg = clone["pkg"] as? String ?: continue
                if (!packageName.matches(pkg)) continue
                val eligible = clone["isDelta"] == true || clone["isClonedByUs"] == true
                if (licenseOnly && !eligible) continue
                if (buangOnly) {
                    if (pkg in targets) cmd.appendLine("sync_clone '$pkg' '' '' buang")
                    continue
                }
                val selection = scriptFor(pkg)
                val scriptId = selection.scriptId.lowercase()
                val content = if (licenseOnly) null else buildScriptLua(scriptId, selection.autoExecute)
                val loaderId = if (content == null) "" else scriptId
                val src = if (content == null) "" else loaders.getOrPut(content) { stage(content) }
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
            cmd.appendLine("echo sync_done")
            val lines = RobloxInspector.execRoot(cmd.toString(), timeoutSec = 15L).lines().toSet()
            if ("sync_done" !in lines) return Result("Clone storage sync timed out. Retrying on the next check.")

            fun values(prefix: String) = lines.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }.toSet()
            val buangErrors = values("buang_error:")
            if (buangOnly) {
                val added = values("buang_added:")
                val kept = values("buang_kept:")
                val waiting = targets.toSet() - added - kept - buangErrors
                val report = buildList {
                    if (added.isNotEmpty()) add("Copied to ${added.size} clone(s).")
                    if (kept.isNotEmpty()) add("Existing files kept in ${kept.size} clone(s).")
                    if (waiting.isNotEmpty()) add("Waiting for Workspace/Buang in ${waiting.size} clone(s).")
                    if (buangErrors.isNotEmpty()) add("Write failed in ${buangErrors.size} clone(s).")
                }.joinToString("\n")
                return Result(buangReport = report)
            }
            val confirmed = values("delivered:").filter { receipt.matches(it) }.toSet()
            val keyConflicts = values("key_conflict:")
            val scriptErrors = values("script_error:")
            val keyErrors = values("key_error:")
            val errors = scriptErrors + keyErrors + buangErrors
            val warning = when {
                errors.isNotEmpty() -> "Could not update ${errors.size} clone(s). Will retry automatically."
                "legacy_failed" in lines -> "Could not remove the previous shared loader."
                else -> ""
            }
            val report = if (!licenseOnly) "" else buildString {
                val paths = values("cache_path:").filter { receipt.matches(it) }
                val verified = values("verified_file:")
                val existing = values("existing_file:")
                val missing = values("missing_file:")
                val conflicts = values("conflict_file:")
                append(when {
                    conflicts.isNotEmpty() -> "Different licenses found. Enter a key to replace them, or keep the current files."
                    keyErrors.isNotEmpty() -> "Some files could not be written. Check the paths below."
                    missing.isNotEmpty() -> "No matching license source. Enter a Delta key to fill missing files."
                    verified.isNotEmpty() && replaceAll -> "Delta key saved. Verified ${verified.size} license file(s)."
                    verified.isNotEmpty() -> "Filled and verified ${verified.size} missing license file(s)."
                    existing.isNotEmpty() -> "All detected caches already have a license. No files changed."
                    key.isNotEmpty() -> "Key saved. Waiting for clone cache folders."
                    else -> "No clone cache folders detected."
                })
                if (clones.isEmpty()) append("\nNo installed clones found.")
                for (clone in clones) {
                    val pkg = clone["pkg"] as? String ?: continue
                    val label = clone["label"]?.toString().orEmpty().ifBlank { pkg }
                    append("\n\n$label")
                    if (clone["isDelta"] != true && clone["isClonedByUs"] != true) {
                        append(" • Unrecognized clone, skipped")
                        continue
                    }
                    val found = paths.filter { it.startsWith("$pkg:") }
                    if (found.isEmpty()) append(" • No cache found. Open this clone first.")
                    for (path in found) {
                        val status = when (path) {
                            in verified -> "Verified"
                            in existing -> "Existing file kept"
                            in conflicts -> "Different keys • skipped"
                            in missing -> "Key needed"
                            else -> "Write failed"
                        }
                        val folder = path.substringAfter(':').removePrefix("./")
                        append("\n$status • $pkg/files/$folder/license")
                    }
                }
            }
            Result(
                warning = warning,
                licenseReport = report,
                missingKeys = values("missing:"),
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

    private fun buildScriptLua(scriptId: String, autoExecute: Boolean): String? {
        if (!autoExecute) return null
        return when (scriptId.lowercase()) {
            "nousigi" -> "loadstring(game:HttpGet(\"https://nousigi.com/loader.lua\"))()\n"
            "buang" -> "loadstring(game:HttpGet(\"https://raw.githubusercontent.com/buang5516/buanghub/main/BUANGHUB.lua\"))()\n"
            "bigfroot" -> "loadstring(game:HttpGet(\"https://raw.githubusercontent.com/hanniii1/Loader/refs/heads/main/BFLoader.lua\"))()\n"
            "hinahub" -> "loadstring(game:HttpGet(\"https://raw.githubusercontent.com/Threeeps/acc/refs/heads/main/HINAHUB\"))()\n"
            else -> null
        }
    }
}
