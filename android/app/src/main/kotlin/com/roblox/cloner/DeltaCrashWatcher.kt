package com.roblox.cloner

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches `/storage/emulated/0/Delta/Crashes/Crash-*.txt` written by Delta Executor.
 * Parses the exact crashed clone package from the stacktrace (`/data/app/com.roblox.clienX-...`),
 * Signal Name (e.g. SIGSEGV), Fault Address, Place ID, and Last Action so ReLife can immediately
 * rejoin ONLY that crashed clone and post rich crash telemetry to Discord.
 */
object DeltaCrashWatcher {
    private val CRASH_DIR = File("/storage/emulated/0/Delta/Crashes")
    private val seenFiles = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var baselineTimestampSec: Long = System.currentTimeMillis() / 1000L

    data class CrashEvent(
        val fileName: String,
        val pkg: String,
        val placeId: String,
        val signalName: String,
        val faultAddress: String,
        val lastAction: String,
        val timestampUnix: Long
    ) {
        fun shortSummary(): String {
            val sig = signalName.ifBlank { "CRASH" }
            return buildString {
                append(sig)
                if (placeId.isNotBlank()) append(" • Place ").append(placeId)
                else if (lastAction.isNotBlank()) append(" • ").append(lastAction)
            }
        }
    }

    /** Records existing historical crash files so old logs never trigger false rejoins on start. */
    fun markBaseline() {
        seenFiles.clear()
        baselineTimestampSec = System.currentTimeMillis() / 1000L
        listCrashFileNames().forEach { seenFiles.add(it) }
    }

    /** Returns any brand-new crash events detected since baseline / previous poll. */
    fun pollNewCrashes(): List<CrashEvent> {
        val names = listCrashFileNames()
        if (names.isEmpty()) return emptyList()

        val events = mutableListOf<CrashEvent>()
        for (name in names.sorted()) {
            if (!seenFiles.add(name)) continue
            val text = readCrashFile(name)
            if (text.isBlank()) continue
            val ev = parseCrashText(name, text) ?: continue
            // Extra safety against old files if file list shifted
            if (ev.timestampUnix > 0L && ev.timestampUnix < (baselineTimestampSec - 30L)) continue
            events.add(ev)
        }
        return events
    }

    private fun listCrashFileNames(): List<String> {
        val direct = runCatching {
            if (CRASH_DIR.exists() && CRASH_DIR.isDirectory) {
                CRASH_DIR.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("Crash-") && it.name.endsWith(".txt") }
                    ?.map { it.name }
            } else null
        }.getOrNull()
        if (direct != null) return direct

        if (!RobloxInspector.isRootAvailable()) return emptyList()
        val out = RobloxInspector.execRoot("ls -1 '/storage/emulated/0/Delta/Crashes' 2>/dev/null", timeoutSec = 6L)
        return out.lines()
            .map { it.trim() }
            .filter { it.startsWith("Crash-") && it.endsWith(".txt") }
    }

    private fun readCrashFile(name: String): String {
        val f = File(CRASH_DIR, name)
        val direct = runCatching {
            if (f.exists() && f.canRead()) f.readText() else null
        }.getOrNull()
        if (!direct.isNullOrBlank()) return direct
        if (!RobloxInspector.isRootAvailable()) return ""
        val safeName = name.replace("'", "")
        return RobloxInspector.execRoot("cat '/storage/emulated/0/Delta/Crashes/$safeName' 2>/dev/null", timeoutSec = 6L)
    }

    fun parseCrashText(fileName: String, text: String): CrashEvent? {
        // Stacktrace line example:
        // #11: /data/app/com.roblox.clienw-hzQ4hlwbsEgOgLOwzZu-Pw==/lib/arm64/libroblox.so:
        val pkgMatch = Regex("""/data/app/(?:~~[^/]+/)?(com\.roblox\.[a-zA-Z0-9_]+)-""")
            .find(text)?.groupValues?.get(1)
            ?: Regex("""(com\.roblox\.clien[a-z0-9])""").find(text)?.groupValues?.get(1)
            ?: return null

        val placeId = Regex("""Place ID:\s*(\d+)""").find(text)?.groupValues?.get(1).orEmpty()
        val signalName = Regex("""Signal Name:\s*([A-Z0-9_]+)""").find(text)?.groupValues?.get(1)
            ?: Regex("""Signal:\s*(\d+)""").find(text)?.groupValues?.get(1)?.let { "SIG$it" }
            ?: "CRASH"
        val faultAddress = Regex("""Fault Address:\s*(0x[0-9a-fA-F]+)""").find(text)?.groupValues?.get(1).orEmpty()
        val lastAction = Regex("""Last Action:\s*([^\r\n]+)""").find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val tsUnix = Regex("""Timestamp \(Unix\):\s*(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

        return CrashEvent(
            fileName = fileName,
            pkg = pkgMatch,
            placeId = placeId,
            signalName = signalName,
            faultAddress = faultAddress,
            lastAction = lastAction,
            timestampUnix = tsUnix
        )
    }
}
