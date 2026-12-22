package com.roblox.cloner

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles Delta Executor key notifications & remote key placement:
 * - Detects missing/empty `/storage/emulated/0/Delta/Internals/Cache/license`.
 * - Taps "Receive Key" inside a visible clone window (with cooldown), immediately stops Chrome/browser
 *   so it never stays open, returns to ReLife Console, reads the copied official key link, and notifies
 *   BOTH the client's Discord Webhook AND the client's ReLife Dashboard Notifications tab.
 * - Writes any key queued from the Dashboard's "Put Delta Key" button into `.license` and ACKs it.
 */
object DeltaKeyHelper {
    private const val DELTA_DIR_PATH = "/storage/emulated/0/Delta"
    private const val LICENSE_PATH = "/storage/emulated/0/Delta/Internals/Cache/license"
    private const val COOLDOWN_MS = 5 * 60 * 1000L

    private val inFlight = AtomicBoolean(false)
    private val lastNotifyByPkg = ConcurrentHashMap<String, Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isDeltaInstalledOnStorage(): Boolean {
        val d = File(DELTA_DIR_PATH)
        if (d.exists() && d.isDirectory) return true
        return RobloxInspector.isRootAvailable() &&
            RobloxInspector.execRoot("[ -d '$DELTA_DIR_PATH' ] && echo YES || echo NO", timeoutSec = 4L).contains("YES")
    }

    fun hasValidLicenseFile(): Boolean {
        val f = File(LICENSE_PATH)
        val directLen = runCatching { if (f.exists()) f.length() else -1L }.getOrDefault(-1L)
        if (directLen > 8L) return true
        if (!RobloxInspector.isRootAvailable()) return directLen > 8L
        val sz = RobloxInspector.execRoot("stat -c '%s' '$LICENSE_PATH' 2>/dev/null || echo 0", timeoutSec = 4L)
            .trim().toLongOrNull() ?: 0L
        return sz > 8L
    }

    fun writeDeltaKey(ctx: Context, rawKey: String): Boolean {
        val clean = rawKey.replace(Regex("\\s+"), "").trim()
        if (clean.length < 4) return false

        val directOk = runCatching {
            val f = File(LICENSE_PATH)
            f.parentFile?.mkdirs()
            f.writeText(clean)
            f.exists() && f.length() >= clean.length
        }.getOrDefault(false)
        if (directOk) return true

        if (!RobloxInspector.isRootAvailable()) return false
        val staged = File(ctx.cacheDir, "relife_delta_lic.tmp")
        return runCatching {
            staged.writeText(clean)
            staged.setReadable(true, false)
            val res = RobloxInspector.execRoot(
                "mkdir -p '/storage/emulated/0/Delta/Internals/Cache' && " +
                    "cat '${staged.absolutePath}' > '$LICENSE_PATH' && chmod 666 '$LICENSE_PATH' && " +
                    "[ -s '$LICENSE_PATH' ] && echo OK || echo FAIL",
                timeoutSec = 8L
            )
            staged.delete()
            res.contains("OK")
        }.getOrDefault(false)
    }

    /**
     * Triggered when Delta is installed, the license file is missing/empty, and a clone window is visible.
     * Taps "Receive Key", immediately kills Chrome/browser, returns to ReLife Console, and reports the URL.
     */
    fun triggerReceiveKeyAndNotify(
        ctx: Context,
        pkg: String,
        label: String,
        username: String,
        slotIndex: Int,
        totalSlots: Int,
        onWebhookAlert: (String) -> Unit
    ): Boolean {
        val now = System.currentTimeMillis()
        val last = lastNotifyByPkg[pkg] ?: 0L
        if ((now - last) < COOLDOWN_MS) return false
        if (!inFlight.compareAndSet(false, true)) return false

        return try {
            lastNotifyByPkg[pkg] = now
            val root = RobloxInspector.isRootAvailable()
            if (!root) return false

            val bounds = readCloneBoundsOrSlot(ctx, pkg, slotIndex, totalSlots)
            val w = (bounds.right - bounds.left).coerceAtLeast(180)
            val h = (bounds.bottom - bounds.top).coerceAtLeast(110)

            // Verified tap position from v1.0.22 (bounds.top is already below the caption bar):
            val tapX = (bounds.left + (w * 0.855f)).toInt()
            val tapY = (bounds.top + (h * 0.56f)).toInt()

            // Capture pre-tap clipboard snapshot & timestamp marker
            val beforeClip = readClipboardUrl(ctx)
            RobloxInspector.execRoot("input tap $tapX $tapY", timeoutSec = 5L)

            // Wait and actively poll up to ~4.5s for Delta's key URL via browser intent, logcat, or clipboard
            var capturedUrl = ""
            for (poll in 1..6) {
                Thread.sleep(if (poll == 1) 1200L else 650L)
                val fromIntent = readBrowserIntentUrl()
                if (fromIntent.isNotBlank()) {
                    capturedUrl = fromIntent
                    break
                }
                val fromClipNow = readClipboardUrl(ctx)
                if (fromClipNow.isNotBlank() && fromClipNow != beforeClip) {
                    capturedUrl = fromClipNow
                    break
                }
            }

            // Immediately stop Chrome / default browser so it NEVER stays open lagging the device
            killBrowsers(ctx)

            // Bring ReLife Console to the FOREGROUND FIRST so Android 10+ allows reading ClipboardManager!
            RobloxInspector.execRoot(
                "am start -n '${ctx.packageName}/.MainActivity' --activity-reorder-to-front >/dev/null 2>&1",
                timeoutSec = 6L
            )

            // Retry clipboard read after ReLife gains window focus (Android 10-14 restriction)
            var copiedUrl = ""
            if (capturedUrl.isBlank()) {
                for (attempt in 1..6) {
                    Thread.sleep(if (attempt == 1) 450L else 400L)
                    val clip = readClipboardUrl(ctx)
                    if (clip.isNotBlank() && clip != beforeClip) {
                        copiedUrl = clip
                        break
                    }
                    if (attempt == 6 && clip.isNotBlank()) {
                        copiedUrl = clip
                    }
                }
            }

            val finalUrl = capturedUrl.ifBlank { copiedUrl }.ifBlank { readBrowserIntentUrl() }

            // Notify Dashboard Notifications tab + Client Discord Webhook
            reportDeltaKeyNeededToDashboard(ctx, label, username, finalUrl)
            val msg = buildString {
                append("🔑 **Delta Key Required** — **$label**")
                if (username.isNotBlank()) append(" (@$username)")
                append("\n")
                if (finalUrl.isNotBlank()) {
                    append("Key Link: $finalUrl\n")
                } else {
                    append("_(Key link not captured — tap Receive Key on the clone or check clipboard.)_\n")
                }
                append("Complete verification manually, then paste your key in your **ReLife Dashboard → Notifications → Put Delta Key**.")
            }
            onWebhookAlert(msg)
            true
        } catch (_: Throwable) {
            false
        } finally {
            inFlight.set(false)
        }
    }

    private fun readCloneBoundsOrSlot(ctx: Context, pkg: String, slotIndex: Int, totalSlots: Int): Rect {
        val xml = RobloxInspector.execRoot("cat '/data/data/$pkg/shared_prefs/${pkg}_preferences.xml' 2>/dev/null", timeoutSec = 4L)
        fun readInt(k: String): Int? = Regex("""name="$k"\s+value="(-?\d+)"""").find(xml)?.groupValues?.get(1)?.toIntOrNull()
        val l = readInt("app_cloner_current_window_left")
        val t = readInt("app_cloner_current_window_top")
        val r = readInt("app_cloner_current_window_right")
        val b = readInt("app_cloner_current_window_bottom")
        if (l != null && t != null && r != null && b != null && (r - l) >= 150 && (b - t) >= 100) {
            return Rect(l, t, r, b)
        }
        return RobloxInspector.computeSlotBounds(ctx, slotIndex, totalSlots, forceLandscape = true)
    }

    private fun killBrowsers(ctx: Context) {
        val browsers = mutableSetOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "com.android.browser",
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.opera.browser",
            "com.opera.mini.native",
            "com.sec.android.app.sbrowser",
            "mark.via.gp"
        )
        runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            val resolved = ctx.packageManager.resolveActivity(viewIntent, PackageManager.MATCH_DEFAULT_ONLY)
            val pkg = resolved?.activityInfo?.packageName
            if (!pkg.isNullOrBlank() && pkg != ctx.packageName && pkg != "android") {
                browsers.add(pkg)
            }
        }
        val cmd = browsers.joinToString("; ") { "am force-stop '$it' >/dev/null 2>&1" }
        RobloxInspector.execRoot(cmd, timeoutSec = 10L)
    }

    private fun readClipboardUrl(ctx: Context): String {
        // 1. Android ClipboardManager on main thread
        val cmText = runCatching {
            var out = ""
            val latch = CountDownLatch(1)
            mainHandler.post {
                runCatching {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val item = cm?.primaryClip?.getItemAt(0)
                    out = item?.coerceToText(ctx)?.toString().orEmpty().trim()
                }
                latch.countDown()
            }
            latch.await(1200L, TimeUnit.MILLISECONDS)
            out
        }.getOrDefault("")
        extractHttpUrl(cmText)?.let { return it }

        // 2. Root fallback for Android 10+ background clipboard restrictions
        if (RobloxInspector.isRootAvailable()) {
            val dump = RobloxInspector.execRoot("dumpsys clipboard 2>/dev/null | head -n 200", timeoutSec = 5L)
            extractKeyUrl(dump)?.let { return it }
        }
        return ""
    }

    private fun readBrowserIntentUrl(): String {
        if (!RobloxInspector.isRootAvailable()) return ""
        val dump = RobloxInspector.execRoot(
            "dumpsys activity activities 2>/dev/null | grep -iE 'dat=https?://' | head -n 25; " +
                "dumpsys activity intents 2>/dev/null | grep -iE 'dat=https?://' | head -n 25; " +
                "logcat -d -t 600 2>/dev/null | grep -iE 'platoboost|platorelay|auth\\.plato|gateway\\.plato|luarmor|deltaexploits|work\\.ink|loot-link|lootdest|linkvertise|dat=https?://' | tail -n 30",
            timeoutSec = 6L
        )
        return extractKeyUrl(dump).orEmpty()
    }

    private fun extractKeyUrl(raw: String): String? {
        if (raw.isBlank()) return null
        val junk = listOf(
            "googleapis.com", "gstatic.com", "google.com", "youtube.com",
            "roblox.com", "rbxcdn.com", "github.com", "relife-app.netlify.app",
            "discord.com", "discordapp.com", "android.com", "w3.org",
            "example.com", "schema.org", "cloudflare.com", "mozilla.org"
        )
        val urls = Regex("""https?://[^\s"'<>)\],\\]+""")
            .findAll(raw)
            .map { it.value.trim().trimEnd('.', ';', ',') }
            .filter { u ->
                val lo = u.lowercase()
                lo.length >= 16 && junk.none { lo.contains(it) }
            }
            .toList()
        if (urls.isEmpty()) return null

        val keyMatch = urls.lastOrNull { u ->
            val lo = u.lowercase()
            lo.contains("platoboost") ||
                lo.contains("platorelay") ||
                lo.contains("plato") ||
                lo.contains("deltaexploits") ||
                lo.contains("luarmor") ||
                lo.contains("linkvertise") ||
                lo.contains("work.ink") ||
                lo.contains("loot-link") ||
                lo.contains("lootdest") ||
                lo.contains("get_key") ||
                lo.contains("key=")
        }
        return keyMatch
    }

    private fun extractHttpUrl(raw: String): String? = extractKeyUrl(raw)

    private fun reportDeltaKeyNeededToDashboard(
        ctx: Context,
        cloneLabel: String,
        username: String,
        keyUrl: String
    ) {
        val baseUrl = LicenseManager.getServerUrl(ctx)
        val key = LicenseManager.getSavedKey(ctx)
        val hwid = runCatching { DeviceIdentity.computeHardwareHash() }.getOrDefault("")
        if (baseUrl.isBlank() || key.isBlank() || hwid.isBlank()) return

        Thread {
            runCatching {
                val payload = JSONObject().apply {
                    put("action", "reportDeltaKeyNeeded")
                    put("key", key)
                    put("hardwareHash", hwid)
                    put("deviceLabel", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim())
                    put("cloneLabel", cloneLabel)
                    put("username", username)
                    put("keyUrl", keyUrl)
                }.toString()
                postJson("$baseUrl/api/client-events", payload)
            }
        }.start()
    }

    fun ackDeltaKey(baseUrl: String, key: String, hardwareHash: String) {
        if (baseUrl.isBlank() || key.isBlank() || hardwareHash.isBlank()) return
        Thread {
            runCatching {
                val payload = JSONObject().apply {
                    put("action", "ackDeltaKey")
                    put("key", key)
                    put("hardwareHash", hardwareHash)
                }.toString()
                postJson("$baseUrl/api/client-events", payload)
            }
        }.start()
    }

    private fun postJson(urlStr: String, body: String): Int {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        conn.disconnect()
        return code
    }
}
