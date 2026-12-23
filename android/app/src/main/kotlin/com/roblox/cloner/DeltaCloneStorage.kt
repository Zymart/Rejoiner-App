package com.roblox.cloner

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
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
        val keyErrors: Set<String> = emptySet(),
        val scriptErrors: Set<String> = emptySet(),
        val keyApplied: Boolean = false,
        val licenseReport: String = ""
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
    fun clearKey(ctx: Context) = stateFile(ctx).delete()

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
        licenseOnly: Boolean = false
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
                // A corrupt delivery receipt must not prevent script updates.
                JSONObject()
            } catch (_: java.io.FileNotFoundException) {
                JSONObject()
            }
            val submitted = dashboardKey.filterNot { it.isWhitespace() }
            if (submitted.length >= 4 && submitted != state.optString("key")) {
                state.put("key", submitted).put("delivered", JSONArray())
                save(file, state)
            }
            if (!RobloxInspector.isRootAvailable()) return Result("Clone file sync requires root access.")
            val key = state.optString("key")
            val keyPath = if (key.isEmpty()) "" else stage(key)
            val previous = state.optJSONArray("delivered") ?: JSONArray()
            val delivered = (0 until previous.length()).map { previous.optString(it) }
                .filter { receipt.matches(it) }.toSet()

            // Reload under the same lock so an older monitor tick cannot undo a more recent save.
            val cfg = RejoinerEngine.loadConfig(ctx)
            val shared = RejoinerEngine.CloneScript(cfg.selectedScript, cfg.scriptAutoExecute)
            val clones = installed ?: RobloxInspector.listInstalledClones(ctx)
            val loaders = mutableMapOf<String, String>()
            val cmd = StringBuilder(ctx.assets.open("sync_clone_storage.sh").bufferedReader().use { it.readText() }
                .replace("\r\n", "\n")).appendLine()
            cmd.appendLine("data_root=/storage/emulated/0/Android/data")
            cmd.appendLine("repair_only=${if (licenseOnly && submitted.isBlank()) 1 else 0}")
            cmd.appendLine("license_only=${if (licenseOnly) 1 else 0}")
            cmd.appendLine("scan_legacy=${if (scanLegacy) 1 else 0}")
            if (scanLegacy) {
                cmd.appendLine("rm -f '/storage/emulated/0/Delta/Autoexecute/relife_selected_script.lua' || echo legacy_failed")
            }
            for (clone in clones) {
                val pkg = clone["pkg"] as? String ?: continue
                if (!packageName.matches(pkg)) continue
                if (licenseOnly && clone["isDelta"] != true && clone["isClonedByUs"] != true) continue
                val selection = if (cfg.scriptMode == "different") cfg.perCloneScripts[pkg] ?: shared else shared
                val scriptId = selection.scriptId.lowercase()
                val content = if (licenseOnly) null else buildScriptLua(scriptId, selection.autoExecute)
                val loaderId = if (content == null) "" else scriptId
                val src = if (content == null) "" else loaders.getOrPut(content) { stage(content) }
                val cacheKey = if (clone["isDelta"] == true || clone["isClonedByUs"] == true) keyPath else ""
                // A fresh submission also replaces a changed key at an existing path.
                val sent = if (submitted.isNotEmpty() && submitted == key) "" else delivered
                    .filter { it.startsWith("$pkg:") }.joinToString("|") { it.substringAfter(':') }
                cmd.appendLine("sync_clone '$pkg' '$src' '$cacheKey' '|$sent|' '$loaderId'")
            }
            cmd.appendLine("echo sync_done")
            val lines = RobloxInspector.execRoot(cmd.toString(), timeoutSec = 15L).lines().toSet()
            if ("sync_done" !in lines) return Result("Clone storage sync timed out. Retrying on the next check.")

            fun values(prefix: String) = lines.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }.toSet()
            val confirmed = values("delivered:").filter { receipt.matches(it) }.toSet()
            if (confirmed != delivered) {
                state.put("delivered", JSONArray(confirmed))
                save(file, state)
            }
            val scriptErrors = values("script_error:")
            val keyErrors = values("key_error:")
            val errors = scriptErrors + keyErrors
            val warning = when {
                errors.isNotEmpty() -> "Could not update ${errors.size} clone(s). Will retry automatically."
                "legacy_failed" in lines -> "Could not remove the previous shared loader."
                else -> ""
            }
            val report = if (!licenseOnly) "" else buildString {
                append(if (key.isBlank()) "No Delta key saved in ReLife." else "Delta key saved on this device.")
                if (clones.isEmpty()) append("\nNo installed clones found.")
                val paths = values("cache_path:").filter { receipt.matches(it) }
                val verified = values("verified_file:")
                val existing = values("existing_file:")
                val missing = values("missing_file:")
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
                keyErrors = keyErrors,
                scriptErrors = scriptErrors,
                keyApplied = submitted.isNotEmpty() && submitted == key && confirmed.isNotEmpty() &&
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
