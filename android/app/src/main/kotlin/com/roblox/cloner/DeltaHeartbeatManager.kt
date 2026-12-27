package com.roblox.cloner

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Installs ONE lightweight Lua heartbeat & disconnect monitor script into EXISTING Delta
 * `Autoexecute` folders (both shared `/Delta/Autoexecute` AND per-clone
 * `/data/media/0/Android/data/<pkg>/files/.../Autoexecute` on SeaPhone/Android 11-15 — never
 * creating missing folders) and reads live in-game ping + disconnect reports from each clone's
 * `Workspace` folder.
 */
object DeltaHeartbeatManager {
    private val AUTOEXEC_DIR = File("/storage/emulated/0/Delta/Autoexecute")
    private val WORKSPACE_DIR = File("/storage/emulated/0/Delta/Workspace")
    private val SAFE_PKG = Regex("^[a-zA-Z0-9._]+$")
    const val SCRIPT_NAME = "relife_heartbeat.lua"

    private const val HEARTBEAT_LUA = """-- ReLife Lightweight In-Game Heartbeat, Teleport & Disconnect Monitor v3
if getgenv and getgenv()._ReLifeHeartbeatV3 then return end
if getgenv then getgenv()._ReLifeHeartbeatV3 = true end

local HttpService = game:GetService("HttpService")
local Players = game:GetService("Players")
local GuiService = game:GetService("GuiService")
local CoreGui = game:GetService("CoreGui")
local Stats = game:GetService("Stats")

repeat task.wait(0.5) until Players.LocalPlayer
local lp = Players.LocalPlayer
local fileName = "relife_hb_" .. tostring(lp.UserId) .. ".json"
local isTeleporting = false
local teleportTs = 0

local function getPingMs()
    local ok, val = pcall(function()
        local net = Stats and Stats.Network
        local ssi = net and net.ServerStatsItem
        local item = ssi and ssi["Data Ping"]
        return item and math.floor(item:GetValue() + 0.5) or 0
    end)
    return ok and val or 0
end

local function inspectPromptOverlay()
    local found = false
    local msg = ""
    pcall(function()
        local rpg = CoreGui:FindFirstChild("RobloxPromptGui")
        local overlay = rpg and rpg:FindFirstChild("promptOverlay")
        if not overlay then return end
        local ep = overlay:FindFirstChild("ErrorPrompt")
        if not ep then
            for _, ch in ipairs(overlay:GetChildren()) do
                if string.find(string.lower(ch.Name), "error", 1, true) then
                    ep = ch
                    break
                end
            end
        end
        if ep and ep.Visible ~= false then
            found = true
            local parts = {}
            for _, d in ipairs(ep:GetDescendants()) do
                if d:IsA("TextLabel") and d.Text and #d.Text > 0 then
                    table.insert(parts, d.Text)
                end
            end
            msg = table.concat(parts, " | ")
        end
    end)
    return found, msg
end

local function inferCodeFromMessage(msg)
    local lo = string.lower(msg or "")
    local m = string.match(lo, "error code:%s*(%d+)")
    if m then return tonumber(m) or 0 end
    if string.find(lo, "same account launched", 1, true) then return 273 end
    if string.find(lo, "experience has ended", 1, true) or string.find(lo, "game has ended", 1, true) then return 274 end
    if string.find(lo, "idle for 20 minutes", 1, true) then return 278 end
    if string.find(lo, "kicked", 1, true) then return 267 end
    if string.find(lo, "lost connection", 1, true) or string.find(lo, "disconnected", 1, true) then return 277 end
    return 0
end

local function checkDisconnected()
    local errCode = 0
    local errMsg = ""
    pcall(function()
        local code = GuiService:GetErrorCode()
        if code and code ~= Enum.ConnectionError.OK then
            errCode = code.Value
            errMsg = tostring(GuiService:GetErrorMessage() or "")
        end
    end)
    local promptShown, promptMsg = inspectPromptOverlay()
    if promptShown then
        if #promptMsg > #errMsg then errMsg = promptMsg end
        if errCode == 0 then
            errCode = inferCodeFromMessage(errMsg)
            if errCode == 0 then errCode = 277 end
        end
    elseif errCode == 0 and #errMsg > 0 then
        errCode = inferCodeFromMessage(errMsg)
    end
    -- During an active autoplay place teleport, ignore transient disconnect messages unless Error 273/267/278.
    if isTeleporting and errCode ~= 273 and errCode ~= 267 and errCode ~= 278 then
        return false, 0, ""
    end
    return (promptShown or errCode > 0), errCode, errMsg
end

local function writeHeartbeat()
    pcall(function()
        if not writefile then return end
        local disc, code, msg = checkDisconnected()
        local payload = HttpService:JSONEncode({
            userId = lp.UserId,
            username = lp.Name,
            placeId = game.PlaceId,
            pingMs = getPingMs(),
            disconnected = disc,
            errorCode = code,
            errorMessage = msg,
            teleporting = isTeleporting,
            teleportTs = teleportTs,
            ts = os.time()
        })
        writefile(fileName, payload)
    end)
end

-- Write immediately as soon as LocalPlayer exists so fast autoplay teleports out of lobby still register!
writeHeartbeat()

-- Track TeleportService / portal teleports so ReLife grants full loading grace for laggy stage transitions!
pcall(function()
    lp.OnTeleport:Connect(function(state)
        if state == Enum.TeleportState.Started
            or state == Enum.TeleportState.InProgress
            or state == Enum.TeleportState.RequestedFromServer then
            isTeleporting = true
            teleportTs = os.time()
            writeHeartbeat()
        elseif state == Enum.TeleportState.Failed then
            isTeleporting = false
            writeHeartbeat()
        end
    end)
end)

-- React immediately to Error 273 ("Same account launched"), kicks, and disconnect prompts!
pcall(function()
    GuiService.ErrorMessageChanged:Connect(function()
        task.defer(writeHeartbeat)
    end)
end)
pcall(function()
    local rpg = CoreGui:WaitForChild("RobloxPromptGui", 15)
    local overlay = rpg and rpg:WaitForChild("promptOverlay", 15)
    if overlay then
        overlay.ChildAdded:Connect(function()
            task.delay(0.5, writeHeartbeat)
        end)
    end
end)

task.spawn(function()
    -- Gentle 10s interval keeps disk I/O & GC overhead near zero while catching teleports quickly
    while true do
        writeHeartbeat()
        task.wait(10)
    end
end)
"""

    data class Heartbeat(
        val userId: Long,
        val username: String,
        val placeId: Long,
        val pingMs: Int,
        val disconnected: Boolean,
        val errorCode: Int,
        val errorMessage: String,
        val tsSec: Long,
        val teleporting: Boolean = false,
        val teleportTsSec: Long = 0L
    )

    @Volatile
    private var cachedInstalled: Boolean = false
    @Volatile
    private var cachedInstalledAtMs: Long = 0L

    /**
     * Writes `relife_heartbeat.lua` into EXISTING shared and per-clone Delta `Autoexecute`
     * folders ONLY. Never creates folders that don't already exist.
     */
    fun ensureScriptInstalled(ctx: Context, pkgs: List<String> = emptyList()): Boolean {
        var anyInstalled = false
        if (AUTOEXEC_DIR.exists() && AUTOEXEC_DIR.isDirectory) {
            val out = File(AUTOEXEC_DIR, SCRIPT_NAME)
            val wrote = runCatching {
                if (!out.exists() || out.readText() != HEARTBEAT_LUA) {
                    out.writeText(HEARTBEAT_LUA)
                }
                true
            }.getOrDefault(false)
            if (wrote) anyInstalled = true
        }

        if (!RobloxInspector.isRootAvailable()) {
            if (anyInstalled) {
                cachedInstalled = true
                cachedInstalledAtMs = System.currentTimeMillis()
            }
            return anyInstalled
        }

        val staged = File(ctx.cacheDir, SCRIPT_NAME)
        val safePkgs = pkgs.filter { SAFE_PKG.matches(it) }.distinct()
        return runCatching {
            staged.writeText(HEARTBEAT_LUA)
            staged.setReadable(true, false)
            val src = staged.absolutePath.replace("'", "'\\''")
            val sb = StringBuilder()
            sb.append(
                "if [ -d /data/media/0/Android/data ]; then data_root=/data/media/0/Android/data; else data_root=/storage/emulated/0/Android/data; fi; " +
                    "if [ -d /storage/emulated/0/Delta ] || [ -d /storage/emulated/0/delta ]; then shared_root=/storage/emulated/0; " +
                    "elif [ -d /data/media/0/Delta ] || [ -d /data/media/0/delta ]; then shared_root=/data/media/0; " +
                    "else shared_root=/storage/emulated/0; fi; " +
                    "install_hb() { " +
                    "local d=\"\$1\"; [ -d \"\$d\" ] && [ ! -L \"\$d\" ] || return 0; " +
                    "local dst=\"\$d/$SCRIPT_NAME\"; " +
                    "if [ ! -f \"\$dst\" ] || ! cmp '$src' \"\$dst\" >/dev/null 2>&1; then " +
                    "cat '$src' > \"\$dst\" 2>/dev/null || return 0; " +
                    "fi; " +
                    "case \"\$dst\" in /data/media/*) " +
                    "local ow=\$(stat -c '%u:%g' \"\$d\" 2>/dev/null || true); " +
                    "case \"\$ow\" in ''|0:0|0:*) ow='1023:1023';; esac; " +
                    "chown \"\$ow\" \"\$dst\" 2>/dev/null || true; " +
                    "chmod 664 \"\$dst\" 2>/dev/null || true; " +
                    "chcon u:object_r:media_rw_data_file:s0 \"\$dst\" 2>/dev/null || true;; " +
                    "/storage/emulated/*|/sdcard/*) chmod 664 \"\$dst\" 2>/dev/null || true;; " +
                    "*) chmod 644 \"\$dst\" 2>/dev/null || true;; esac; " +
                    "echo HB_OK; }; " +
                    "for sd in \"\$shared_root\"/[Dd]elta/[Aa]uto[Ee]xecute " +
                    "\"\$shared_root\"/[Dd]elta/[Ee]xternal/[Aa]uto[Ee]xecute " +
                    "\"\$shared_root\"/[Dd]elta/[Ee]xternals/[Aa]uto[Ee]xecute " +
                    "\"\$shared_root\"/[Dd]elta/gloop/[Aa]uto[Ee]xecute " +
                    "\"\$shared_root\"/[Dd]elta/gloop/[Ee]xternal/[Aa]uto[Ee]xecute; do install_hb \"\$sd\"; done; "
            )
            for (pkg in safePkgs) {
                sb.append(
                    "base=\"\$data_root/$pkg/files\"; " +
                        "if [ -d \"\$base\" ]; then " +
                        "for ad in \"\$base\"/gloop/[Aa]uto[Ee]xecute \"\$base\"/gloop/[Ee]xternal/[Aa]uto[Ee]xecute " +
                        "\"\$base\"/gloop/[Ee]xternals/[Aa]uto[Ee]xecute \"\$base\"/gloop/gloop/[Aa]uto[Ee]xecute " +
                        "\"\$base\"/gloop/gloop/[Ee]xternal/[Aa]uto[Ee]xecute \"\$base\"/[Dd]elta/[Aa]uto[Ee]xecute " +
                        "\"\$base\"/[Aa]uto[Ee]xecute; do install_hb \"\$ad\"; done; " +
                        "fi; "
                )
            }
            val res = RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
            val ok = anyInstalled || res.contains("HB_OK")
            cachedInstalled = ok
            cachedInstalledAtMs = System.currentTimeMillis()
            ok
        }.getOrDefault(anyInstalled).also {
            runCatching { staged.delete() }
        }
    }

    fun isScriptInstalled(): Boolean {
        val now = System.currentTimeMillis()
        if (cachedInstalledAtMs > 0L && (now - cachedInstalledAtMs) < 60_000L) {
            return cachedInstalled
        }
        val f = File(AUTOEXEC_DIR, SCRIPT_NAME)
        val direct = runCatching { f.exists() && f.length() > 50L }.getOrDefault(false)
        val res = if (direct) {
            true
        } else if (!RobloxInspector.isRootAvailable()) {
            false
        } else {
            RobloxInspector.execRoot(
                "found=NO; " +
                    "for f in /storage/emulated/0/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/storage/emulated/0/[Dd]elta/[Ee]xternal/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/storage/emulated/0/[Dd]elta/[Ee]xternals/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/data/media/0/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/data/media/0/Android/data/com.roblox.*/files/gloop/[Ee]xternal/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/data/media/0/Android/data/com.roblox.*/files/gloop/gloop/[Ee]xternal/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/data/media/0/Android/data/com.roblox.*/files/gloop/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                    "/data/media/0/Android/data/com.roblox.*/files/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME; do " +
                    "[ -s \"\$f\" ] && { found=YES; break; }; done; echo \$found",
                timeoutSec = 4L
            ).contains("YES")
        }
        cachedInstalled = res
        cachedInstalledAtMs = now
        return res
    }

    /**
     * Reads heartbeats for all clones in ONE batched root call, checking each clone's own
     * per-clone Delta Workspace folder first (`Android/data/<pkg>/files/gloop/.../Workspace`)
     * and falling back to shared `/Delta/Workspace`.
     */
    fun readBatchHeartbeats(pkgToUserId: Map<String, Long>): Map<String, Heartbeat> {
        if (pkgToUserId.isEmpty()) return emptyMap()
        if (!RobloxInspector.isRootAvailable()) {
            val out = mutableMapOf<String, Heartbeat>()
            for ((pkg, uid) in pkgToUserId) {
                readHeartbeat(uid)?.let { out[pkg] = it }
            }
            return out
        }

        val sb = StringBuilder(
            "if [ -d /data/media/0/Android/data ]; then data_root=/data/media/0/Android/data; else data_root=/storage/emulated/0/Android/data; fi; " +
                "if [ -d /storage/emulated/0/Delta ] || [ -d /storage/emulated/0/delta ]; then shared_root=/storage/emulated/0; " +
                "elif [ -d /data/media/0/Delta ] || [ -d /data/media/0/delta ]; then shared_root=/data/media/0; " +
                "else shared_root=/storage/emulated/0; fi; "
        )
        var added = 0
        for ((pkg, uid) in pkgToUserId) {
            if (uid <= 0L || !SAFE_PKG.matches(pkg)) continue
            added++
            val fileName = "relife_hb_$uid.json"
            sb.append(
                "best=''; best_mt=0; base=\"\$data_root/$pkg/files\"; " +
                    "for f in \"\$base\"/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/gloop/[Ee]xternals/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/gloop/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/gloop/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/gloop/gloop/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/[Dd]elta/[Ww]orkspace/'$fileName' " +
                    "\"\$base\"/[Ww]orkspace/'$fileName' " +
                    "\"\$shared_root\"/[Dd]elta/[Ww]orkspace/'$fileName' " +
                    "\"\$shared_root\"/[Dd]elta/[Ee]xternal/[Ww]orkspace/'$fileName' " +
                    "\"\$shared_root\"/[Dd]elta/[Ee]xternals/[Ww]orkspace/'$fileName' " +
                    "\"\$shared_root\"/[Dd]elta/gloop/[Ee]xternal/[Ww]orkspace/'$fileName'; do " +
                    "[ -f \"\$f\" ] || continue; " +
                    "mt=\$(stat -c %Y \"\$f\" 2>/dev/null || echo 0); " +
                    "if [ \"\$mt\" -ge \"\$best_mt\" ]; then best=\"\$f\"; best_mt=\"\$mt\"; fi; " +
                    "done; " +
                    "if [ -n \"\$best\" ]; then printf 'HB:%s|' '$pkg'; tr -d '\\r\\n' < \"\$best\" 2>/dev/null; echo ''; fi; "
            )
        }
        if (added == 0) return emptyMap()
        val rawOut = RobloxInspector.execRoot(sb.toString(), timeoutSec = 8L)
        if (rawOut.isBlank()) return emptyMap()

        val result = mutableMapOf<String, Heartbeat>()
        for (line in rawOut.lines()) {
            if (!line.startsWith("HB:")) continue
            val sep = line.indexOf('|')
            if (sep <= 3) continue
            val pkg = line.substring(3, sep).trim()
            val jsonStr = line.substring(sep + 1).trim()
            val uid = pkgToUserId[pkg] ?: 0L
            parseHeartbeatJson(jsonStr, uid)?.let { result[pkg] = it }
        }
        return result
    }

    /** Reads the latest in-game heartbeat JSON written for a specific Roblox userId from shared Workspace. */
    fun readHeartbeat(userId: Long): Heartbeat? {
        if (userId <= 0L) return null
        val fileName = "relife_hb_$userId.json"
        val f = File(WORKSPACE_DIR, fileName)
        var raw = runCatching {
            if (f.exists() && f.canRead()) f.readText() else null
        }.getOrNull()

        if (raw.isNullOrBlank() && RobloxInspector.isRootAvailable()) {
            val rootOut = RobloxInspector.execRoot(
                "cat '/storage/emulated/0/Delta/Workspace/$fileName' 2>/dev/null",
                timeoutSec = 4L
            )
            if (rootOut.startsWith("{")) raw = rootOut
        }
        return parseHeartbeatJson(raw, userId)
    }

    private fun parseHeartbeatJson(raw: String?, fallbackUserId: Long): Heartbeat? {
        if (raw.isNullOrBlank() || !raw.trimStart().startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(raw)
            Heartbeat(
                userId = obj.optLong("userId", fallbackUserId),
                username = obj.optString("username", ""),
                placeId = obj.optLong("placeId", 0L),
                pingMs = obj.optInt("pingMs", 0).coerceAtLeast(0),
                disconnected = obj.optBoolean("disconnected", false),
                errorCode = obj.optInt("errorCode", 0),
                errorMessage = obj.optString("errorMessage", ""),
                tsSec = obj.optLong("ts", 0L),
                teleporting = obj.optBoolean("teleporting", false),
                teleportTsSec = obj.optLong("teleportTs", 0L)
            )
        }.getOrNull()
    }
}
