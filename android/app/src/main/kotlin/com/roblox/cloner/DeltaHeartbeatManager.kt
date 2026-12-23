package com.roblox.cloner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Installs ONE lightweight Lua heartbeat script into all EXISTING Delta `Autoexecute` folders
 * (both legacy `/sdcard/Delta/Autoexecute`, ReLife's `/sdcard/ReLife/Autoexecute/Live1..9`,
 * and every per-clone `Android/data/<pkg>/files/.../Autoexecute`) — never creating folders
 * that don't already exist — and reads live in-game ping + disconnect reports from all
 * matching `Workspace` folders.
 *
 * Also includes a visual fallback detector for Roblox's `Disconnected` (`Leave | Reconnect`)
 * modal on Live Dashboard snapshots so clones without Delta injected still auto-rejoin.
 */
object DeltaHeartbeatManager {
    private val AUTOEXEC_DIR = File("/storage/emulated/0/Delta/Autoexecute")
    private val WORKSPACE_DIR = File("/storage/emulated/0/Delta/Workspace")
    const val SCRIPT_NAME = "relife_heartbeat.lua"

    private const val HEARTBEAT_LUA = """-- ReLife Lightweight In-Game Heartbeat & Disconnect Monitor
if getgenv and getgenv()._ReLifeHeartbeatRunning then return end
if getgenv then getgenv()._ReLifeHeartbeatRunning = true end

local HttpService = game:GetService("HttpService")
local Players = game:GetService("Players")
local GuiService = game:GetService("GuiService")
local CoreGui = game:GetService("CoreGui")
local Stats = game:GetService("Stats")

repeat task.wait(1) until game:IsLoaded() and Players.LocalPlayer
local lp = Players.LocalPlayer
local fileName = "relife_hb_" .. tostring(lp.UserId) .. ".json"
local lastErrCode = -1

local function getPingMs()
    local ok, val = pcall(function()
        local net = Stats and Stats.Network
        local ssi = net and net.ServerStatsItem
        local item = ssi and ssi["Data Ping"]
        return item and math.floor(item:GetValue() + 0.5) or 0
    end)
    return ok and val or 0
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
    if errCode > 0 then
        return true, errCode, errMsg
    end
    -- Also inspect RobloxPromptGui ErrorPrompt (catches Error 278 idle / 277 / 267 even when GetErrorCode resets)
    local hasPrompt = false
    pcall(function()
        local rpg = CoreGui:FindFirstChild("RobloxPromptGui")
        local overlay = rpg and rpg:FindFirstChild("promptOverlay")
        local prompt = overlay and overlay:FindFirstChild("ErrorPrompt")
        if prompt and prompt.Visible then
            hasPrompt = true
            for _, d in ipairs(prompt:GetDescendants()) do
                if d:IsA("TextLabel") and type(d.Text) == "string" and #d.Text > 0 then
                    local m = string.match(d.Text, "Error Code:%s*(%d+)")
                    if m then
                        errCode = tonumber(m) or 278
                        errMsg = d.Text
                        break
                    end
                end
            end
            if errCode <= 0 then errCode = 277 end
        end
    end)
    return hasPrompt, errCode, errMsg
end

local function writeBeat()
    pcall(function()
        if not writefile then return end
        local disc, code, msg = checkDisconnected()
        if disc and code ~= lastErrCode then
            lastErrCode = code
        elseif not disc then
            lastErrCode = 0
        end
        local payload = HttpService:JSONEncode({
            userId = lp.UserId,
            username = lp.Name,
            placeId = game.PlaceId,
            pingMs = getPingMs(),
            disconnected = disc,
            errorCode = code,
            errorMessage = msg,
            ts = os.time()
        })
        writefile(fileName, payload)
    end)
end

pcall(function()
    GuiService.ErrorMessageChanged:Connect(function()
        task.defer(writeBeat)
    end)
end)

task.spawn(function()
    -- Gentle 12s interval keeps disk I/O & GC overhead near zero on multi-clone cloud phones
    while true do
        writeBeat()
        task.wait(12)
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
     * Writes `relife_heartbeat.lua` into ALL EXISTING Delta Autoexecute folders
     * (shared `/sdcard/Delta/Autoexecute`, `/sdcard/ReLife/Autoexecute/Live*`, and every clone's
     * `Android/data/<pkg>/files/.../Autoexecute`). Never creates folders that don't exist.
     */
    fun ensureScriptInstalled(ctx: Context, pkgs: Collection<String> = emptyList()): Boolean {
        var anyWrote = false
        if (AUTOEXEC_DIR.exists() && AUTOEXEC_DIR.isDirectory) {
            val out = File(AUTOEXEC_DIR, SCRIPT_NAME)
            anyWrote = runCatching {
                if (!out.exists() || out.readText() != HEARTBEAT_LUA) {
                    out.writeText(HEARTBEAT_LUA)
                }
                true
            }.getOrDefault(false)
        }

        if (!RobloxInspector.isRootAvailable()) return anyWrote

        val staged = File(ctx.cacheDir, SCRIPT_NAME)
        return runCatching {
            staged.writeText(HEARTBEAT_LUA)
            staged.setReadable(true, false)
            val safeStaged = staged.absolutePath.replace("'", "")
            val sb = StringBuilder()
            sb.appendLine("if [ -d /data/media/0/Android/data ]; then base=/data/media/0; else base=/storage/emulated/0; fi")
            sb.appendLine("wrote=0")
            sb.appendLine("put_hb() {")
            sb.appendLine("  d=\"\$1\"")
            sb.appendLine("  [ -d \"\$d\" ] || return 0")
            sb.appendLine("  cat '$safeStaged' > \"\$d/$SCRIPT_NAME\" 2>/dev/null && chmod 644 \"\$d/$SCRIPT_NAME\" 2>/dev/null && wrote=1 || :")
            sb.appendLine("}")
            sb.appendLine("for d in /data/media/0/[Dd]elta/[Aa]uto[Ee]xecute /storage/emulated/0/[Dd]elta/[Aa]uto[Ee]xecute \"\$base\"/ReLife/Autoexecute/Live*; do")
            sb.appendLine("  put_hb \"\$d\"")
            sb.appendLine("done")
            val targetPkgs = pkgs.ifEmpty {
                RobloxInspector.listInstalledClones(ctx).mapNotNull { it["pkg"] as? String }
            }.distinct()
            for (pkg in targetPkgs) {
                val safePkg = pkg.replace("'", "")
                sb.appendLine("for d in \"\$base/Android/data/$safePkg/files\"/gloop/[Ee]xternal/[Aa]uto[Ee]xecute \"\$base/Android/data/$safePkg/files\"/gloop/gloop/[Ee]xternal/[Aa]uto[Ee]xecute \"\$base/Android/data/$safePkg/files\"/[Dd]elta/[Aa]uto[Ee]xecute \"\$base/Android/data/$safePkg/files\"/[Ee]xternal/[Aa]uto[Ee]xecute \"\$base/Android/data/$safePkg/files\"/[Aa]uto[Ee]xecute; do")
                sb.appendLine("  put_hb \"\$d\"")
                sb.appendLine("done")
            }
            sb.appendLine("echo WROTE=\$wrote")
            val res = RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
            staged.delete()
            if (res.contains("WROTE=1")) {
                cachedInstalled = true
                cachedInstalledAtMs = System.currentTimeMillis()
                true
            } else {
                anyWrote
            }
        }.getOrDefault(anyWrote)
    }

    @Volatile
    private var cachedInstalled: Boolean = false
    @Volatile
    private var cachedInstalledAtMs: Long = 0L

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
            val checkCmd = "for p in " +
                "/data/media/0/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                "/storage/emulated/0/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                "/data/media/0/ReLife/Autoexecute/Live*/$SCRIPT_NAME " +
                "/data/media/0/Android/data/com.roblox.*/files/gloop/[Ee]xternal/[Aa]uto[Ee]xecute/$SCRIPT_NAME " +
                "/data/media/0/Android/data/com.roblox.*/files/[Dd]elta/[Aa]uto[Ee]xecute/$SCRIPT_NAME; do " +
                "if [ -s \"\$p\" ]; then echo YES; exit 0; fi; done; echo NO"
            RobloxInspector.execRoot(checkCmd, timeoutSec = 4L).contains("YES")
        }
        cachedInstalled = res
        cachedInstalledAtMs = now
        return res
    }

    /** Clears stale heartbeat JSON right before relaunching so old disconnect states never linger. */
    fun clearHeartbeat(userId: Long, pkg: String = "") {
        if (userId <= 0L) return
        val fileName = "relife_hb_$userId.json"
        runCatching { File(WORKSPACE_DIR, fileName).delete() }
        if (!RobloxInspector.isRootAvailable()) return
        val safePkg = pkg.replace("'", "")
        val sb = StringBuilder()
        sb.append("rm -f '/data/media/0/ReLife/SharedDelta/Workspace/$fileName' '/data/media/0/Delta/Workspace/$fileName' '/storage/emulated/0/Delta/Workspace/$fileName' ")
        if (safePkg.isNotBlank()) {
            sb.append("'/data/media/0/Android/data/$safePkg/files'/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' ")
            sb.append("'/data/media/0/Android/data/$safePkg/files'/gloop/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' ")
            sb.append("'/data/media/0/Android/data/$safePkg/files'/[Dd]elta/[Ww]orkspace/'$fileName' ")
            sb.append("'/data/media/0/Android/data/$safePkg/files'/[Ee]xternal/[Ww]orkspace/'$fileName' ")
        }
        sb.append("2>/dev/null || :")
        RobloxInspector.execRoot(sb.toString(), timeoutSec = 4L)
    }

    /**
     * Reads the freshest in-game heartbeat JSON written for a specific Roblox userId across
     * ReLife SharedDelta Workspace, that clone's own per-clone Workspace, and legacy `/sdcard/Delta/Workspace`.
     */
    fun readHeartbeat(userId: Long, pkg: String = ""): Heartbeat? {
        if (userId <= 0L) return null
        val fileName = "relife_hb_$userId.json"
        val candidates = mutableListOf<String>()

        val directFile = File(WORKSPACE_DIR, fileName)
        runCatching {
            if (directFile.exists() && directFile.canRead()) {
                val txt = directFile.readText().trim()
                if (txt.startsWith("{")) candidates.add(txt)
            }
        }

        if (RobloxInspector.isRootAvailable()) {
            val safePkg = pkg.replace("'", "")
            val sb = StringBuilder()
            sb.append("for f in '/data/media/0/ReLife/SharedDelta/Workspace/$fileName' ")
            if (safePkg.isNotBlank()) {
                sb.append("'/data/media/0/Android/data/$safePkg/files'/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' ")
                sb.append("'/data/media/0/Android/data/$safePkg/files'/gloop/gloop/[Ee]xternal/[Ww]orkspace/'$fileName' ")
                sb.append("'/data/media/0/Android/data/$safePkg/files'/[Dd]elta/[Ww]orkspace/'$fileName' ")
                sb.append("'/data/media/0/Android/data/$safePkg/files'/[Ee]xternal/[Ww]orkspace/'$fileName' ")
            }
            sb.append("'/data/media/0/Delta/Workspace/$fileName' '/storage/emulated/0/Delta/Workspace/$fileName'; do ")
            sb.append("if [ -s \"\$f\" ]; then cat \"\$f\" 2>/dev/null; echo ''; fi; done")
            val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 4L)
            for (line in out.lines()) {
                val t = line.trim()
                if (t.startsWith("{") && t.endsWith("}")) candidates.add(t)
            }
        }

        var best: Heartbeat? = null
        for (raw in candidates) {
            val parsed = runCatching {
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
            }.getOrNull() ?: continue
            if (best == null || parsed.tsSec > best.tsSec) {
                best = parsed
            }
        }
        return best
    }

    /**
     * Lightweight visual fallback for Live Dashboard snapshots: detects Roblox's centered
     * `Disconnected` modal (`Leave` dark-grey button on bottom-left + `Reconnect` solid-white
     * button on bottom-right inside a neutral-grey `#393B3D` dialog card).
     * Works even when Delta is not injected or heartbeat hasn't loaded yet!
     */
    fun detectDisconnectDialogOnLiveDisplay(ctx: Context, pkg: String): Boolean {
        val bmp = RootDisplayClient.captureSnapshot(ctx, pkg) ?: return false
        return try {
            hasRobloxDisconnectDialog(bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun hasRobloxDisconnectDialog(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 240 || h < 240) return false

        fun isNeutralDialogGrey(px: Int): Boolean {
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            return r in 44..78 && g in 46..80 && b in 48..84 && abs(r - g) <= 8 && abs(g - b) <= 10
        }

        fun isWhiteButton(px: Int): Boolean {
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            return r >= 220 && g >= 220 && b >= 220
        }

        // 1) Find horizontal extent of centered neutral-grey dialog band around middle of screen
        val midY = h / 2
        val cx = w / 2
        var cardL = -1
        var cardR = -1
        var greyCenterHits = 0
        val centerSampleYs = intArrayOf(
            (h * 0.36f).toInt(), (h * 0.42f).toInt(), (h * 0.48f).toInt(),
            (h * 0.54f).toInt(), (h * 0.60f).toInt()
        )
        for (sy in centerSampleYs) {
            if (sy in 0 until h && isNeutralDialogGrey(bmp.getPixel(cx, sy))) greyCenterHits++
        }
        if (greyCenterHits < 3) return false

        // Scan left & right from center at a clean grey row (midY - 8% or midY)
        val scanY = centerSampleYs.firstOrNull { sy -> sy in 0 until h && isNeutralDialogGrey(bmp.getPixel(cx, sy)) } ?: midY
        var x = cx
        while (x > 2 && isNeutralDialogGrey(bmp.getPixel(x, scanY))) x -= 2
        cardL = x + 2
        x = cx
        while (x < w - 2 && isNeutralDialogGrey(bmp.getPixel(x, scanY))) x += 2
        cardR = x - 2
        val cardW = cardR - cardL
        if (cardW < (w * 0.32f).toInt() || cardW > (w * 0.94f).toInt()) return false

        // 2) Find vertical bounds of the grey dialog card along cx (allowing text rows inside)
        var cardT = scanY
        var miss = 0
        var y = scanY
        while (y > 2) {
            val leftOk = isNeutralDialogGrey(bmp.getPixel((cardL + 10).coerceAtMost(cx), y))
            val rightOk = isNeutralDialogGrey(bmp.getPixel((cardR - 10).coerceAtLeast(cx), y))
            if (leftOk && rightOk) {
                cardT = y
                miss = 0
            } else {
                miss++
                if (miss > 8) break
            }
            y -= 2
        }
        var cardB = scanY
        miss = 0
        y = scanY
        while (y < h - 2) {
            val leftOk = isNeutralDialogGrey(bmp.getPixel((cardL + 10).coerceAtMost(cx), y))
            val rightOk = isNeutralDialogGrey(bmp.getPixel((cardR - 10).coerceAtLeast(cx), y))
            if (leftOk && rightOk) {
                cardB = y
                miss = 0
            } else {
                miss++
                if (miss > 8) break
            }
            y += 2
        }
        val cardH = cardB - cardT
        if (cardH < (h * 0.24f).toInt() || cardH > (h * 0.88f).toInt()) return false

        // 3) Check bottom button bar inside the card:
        //    Right half MUST have a bright white `Reconnect` button (>= 50% white pixels),
        //    Left half MUST be dark/grey `Leave` button (< 15% white pixels).
        val btnTop = cardT + (cardH * 0.72f).toInt()
        val btnBot = (cardB - (cardH * 0.05f).toInt()).coerceAtLeast(btnTop + 4)
        val rightX1 = cx + (cardW * 0.06f).toInt()
        val rightX2 = (cardR - (cardW * 0.06f).toInt()).coerceAtLeast(rightX1 + 4)
        val leftX1 = cardL + (cardW * 0.06f).toInt()
        val leftX2 = (cx - (cardW * 0.06f).toInt()).coerceAtLeast(leftX1 + 4)

        var rightWhite = 0
        var rightTotal = 0
        var leftWhite = 0
        var leftDark = 0
        var leftTotal = 0
        var by = btnTop
        while (by <= btnBot && by < h) {
            var rx = rightX1
            while (rx <= rightX2 && rx < w) {
                rightTotal++
                if (isWhiteButton(bmp.getPixel(rx, by))) rightWhite++
                rx += 3
            }
            var lx = leftX1
            while (lx <= leftX2 && lx < w) {
                leftTotal++
                val px = bmp.getPixel(lx, by)
                if (isWhiteButton(px)) leftWhite++
                else if (isNeutralDialogGrey(px) || (Color.red(px) < 95 && Color.green(px) < 95 && Color.blue(px) < 105)) leftDark++
                lx += 3
            }
            by += 2
        }
        if (rightTotal < 20 || leftTotal < 20) return false
        val rightWhiteRatio = rightWhite.toFloat() / rightTotal.toFloat()
        val leftWhiteRatio = leftWhite.toFloat() / leftTotal.toFloat()
        val leftDarkRatio = leftDark.toFloat() / leftTotal.toFloat()
        return rightWhiteRatio >= 0.42f && leftWhiteRatio <= 0.14f && leftDarkRatio >= 0.65f
    }
}
