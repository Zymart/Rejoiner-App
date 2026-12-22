package com.roblox.cloner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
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
import java.util.concurrent.atomic.AtomicLong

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

    private val DELTA_PORTAL_HOSTS = listOf(
        "platorelay.com", "platorelay.net", "platorelay.app",
        "platoboost.com", "platoboost.app", "platoboost.net", "plato.gg",
        "deltaexploits.gg", "deltaexploits.net", "delta-executor.com", "delta.gg",
        "lootlabs.gg", "loot-link.com", "loot-links.com",
        "lootdest.org", "lootdest.com", "linkvertise.com", "link-target.net",
        "link-to.net", "direct-link.net", "work.ink", "bstlar.com",
        "keyrblx.com", "pandadevelopment.net", "rekonise.com", "linkunlocker.com"
    )

    private val inFlight = AtomicBoolean(false)
    private val lastNotifyByPkg = ConcurrentHashMap<String, Long>()
    private val lastGlobalLinkSentMs = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var peekLatch: CountDownLatch? = null
    @Volatile private var peekResult: String = ""

    fun onPeekClipboardResult(text: String) {
        peekResult = text.trim()
        peekLatch?.countDown()
    }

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
        // If ANY clone already captured & sent a real Delta link recently, skip spamming clones 2/3/4
        val globalLast = lastGlobalLinkSentMs.get()
        if (globalLast > 0L && (now - globalLast) < COOLDOWN_MS) return false
        val last = lastNotifyByPkg[pkg] ?: 0L
        if ((now - last) < COOLDOWN_MS) return false
        if (!inFlight.compareAndSet(false, true)) return false

        return try {
            lastNotifyByPkg[pkg] = now
            val root = RobloxInspector.isRootAvailable()
            if (!root) return false

            ensureClipboardAccess(ctx)
            clearClipboardEverywhere(ctx)

            val bounds = readCloneBoundsOrSlot(ctx, pkg, slotIndex, totalSlots)
            val w = (bounds.right - bounds.left).coerceAtLeast(180)
            val h = (bounds.bottom - bounds.top).coerceAtLeast(110)

            // Verified tap position from v1.0.22 (bounds.top is already below the caption bar):
            val tapX = (bounds.left + (w * 0.855f)).toInt()
            val tapY = (bounds.top + (h * 0.56f)).toInt()

            // Stationary 150ms press (`input swipe X Y X Y 150`) — Roblox/Delta ImGui drops 0ms `input tap`!
            pressScreen(tapX, tapY, 150)

            // Actively poll up to ~5s using:
            //   1) Android 10+ root Parcel hex decoder (reads exact untruncated clipboard!)
            //   2) Invisible 1x1 ClipboardPeekActivity (~60ms focus, exact ClipboardManager String!)
            //   3) Filtered browser intent / logcat URL (never accepts redacted `...` URIs!)
            var finalUrl = ""
            for (poll in 1..6) {
                Thread.sleep(if (poll == 1) 1100L else 650L)

                val viaParcel = readClipboardViaRoot().trim()
                if (isDeltaPortalUrl(viaParcel) || isLikelyCapturedDeltaLink(viaParcel)) {
                    finalUrl = viaParcel
                    break
                }

                // On polls 2 & 4, pop invisible 1x1 ClipboardPeekActivity to get exact String on Android 10-14
                if (poll == 2 || poll == 4 || poll == 6) {
                    val viaPeek = readClipboardViaPeekActivity(ctx).trim()
                    if (isDeltaPortalUrl(viaPeek) || isLikelyCapturedDeltaLink(viaPeek)) {
                        finalUrl = viaPeek
                        break
                    }
                }

                val fromIntent = readBrowserIntentUrl()
                if (isDeltaPortalUrl(fromIntent)) {
                    finalUrl = fromIntent
                    break
                }
            }

            // Immediately stop Chrome / default browser so it NEVER stays open lagging the device
            killBrowsers(ctx)

            // One more invisible peek after killing browser in case browser was holding focus
            if (finalUrl.isBlank()) {
                Thread.sleep(350L)
                val lastPeek = readClipboardViaPeekActivity(ctx).trim()
                if (isLikelyCapturedDeltaLink(lastPeek)) {
                    finalUrl = lastPeek
                } else {
                    val lastParcel = readClipboardViaRoot().trim()
                    if (isLikelyCapturedDeltaLink(lastParcel)) finalUrl = lastParcel
                }
            }

            // Bring ReLife Console back to foreground cleanly
            RobloxInspector.execRoot(
                "am start -n '${ctx.packageName}/.MainActivity' --activity-reorder-to-front >/dev/null 2>&1",
                timeoutSec = 6L
            )

            // Final direct ClipboardManager check now that ReLife holds focus
            if (finalUrl.isBlank()) {
                Thread.sleep(450L)
                val direct = readClipboardDirect(ctx).trim()
                if (isLikelyCapturedDeltaLink(direct)) finalUrl = direct
            }

            if (finalUrl.isNotBlank()) {
                lastGlobalLinkSentMs.set(System.currentTimeMillis())
                clearClipboardEverywhere(ctx)
            }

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

    private fun ensureClipboardAccess(ctx: Context) {
        RobloxInspector.execRoot("cmd appops set ${ctx.packageName} READ_CLIPBOARD allow >/dev/null 2>&1", timeoutSec = 4L)
    }

    private fun pressScreen(x: Int, y: Int, holdMs: Int = 150) {
        RobloxInspector.execRoot("input swipe $x $y $x $y $holdMs", timeoutSec = 5L)
    }

    private fun setClipboardDirect(ctx: Context, text: String) {
        val latch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ReLifeKey", text))
            }
            latch.countDown()
        }
        runCatching { latch.await(1200L, TimeUnit.MILLISECONDS) }
    }

    private fun clearClipboardEverywhere(ctx: Context) {
        setClipboardDirect(ctx, "")
        val sdk = Build.VERSION.SDK_INT
        val clearCmd = when {
            sdk >= 34 -> "su 2000 -c \"service call clipboard 2 s16 com.android.shell s16 '' i32 0 i32 0\" >/dev/null 2>&1"
            sdk >= 31 -> "su 2000 -c \"service call clipboard 2 s16 com.android.shell s16 '' i32 0\" >/dev/null 2>&1"
            sdk >= 29 -> "su 2000 -c \"service call clipboard 2 s16 com.android.shell i32 0\" >/dev/null 2>&1"
            else -> ""
        }
        if (clearCmd.isNotEmpty()) {
            RobloxInspector.execRoot(clearCmd, timeoutSec = 4L)
        }
    }

    private fun readClipboardDirect(ctx: Context): String {
        var out = ""
        val latch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val item = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                out = item?.coerceToText(ctx)?.toString().orEmpty().trim()
            }
            latch.countDown()
        }
        runCatching { latch.await(1200L, TimeUnit.MILLISECONDS) }
        return out
    }

    /**
     * Launches our invisible 1x1 ClipboardPeekActivity via root so Android 10+ grants temporary
     * window focus (~60ms) and ClipboardManager.primaryClip returns the EXACT untruncated String.
     */
    private fun readClipboardViaPeekActivity(ctx: Context): String {
        val latch = CountDownLatch(1)
        peekResult = ""
        peekLatch = latch
        RobloxInspector.execRoot(
            "am start -n ${ctx.packageName}/.ClipboardPeekActivity --activity-no-animation >/dev/null 2>&1",
            timeoutSec = 5L
        )
        runCatching { latch.await(1200L, TimeUnit.MILLISECONDS) }
        peekLatch = null
        return peekResult
    }

    private fun parseParcelHexStrings(raw: String): List<String> {
        if (raw.isBlank() || raw.contains("SecurityException", true) || raw.contains("Permission Denial", true)) {
            return emptyList()
        }
        val bytes = mutableListOf<Byte>()
        for (line in raw.lines()) {
            val trimmed = line.trimStart()
            val colon = trimmed.indexOf(':')
            if (colon < 0) continue
            val hexPart = trimmed.substring(colon + 1).substringBefore('\'')
            for (word in Regex("""\b([0-9a-fA-F]{8})\b""").findAll(hexPart)) {
                val v = word.groupValues[1].toLongOrNull(16) ?: continue
                bytes.add((v and 0xFF).toByte())
                bytes.add(((v shr 8) and 0xFF).toByte())
                bytes.add(((v shr 16) and 0xFF).toByte())
                bytes.add(((v shr 24) and 0xFF).toByte())
            }
        }
        val hits = mutableListOf<String>()
        val urlRx = Regex("""https?://[^\s\x00-\x1f\x7f"'<>\\{}\[\]|^`]+""")
        if (bytes.size >= 16) {
            val rawArr = bytes.toByteArray()
            for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_8)) {
                val decoded = runCatching { String(rawArr, charset) }.getOrDefault("")
                for (m in urlRx.findAll(decoded)) {
                    val u = m.value.trimEnd('.', ',', ';', ')', ']')
                    if (u.length >= 16 && !u.contains("...")) hits.add(u)
                }
            }
        }
        return hits.distinct().sortedByDescending { it.length }
    }

    private fun readClipboardViaRoot(): String {
        val sdk = Build.VERSION.SDK_INT
        val candidates = when {
            sdk >= 34 -> listOf(
                "su 2000 -c \"service call clipboard 3 s16 com.android.shell s16 '' i32 0 i32 0\" 2>/dev/null",
                "su shell -c \"service call clipboard 3 s16 com.android.shell s16 '' i32 0 i32 0\" 2>/dev/null",
                "cmd clipboard get-primary-clip 2>/dev/null",
                "service call clipboard 3 s16 com.android.shell s16 '' i32 0 i32 0 2>/dev/null"
            )
            sdk >= 31 -> listOf(
                "su 2000 -c \"service call clipboard 3 s16 com.android.shell s16 '' i32 0\" 2>/dev/null",
                "su shell -c \"service call clipboard 3 s16 com.android.shell s16 '' i32 0\" 2>/dev/null",
                "service call clipboard 3 s16 com.android.shell s16 '' i32 0 2>/dev/null",
                "service call clipboard 3 s16 com.android.shell i32 0 2>/dev/null"
            )
            sdk >= 29 -> listOf(
                "su 2000 -c \"service call clipboard 3 s16 com.android.shell i32 0\" 2>/dev/null",
                "su shell -c \"service call clipboard 3 s16 com.android.shell i32 0\" 2>/dev/null",
                "su 1000 -c \"service call clipboard 3 s16 android i32 0\" 2>/dev/null",
                "service call clipboard 3 s16 com.android.shell i32 0 2>/dev/null",
                "service call clipboard 3 s16 android i32 0 2>/dev/null"
            )
            else -> listOf(
                "su 2000 -c \"service call clipboard 2 s16 com.android.shell\" 2>/dev/null",
                "service call clipboard 2 s16 com.android.shell 2>/dev/null"
            )
        }
        for (cmd in candidates) {
            val raw = RobloxInspector.execRoot(cmd, timeoutSec = 4L)
            val urls = parseParcelHexStrings(raw)
            val best = urls.firstOrNull { isDeltaPortalUrl(it) } ?: urls.firstOrNull { isLikelyCapturedDeltaLink(it) }
            if (!best.isNullOrBlank()) return best
        }
        return ""
    }

    fun isDeltaPortalUrl(raw: String): Boolean {
        val clean = raw.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return false
        if (clean.contains("...") || clean.endsWith("..") || clean.contains("…")) return false
        val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return false
        val pathAndQuery = (uri.encodedPath.orEmpty() + uri.encodedQuery.orEmpty()).trim('/')
        if (pathAndQuery.length < 4) return false
        return DELTA_PORTAL_HOSTS.any { host == it || host.endsWith(".$it") } ||
            host.contains("platoboost") || host.contains("platorelay") || host.contains("deltaexploit")
    }

    private fun isLikelyCapturedDeltaLink(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.contains("...") || clean.endsWith("..") || clean.contains("…")) return false
        if (isDeltaPortalUrl(clean)) return true
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return false
        val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return false
        if (host.contains("roblox.com") || host.contains("rbxcdn.com") ||
            host.contains("discord.gg") || host.contains("discord.com") ||
            host.contains("relife-app.netlify.app") || host.contains("github.com")
        ) {
            return false
        }
        val pathAndQuery = (uri.encodedPath.orEmpty() + uri.encodedQuery.orEmpty()).trim('/')
        return clean.length >= 22 && pathAndQuery.length >= 4
    }

    private fun readBrowserIntentUrl(): String {
        if (!RobloxInspector.isRootAvailable()) return ""
        val dump = RobloxInspector.execRoot(
            "dumpsys activity activities 2>/dev/null | grep -iE 'dat=https?://' | head -n 25; " +
                "dumpsys activity intents 2>/dev/null | grep -iE 'dat=https?://' | head -n 25; " +
                "logcat -d -t 600 2>/dev/null | grep -iE 'platoboost|platorelay|auth\\.plato|gateway\\.plato|luarmor|deltaexploits|work\\.ink|loot-link|lootdest|linkvertise' | tail -n 30",
            timeoutSec = 6L
        )
        return extractKeyUrl(dump).orEmpty()
    }

    private fun extractKeyUrl(raw: String): String? {
        if (raw.isBlank()) return null
        val urls = Regex("""https?://[^\s"'<>)\],\\]+""")
            .findAll(raw)
            .map { it.value.trim().trimEnd('.', ';', ',') }
            .toList()
        return urls.lastOrNull { isDeltaPortalUrl(it) }
    }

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
