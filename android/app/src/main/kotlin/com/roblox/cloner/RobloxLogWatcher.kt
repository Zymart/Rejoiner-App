package com.roblox.cloner

/**
 * Lightweight batched Roblox log scanner that detects explicit in-game disconnects
 * (especially Error 273 "Same account launched", Error 277 connection lost, Error 278 idle kick,
 * Error 267 kicked, and "This experience has ended") directly from each clone's newest Roblox `.log`
 * file — works even if Delta hasn't loaded yet or no Lua heartbeat ran!
 */
object RobloxLogWatcher {

    data class DisconnectSignal(
        val code: Int,
        val label: String
    )

    data class LogScanResult(
        val disconnect: DisconnectSignal? = null,
        val teleporting: Boolean = false
    )

    private val SAFE_PKG = Regex("^[a-zA-Z0-9._]+$")

    private val TELEPORT_PATTERNS = listOf(
        "teleportimpl",
        "teleportservice",
        "doteleport",
        "teleporting",
        "requestgame",
        "loading place",
        "gamejoin"
    )

    private val CONNECT_PATTERNS = listOf(
        "joining game '",
        "connection accepted from",
        "raknetconnection::connect",
        "datamodel::startcorescripts",
        "starting game",
        "client::connect"
    ) + TELEPORT_PATTERNS

    /**
     * Scans the newest Roblox `.log` file for each running clone in ONE single root call.
     * Detects BOTH explicit disconnects AND active place-to-place teleports (e.g. autoplay
     * moving from a game lobby into a match/raid) so Rejoiner grants loading grace instead of
     * falsely rejoining during laggy place transitions.
     */
    fun scanBatchSignals(
        pkgs: List<String>,
        launchSecByPkg: Map<String, Long>
    ): Map<String, LogScanResult> {
        if (!RobloxInspector.isRootAvailable() || pkgs.isEmpty()) return emptyMap()
        val safePkgs = pkgs.filter { SAFE_PKG.matches(it) }.distinct()
        if (safePkgs.isEmpty()) return emptyMap()

        val sb = StringBuilder()
        for (pkg in safePkgs) {
            val minSec = (launchSecByPkg[pkg] ?: 0L).let { if (it > 5L) it - 5L else 0L }
            sb.append(
                "best=''; best_mt=0; " +
                    "for d in '/data/data/$pkg/cache/logs' '/data/data/$pkg/files/appData/logs' " +
                    "'/data/media/0/Android/data/$pkg/files/logs' '/storage/emulated/0/Android/data/$pkg/files/logs'; do " +
                    "[ -d \"\$d\" ] || continue; " +
                    "f=\$(ls -1t \"\$d\"/*.log 2>/dev/null | head -n 1); " +
                    "[ -f \"\$f\" ] || continue; " +
                    "mt=\$(stat -c %Y \"\$f\" 2>/dev/null || echo 0); " +
                    "if [ \"\$mt\" -ge \"\$best_mt\" ]; then best=\"\$f\"; best_mt=\"\$mt\"; fi; " +
                    "done; " +
                    "if [ -n \"\$best\" ] && [ \"\$best_mt\" -ge $minSec ]; then " +
                    "echo '===RL_LOG:$pkg==='; " +
                    "tail -n 120 \"\$best\" 2>/dev/null | grep -iE 'Same account launched|DisconnectDuplicatePlayer|DisconnectIdle|DisconnectKicked|DisconnectEvicted|DisconnectConnectionLost|DisconnectReceivePacketError|Error Code:|errorCode=|DisconnectCode|experience has ended|game has ended|Server shut down|Joining game|Connection accepted from|startCoreScripts|TeleportImpl|TeleportService|doTeleport|Teleporting|RequestGame|GameJoin|Loading place|Client::connect' | tail -n 30; " +
                    "fi; "
            )
        }
        val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 8L)
        if (out.isBlank()) return emptyMap()

        val results = mutableMapOf<String, LogScanResult>()
        var currentPkg: String? = null
        val currentLines = mutableListOf<String>()

        fun flushCurrent() {
            val p = currentPkg ?: return
            parseTailSignal(currentLines)?.let { results[p] = it }
            currentLines.clear()
        }

        for (line in out.lines()) {
            if (line.startsWith("===RL_LOG:") && line.endsWith("===")) {
                flushCurrent()
                currentPkg = line.removePrefix("===RL_LOG:").removeSuffix("===").trim()
            } else if (currentPkg != null) {
                currentLines.add(line)
            }
        }
        flushCurrent()
        return results
    }

    fun scanBatchDisconnects(
        pkgs: List<String>,
        launchSecByPkg: Map<String, Long>
    ): Map<String, DisconnectSignal> = scanBatchSignals(pkgs, launchSecByPkg)
        .mapNotNull { (k, v) -> v.disconnect?.let { k to it } }
        .toMap()

    internal fun parseTailSignal(lines: List<String>): LogScanResult? {
        if (lines.isEmpty()) return null
        var lastConnectIdx = -1
        var lastTeleportIdx = -1
        var lastDiscIdx = -1
        var lastSignal: DisconnectSignal? = null

        lines.forEachIndexed { idx, raw ->
            val lower = raw.lowercase()
            if (TELEPORT_PATTERNS.any { lower.contains(it) }) {
                lastTeleportIdx = idx
                lastConnectIdx = idx
                return@forEachIndexed
            }
            if (CONNECT_PATTERNS.any { lower.contains(it) }) {
                lastConnectIdx = idx
                return@forEachIndexed
            }
            val sig = matchDisconnectLine(lower)
            if (sig != null) {
                lastDiscIdx = idx
                lastSignal = sig
            }
        }

        // If a teleport/place-join happened after (or right alongside) lobby teardown, never flag disconnect!
        if (lastTeleportIdx >= 0 && lastTeleportIdx >= lastDiscIdx) {
            return LogScanResult(disconnect = null, teleporting = true)
        }
        val activeDisc = if (lastDiscIdx > lastConnectIdx) lastSignal else null
        return if (activeDisc != null) LogScanResult(disconnect = activeDisc, teleporting = false) else null
    }

    internal fun parseTailLines(lines: List<String>): DisconnectSignal? = parseTailSignal(lines)?.disconnect

    private fun matchDisconnectLine(lower: String): DisconnectSignal? {
        if (lower.contains("same account launched") ||
            lower.contains("disconnectduplicateplayer") ||
            Regex("""(?:error\s*code|errorcode|disconnectcode)\s*[:=]\s*273\b""").containsMatchIn(lower)
        ) {
            return DisconnectSignal(273, "Same account launched (273)")
        }
        if (lower.contains("experience has ended") ||
            lower.contains("game has ended") ||
            lower.contains("server shut down")
        ) {
            return DisconnectSignal(274, "Experience ended")
        }
        if (lower.contains("disconnectidle") ||
            Regex("""(?:error\s*code|errorcode|disconnectcode)\s*[:=]\s*278\b""").containsMatchIn(lower)
        ) {
            return DisconnectSignal(278, "Idle kicked (278)")
        }
        if (lower.contains("disconnectkicked") ||
            Regex("""(?:error\s*code|errorcode|disconnectcode)\s*[:=]\s*267\b""").containsMatchIn(lower)
        ) {
            return DisconnectSignal(267, "Kicked (267)")
        }
        if (lower.contains("disconnectconnectionlost") ||
            lower.contains("disconnectreceivepacketerror") ||
            Regex("""(?:error\s*code|errorcode|disconnectcode)\s*[:=]\s*277\b""").containsMatchIn(lower)
        ) {
            return DisconnectSignal(277, "Connection lost (277)")
        }
        if (lower.contains("disconnectevicted")) {
            return DisconnectSignal(274, "Disconnected (274)")
        }
        val codeMatch = Regex("""(?:error\s*code|errorcode|disconnectcode)\s*[:=]\s*(\d{3})\b""").find(lower)
        val code = codeMatch?.groupValues?.get(1)?.toIntOrNull()
        if (code != null && code in setOf(266, 267, 268, 273, 274, 275, 277, 278, 279, 524, 529)) {
            return DisconnectSignal(code, "Error $code")
        }
        return null
    }
}
