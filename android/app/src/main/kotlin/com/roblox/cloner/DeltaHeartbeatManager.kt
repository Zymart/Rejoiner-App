package com.roblox.cloner

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Installs ONE lightweight Lua heartbeat script into the EXISTING
 * `/storage/emulated/0/Delta/Autoexecute/` folder (never creates the folder if missing)
 * and reads live in-game ping + disconnect reports from `/storage/emulated/0/Delta/Workspace/`.
 */
object DeltaHeartbeatManager {
    private val AUTOEXEC_DIR = File("/storage/emulated/0/Delta/Autoexecute")
    private val WORKSPACE_DIR = File("/storage/emulated/0/Delta/Workspace")
    const val SCRIPT_NAME = "relife_heartbeat.lua"

    private const val HEARTBEAT_LUA = """-- ReLife In-Game Heartbeat & Ping Monitor (single auto-managed script)
if getgenv and getgenv()._ReLifeHeartbeatRunning then return end
if getgenv then getgenv()._ReLifeHeartbeatRunning = true end

local HttpService = game:GetService("HttpService")
local Players = game:GetService("Players")
local GuiService = game:GetService("GuiService")
local Stats = game:GetService("Stats")

repeat task.wait(0.5) until game:IsLoaded() and Players.LocalPlayer
local lp = Players.LocalPlayer
local fileName = "relife_hb_" .. tostring(lp.UserId) .. ".json"

local function getPingMs()
    local ok, val = pcall(function()
        local item = Stats.Network.ServerStatsItem["Data Ping"]
        return item and math.floor(item:GetValue() + 0.5) or 0
    end)
    return ok and val or 0
end

local function checkDisconnected()
    local errCode = 0
    local errMsg = ""
    local ok = pcall(function()
        local code = GuiService:GetErrorCode()
        if code and code ~= Enum.ConnectionError.OK then
            errCode = code.Value
            errMsg = tostring(GuiService:GetErrorMessage() or "")
        end
    end)
    if not ok then return false, 0, "" end
    return (errCode > 0), errCode, errMsg
end

task.spawn(function()
    while true do
        pcall(function()
            local disc, code, msg = checkDisconnected()
            local payload = HttpService:JSONEncode({
                userId = lp.UserId,
                username = lp.Name,
                placeId = game.PlaceId,
                jobId = game.JobId,
                pingMs = getPingMs(),
                disconnected = disc,
                errorCode = code,
                errorMessage = msg,
                ts = os.time()
            })
            if writefile then
                writefile(fileName, payload)
            end
        end)
        task.wait(5)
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
        val tsSec: Long
    )

    /**
     * Writes `relife_heartbeat.lua` into the EXISTING Delta Autoexecute folder ONLY.
     * Never creates the folder if it doesn't already exist.
     */
    fun ensureScriptInstalled(ctx: Context): Boolean {
        // Direct storage check first
        if (AUTOEXEC_DIR.exists() && AUTOEXEC_DIR.isDirectory) {
            val out = File(AUTOEXEC_DIR, SCRIPT_NAME)
            val wrote = runCatching {
                if (!out.exists() || out.readText() != HEARTBEAT_LUA) {
                    out.writeText(HEARTBEAT_LUA)
                }
                true
            }.getOrDefault(false)
            if (wrote) return true
        }

        // Root fallback if scoped storage blocked direct write — STILL checks folder already exists!
        if (!RobloxInspector.isRootAvailable()) return false
        val existsOut = RobloxInspector.execRoot(
            "[ -d '/storage/emulated/0/Delta/Autoexecute' ] && echo EXISTS || echo MISSING",
            timeoutSec = 5L
        )
        if (!existsOut.contains("EXISTS")) return false

        val staged = File(ctx.cacheDir, SCRIPT_NAME)
        return runCatching {
            staged.writeText(HEARTBEAT_LUA)
            staged.setReadable(true, false)
            val res = RobloxInspector.execRoot(
                "cat '${staged.absolutePath}' > '/storage/emulated/0/Delta/Autoexecute/$SCRIPT_NAME' && " +
                    "chmod 644 '/storage/emulated/0/Delta/Autoexecute/$SCRIPT_NAME' && echo OK",
                timeoutSec = 8L
            )
            staged.delete()
            res.contains("OK")
        }.getOrDefault(false)
    }

    /** Reads the latest in-game heartbeat JSON written for a specific Roblox userId. */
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
        if (raw.isNullOrBlank() || !raw.trimStart().startsWith("{")) return null

        return runCatching {
            val obj = JSONObject(raw)
            Heartbeat(
                userId = obj.optLong("userId", userId),
                username = obj.optString("username", ""),
                placeId = obj.optLong("placeId", 0L),
                pingMs = obj.optInt("pingMs", 0).coerceAtLeast(0),
                disconnected = obj.optBoolean("disconnected", false),
                errorCode = obj.optInt("errorCode", 0),
                errorMessage = obj.optString("errorMessage", ""),
                tsSec = obj.optLong("ts", 0L)
            )
        }.getOrNull()
    }
}
