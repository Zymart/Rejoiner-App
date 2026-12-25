package com.roblox.cloner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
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
import kotlin.math.max
import kotlin.math.roundToInt

private data class DeltaPanelCoords(
    val cardRect: Rect,
    val cx: Int,
    val enterKeyY: Int,
    val continueY: Int,
    val receiveKeyY: Int,
    val blueScore: Int,
    val isNewUi: Boolean = false,
    val continueHeight: Int = 0
)

/**
 * Handles Delta Executor key notifications & remote key placement:
 * - Handles clones missing their own Delta license.
 * - Taps "Receive Key" inside a visible clone window (with cooldown), immediately stops Chrome/browser
 *   so it never stays open, returns to ReLife Console, reads the copied official key link, and notifies
 *   BOTH the client's Discord Webhook AND the client's ReLife Dashboard Notifications tab.
 * - Acknowledges dashboard keys after DeltaCloneStorage confirms delivery.
 */
object DeltaKeyHelper {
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
    private val lastAutoEnteredKeyByPkg = ConcurrentHashMap<String, String>()
    private val lastGlobalLinkSentMs = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var peekLatch: CountDownLatch? = null
    @Volatile private var peekResult: String = ""

    fun clearAutoEnterHistory() {
        lastAutoEnteredKeyByPkg.clear()
        lastNotifyByPkg.clear()
        lastGlobalLinkSentMs.set(0L)
    }

    fun onPeekClipboardResult(text: String) {
        peekResult = text.trim()
        peekLatch?.countDown()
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
        liveHosted: Boolean = false,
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
            val root = RobloxInspector.isRootAvailable()
            if (!root) return false

            // Never interrupt or kill Chrome while the user is actively using a browser
            // (e.g. completing the Delta key task on the cloud phone).
            val browsers = getKnownBrowserPackages(ctx)
            val fgDump = readForegroundFocusDump()
            if (browsers.any { fgDump.contains("$it/") }) {
                return false
            }
            val relifeWasForeground = fgDump.contains("${ctx.packageName}/")

            var liveW = 0
            var liveH = 0
            val box: Rect
            val vision: DeltaPanelCoords?
            if (liveHosted) {
                val bmp = RootDisplayClient.captureSnapshot(ctx, pkg) ?: return false
                try {
                    liveW = bmp.width
                    liveH = bmp.height
                    box = Rect(0, 0, liveW, liveH)
                    vision = detectDeltaWelcomePanelOnBitmap(bmp, box)
                } finally {
                    bmp.recycle()
                }
            } else {
                box = readCloneBoundsOrSlot(ctx, pkg, slotIndex, totalSlots)
                // LIVE PIXEL VISION (ported from Pilot App):
                // Only press Receive Key when Delta's "Welcome Back!" card (blue Continue button)
                // is ACTUALLY visible inside this clone window! Zero blind taps, zero wasted cooldowns.
                vision = detectDeltaWelcomePanel(ctx, box)
            }
            if (vision == null || vision.blueScore < 14) {
                return false
            }

            // If ReLife ALREADY has a saved Delta key (e.g. from Put Delta Key or Master License)
            // and Delta still popped up "Welcome Back!", automatically type the saved key into
            // "Enter Key" and tap "Continue" ONCE before asking for a brand-new key link!
            val savedKey = DeltaCloneStorage.getSavedKey(ctx).filterNot { it.isWhitespace() }
            if (savedKey.length >= 6 && lastAutoEnteredKeyByPkg[pkg] != savedKey) {
                lastAutoEnteredKeyByPkg[pkg] = savedKey
                val unlocked = tryAutoEnterSavedKey(ctx, pkg, liveHosted, liveW, liveH, box, vision, savedKey)
                if (unlocked) {
                    return false
                }
            }

            lastNotifyByPkg[pkg] = now
            ensureClipboardAccess(ctx)
            clearClipboardEverywhere(ctx)

            // 3-point vertical sweep around exact detected Receive Key / Get key center (dead-center, -stepY, +stepY)
            val stepY = if (vision.isNewUi && vision.continueHeight > 0) {
                max(5, (vision.continueHeight * 0.28f).roundToInt())
            } else {
                max(8, (vision.cardRect.height() * 0.045f).roundToInt())
            }
            val maxSafeY = (vision.cardRect.bottom - (vision.cardRect.height() * 0.16f).roundToInt())
                .coerceAtLeast(vision.receiveKeyY)
            val tapPoints = listOf(
                vision.cx to vision.receiveKeyY.coerceAtMost(maxSafeY),
                vision.cx to (vision.receiveKeyY - stepY).coerceIn(box.top + 8, maxSafeY),
                vision.cx to (vision.receiveKeyY + stepY).coerceIn(box.top + 8, maxSafeY)
            ).distinct()

            var finalUrl = ""
            for ((tx, ty) in tapPoints) {
                // Stationary 150ms press — Roblox/Delta ImGui drops 0ms instant taps!
                if (liveHosted && liveW > 0 && liveH > 0) {
                    val nx = (tx.toFloat() / liveW.toFloat()).coerceIn(0f, 1f)
                    val ny = (ty.toFloat() / liveH.toFloat()).coerceIn(0f, 1f)
                    pressVirtualDisplay(pkg, nx, ny, 150L)
                } else {
                    pressScreen(tx, ty, 150)
                }

                // Check for full untruncated URL right after press via Direct, Parcel hex, intent/logcat, and 1x1 Peek
                for (attempt in 1..3) {
                    Thread.sleep(if (attempt == 1) 450L else 550L)

                    if (relifeWasForeground) {
                        val direct = readClipboardDirect(ctx).trim()
                        if (isDeltaPortalUrl(direct) || isLikelyCapturedDeltaLink(direct)) {
                            finalUrl = direct
                            break
                        }
                    }

                    val viaParcel = readClipboardViaRoot().trim()
                    if (isDeltaPortalUrl(viaParcel) || isLikelyCapturedDeltaLink(viaParcel)) {
                        finalUrl = viaParcel
                        break
                    }

                    val fromIntent = readBrowserIntentUrl()
                    if (isDeltaPortalUrl(fromIntent)) {
                        finalUrl = fromIntent
                        break
                    }

                    // If Delta just popped Chrome open, kill it immediately before Chromium renderers
                    // spike RAM and OOM-kill ReLife on low-RAM cloud phones.
                    if (attempt == 1 && isBrowserActive(browsers)) {
                        killBrowsers(ctx, browsers)
                    }

                    val viaPeek = readClipboardViaPeekActivity(ctx).trim()
                    if (isDeltaPortalUrl(viaPeek) || isLikelyCapturedDeltaLink(viaPeek)) {
                        finalUrl = viaPeek
                        break
                    }
                }
                if (finalUrl.isNotBlank()) break
            }

            // Immediately stop Chrome / default browser that Delta popped up so it never lags or OOM-kills ReLife
            killBrowsers(ctx, browsers)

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

            // Bring ReLife Console back to foreground cleanly whenever ReLife was active before
            // Delta popped Chrome (prevents dropping to Home Screen after killing Chrome).
            if (relifeWasForeground || !liveHosted || finalUrl.isBlank()) {
                RobloxInspector.execRoot(
                    "am start -n '${ctx.packageName}/.MainActivity' --activity-reorder-to-front >/dev/null 2>&1",
                    timeoutSec = 6L
                )
            }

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

    /**
     * Live pixel-vision detector (ported directly from Pilot App's verified DeltaKeyWatcher):
     *   1. Locates the exact dark-slate vertical Welcome Back card inside the right 85% of `box`.
     *   2. Locates the exact bright-blue/cyan outlined `Continue` button band inside the card.
     *   3. Computes dead-center pixel coords for Continue & Receive Key across 1/2/3/4/6 clones at any DPI.
     */
    private fun detectDeltaWelcomePanel(ctx: Context, box: Rect): DeltaPanelCoords? {
        val ts = System.nanoTime()
        val tmpPath = "/data/local/tmp/relife_dscan_$ts.png"
        val localFile = File(ctx.cacheDir, "dscan_$ts.png")
        try {
            RobloxInspector.execRoot(
                "rm -f '$tmpPath'; (screencap -p '$tmpPath' 2>/dev/null || screencap -p > '$tmpPath' 2>/dev/null); " +
                    "if [ -s '$tmpPath' ]; then cp '$tmpPath' '${localFile.absolutePath}' && chmod 666 '${localFile.absolutePath}'; fi; " +
                    "rm -f '$tmpPath'",
                timeoutSec = 8L
            )
            if (!localFile.exists() || localFile.length() < 1024L) return null
            val bmp = BitmapFactory.decodeFile(localFile.absolutePath) ?: return null
            return try {
                detectDeltaWelcomePanelOnBitmap(bmp, box)
            } finally {
                bmp.recycle()
            }
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { localFile.delete() }
        }
    }

    private fun detectDeltaWelcomePanelOnBitmap(bmp: android.graphics.Bitmap, box: Rect): DeltaPanelCoords? {
        // 1) Try New Delta UI sidebar ("Welcome back!" + Enter text... + solid blue "Continue" + "Get key") first.
        detectNewDeltaSidebarOnBitmap(bmp, box)?.let { return it }
        // 2) Keep full Old Delta UI detector intact for users still on classic Delta UI.
        return detectOldDeltaPanelOnBitmap(bmp, box)
    }

    /**
     * Detects the New Delta Executor UI right sidebar:
     * - Dark slate full-height sidebar RGB ~(15, 22, 32) on the right side (or portrait overlay)
     * - Solid bright-blue filled "-> Continue" pill RGB ~(0, 112, 246)
     * - "Enter text..." field directly above Continue (-13.5% cardH)
     * - "Get key" dark pill directly below Continue (+10.0% cardH)
     */
    private fun detectNewDeltaSidebarOnBitmap(bmp: android.graphics.Bitmap, box: Rect): DeltaPanelCoords? {
        val bL = box.left.coerceIn(0, bmp.width - 2)
        val bT = box.top.coerceIn(0, bmp.height - 2)
        val bR = box.right.coerceIn(bL + 2, bmp.width)
        val bB = box.bottom.coerceIn(bT + 2, bmp.height)
        val bW = bR - bL
        val bH = bB - bT
        if (bW < 180 || bH < 120) return null

        fun isDarkSlate(r: Int, g: Int, b: Int) = r < 48 && g < 58 && b < 74 && b >= r - 4
        fun isSolidBlue(r: Int, g: Int, b: Int) = b > 170 && r < 55 && g > 70 && b > r + 110

        val step = if (bW >= 900 || bH >= 500) 3 else 2
        val xStart = bL + (bW * 0.15f).toInt()
        val yScanTop = bT + 6
        val yScanBot = (bB - 6).coerceAtLeast(yScanTop + 2)

        var bestRunL = -1
        var bestRunR = -1
        var curL = -1
        var x = xStart
        while (x < bR) {
            var panelPx = 0
            var total = 0
            var y = yScanTop
            while (y < yScanBot) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                total++
                if (isDarkSlate(r, g, b) || isSolidBlue(r, g, b)) panelPx++
                y += step
            }
            val ratio = if (total > 0) panelPx.toFloat() / total.toFloat() else 0f
            if (ratio >= 0.62f) {
                if (curL < 0) curL = x
                if ((x - curL) > (bestRunR - bestRunL)) {
                    bestRunL = curL
                    bestRunR = x
                }
            } else {
                curL = -1
            }
            x += step
        }

        val cardW = bestRunR - bestRunL
        if (bestRunL < 0 || cardW < (bW * 0.22f).toInt().coerceAtLeast(80)) return null

        var bestT = -1
        var bestB = -1
        var curT = -1
        var curB = -1
        var vGap = 0
        val maxVGapSteps = max(6, (bH * 0.06f / step).roundToInt())
        var y = bT
        while (y < bB) {
            var panelPx = 0
            var total = 0
            var xx = bestRunL
            while (xx <= bestRunR) {
                val px = bmp.getPixel(xx, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                total++
                if (isDarkSlate(r, g, b) || isSolidBlue(r, g, b)) panelPx++
                xx += step
            }
            val ratio = if (total > 0) panelPx.toFloat() / total.toFloat() else 0f
            if (ratio >= 0.58f) {
                if (curT < 0) curT = y
                curB = y
                vGap = 0
                if ((curB - curT) > (bestB - bestT)) {
                    bestT = curT
                    bestB = curB
                }
            } else {
                vGap++
                if (vGap > maxVGapSteps) curT = -1
            }
            y += step
        }

        val cardH = bestB - bestT
        if (bestT < 0 || cardH < (bH * 0.45f).toInt().coerceAtLeast(110)) return null

        val cardCx = ((bestRunL + bestRunR) / 2).coerceIn(bL + 8, bR - 8)
        val blueTopLimit = bestT + (cardH * 0.28f).toInt()
        val blueBotLimit = bestT + (cardH * 0.68f).toInt()
        val blueXStart = (bestRunL + (cardW * 0.08f).toInt()).coerceAtMost(bestRunR)
        val blueXEnd = (bestRunR - (cardW * 0.08f).toInt()).coerceAtLeast(blueXStart)

        var bestSolidScore = 0
        var contT = -1
        var contB = -1
        var runStart = -1
        var runEnd = -1
        var runScore = 0
        var gap = 0
        val maxBlueGap = max(3, (cardH * 0.02f).roundToInt())

        var by = blueTopLimit
        while (by <= blueBotLimit) {
            var solidBlue = 0
            var totalBx = 0
            var bx = blueXStart
            while (bx <= blueXEnd) {
                val px = bmp.getPixel(bx, by)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                totalBx++
                if (isSolidBlue(r, g, b)) solidBlue++
                bx += 2
            }
            val rowRatio = if (totalBx > 0) solidBlue.toFloat() / totalBx.toFloat() else 0f
            if (rowRatio >= 0.45f) {
                if (runStart < 0) {
                    runStart = by
                    runScore = 0
                }
                runEnd = by
                runScore += solidBlue
                gap = 0
                if (runScore > bestSolidScore) {
                    bestSolidScore = runScore
                    contT = runStart
                    contB = runEnd
                }
            } else {
                gap++
                if (gap > maxBlueGap) {
                    runStart = -1
                    runScore = 0
                }
            }
            by += 1
        }

        val contH = if (contT > 0 && contB >= contT) (contB - contT + 1) else 0
        if (bestSolidScore < 40 || contH < max(6, (cardH * 0.03f).roundToInt())) return null

        val cY = ((contT + contB) / 2).coerceIn(bT + 8, bB - 8)
        val eY = (cY - (cardH * 0.135f).roundToInt()).coerceIn(bT + 8, bB - 8)
        val rY = (cY + (cardH * 0.100f).roundToInt()).coerceIn(bT + 8, bB - 8)

        return DeltaPanelCoords(
            cardRect = Rect(bestRunL, bestT, bestRunR, bestB),
            cx = cardCx,
            enterKeyY = eY,
            continueY = cY,
            receiveKeyY = rY,
            blueScore = bestSolidScore,
            isNewUi = true,
            continueHeight = contH
        )
    }

    private fun detectOldDeltaPanelOnBitmap(bmp: android.graphics.Bitmap, box: Rect): DeltaPanelCoords? {
        val bL = box.left.coerceIn(0, bmp.width - 2)
                val bT = box.top.coerceIn(0, bmp.height - 2)
                val bR = box.right.coerceIn(bL + 2, bmp.width)
                val bB = box.bottom.coerceIn(bT + 2, bmp.height)
                val bW = bR - bL
                val bH = bB - bT
                if (bW < 180 || bH < 120) return null

                val step = if (bW >= 900 || bH >= 500) 3 else 2
                val aspect = bW.toFloat() / bH.toFloat()
                val darkColMinRatio = if (bH > 460 && aspect < 1.35f) 0.34f else 0.48f
                val xStart = bL + (bW * 0.15f).toInt()
                val yScanTop = bT + 6
                val yScanBot = (bB - 6).coerceAtLeast(yScanTop + 2)

                var bestRunL = -1
                var bestRunR = -1
                var curL = -1
                var x = xStart
                while (x < bR) {
                    var dark = 0
                    var total = 0
                    var y = yScanTop
                    while (y < yScanBot) {
                        val px = bmp.getPixel(x, y)
                        val r = Color.red(px)
                        val g = Color.green(px)
                        val b = Color.blue(px)
                        total++
                        if (r < 44 && g < 54 && b < 70 && b >= r - 4) dark++
                        y += step
                    }
                    val ratio = if (total > 0) dark.toFloat() / total.toFloat() else 0f
                    if (ratio >= darkColMinRatio) {
                        if (curL < 0) curL = x
                        if ((x - curL) > (bestRunR - bestRunL)) {
                            bestRunL = curL
                            bestRunR = x
                        }
                    } else {
                        curL = -1
                    }
                    x += step
                }

                val cardW = bestRunR - bestRunL
                if (bestRunL < 0 || cardW < (bW * 0.16f).toInt().coerceAtLeast(70)) return null

                var bestT = -1
                var bestB = -1
                var curT = -1
                var curB = -1
                var vGap = 0
                val maxVGapSteps = max(6, (bH * 0.06f / step).roundToInt())
                var y = bT
                while (y < bB) {
                    var dark = 0
                    var total = 0
                    var xx = bestRunL
                    while (xx <= bestRunR) {
                        val px = bmp.getPixel(xx, y)
                        val r = Color.red(px)
                        val g = Color.green(px)
                        val b = Color.blue(px)
                        total++
                        if (r < 48 && g < 58 && b < 74 && b >= r - 4) dark++
                        xx += step
                    }
                    val ratio = if (total > 0) dark.toFloat() / total.toFloat() else 0f
                    if (ratio >= 0.55f) {
                        if (curT < 0) curT = y
                        curB = y
                        vGap = 0
                        if ((curB - curT) > (bestB - bestT)) {
                            bestT = curT
                            bestB = curB
                        }
                    } else {
                        vGap++
                        if (vGap > maxVGapSteps) curT = -1
                    }
                    y += step
                }

                val cardH = bestB - bestT
                if (bestT < 0 || cardH < (bH * 0.25f).toInt().coerceAtLeast(90)) return null

                val cardCx = ((bestRunL + bestRunR) / 2).coerceIn(bL + 8, bR - 8)
                val blueTopLimit = bestT + (cardH * 0.30f).toInt()
                val blueBotLimit = bestT + (cardH * 0.68f).toInt()
                val blueXStart = (bestRunL + 6).coerceAtMost(bestRunR)
                val blueXEnd = (bestRunR - 6).coerceAtLeast(blueXStart)

                var bestBlueScore = 0
                var contT = -1
                var contB = -1
                var runStart = -1
                var runEnd = -1
                var runScore = 0
                var gap = 0
                val maxBlueGap = max(3, (cardH * 0.025f).roundToInt())

                var by = blueTopLimit
                while (by <= blueBotLimit) {
                    var blue = 0
                    var bx = blueXStart
                    while (bx <= blueXEnd) {
                        val px = bmp.getPixel(bx, by)
                        val r = Color.red(px)
                        val b = Color.blue(px)
                        if (b > r + 20 && b > 95) blue++
                        bx += 2
                    }
                    if (blue >= 2) {
                        if (runStart < 0) {
                            runStart = by
                            runScore = 0
                        }
                        runEnd = by
                        runScore += blue
                        gap = 0
                        if (runScore > bestBlueScore) {
                            bestBlueScore = runScore
                            contT = runStart
                            contB = runEnd
                        }
                    } else {
                        gap++
                        if (gap > maxBlueGap) {
                            runStart = -1
                            runScore = 0
                        }
                    }
                    by += 1
                }

                if (bestBlueScore < 14 || contT <= 0 || contB < contT) return null

                val cY = ((contT + contB) / 2).coerceIn(bT + 8, bB - 8)
                val eY = (cY - (cardH * 0.135f).roundToInt()).coerceIn(bT + 8, bB - 8)
                val rY = (cY + (cardH * 0.125f).roundToInt()).coerceIn(bT + 8, bB - 8)

                return DeltaPanelCoords(
                    cardRect = Rect(bestRunL, bestT, bestRunR, bestB),
                    cx = cardCx,
                    enterKeyY = eY,
                    continueY = cY,
                    receiveKeyY = rY,
                    blueScore = bestBlueScore
                )
    }

    private fun readCloneBoundsOrSlot(ctx: Context, pkg: String, slotIndex: Int, totalSlots: Int): Rect {
        val xml = RobloxInspector.execRoot("cat '/data/data/$pkg/shared_prefs/${pkg}_preferences.xml' 2>/dev/null", timeoutSec = 4L)
        fun readInt(k: String): Int? = Regex("""name="$k"\s+value="(-?\d+)"""").find(xml)?.groupValues?.get(1)?.toIntOrNull()
        val l = readInt("app_cloner_current_window_left")
        val t = readInt("app_cloner_current_window_top")
        val r = readInt("app_cloner_current_window_right")
        val b = readInt("app_cloner_current_window_bottom")
        val m = RobloxInspector.getRealScreenMetrics(ctx)
        val savedW = readInt("app_cloner_window_screen_w")
        val savedH = readInt("app_cloner_window_screen_h")
        if ((savedW == null || savedW == m.width) && (savedH == null || savedH == m.height) &&
            l != null && t != null && r != null && b != null &&
            l >= 0 && t >= 0 && r <= m.width && b <= m.height && (r - l) >= 150 && (b - t) >= 100
        ) {
            return Rect(l, t, r, b)
        }
        return RobloxInspector.computeSlotBounds(m, slotIndex, totalSlots)
    }

    private fun getKnownBrowserPackages(ctx: Context): Set<String> {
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
        return browsers
    }

    private fun readForegroundFocusDump(): String {
        return RobloxInspector.execRoot(
            "dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4; " +
                "dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity' | head -n 2",
            timeoutSec = 4L
        )
    }

    private fun isBrowserActive(browsers: Set<String>): Boolean {
        val dump = readForegroundFocusDump()
        return browsers.any { dump.contains("$it/") }
    }

    private fun killBrowsers(ctx: Context, knownBrowsers: Set<String>? = null) {
        val browsers = knownBrowsers ?: getKnownBrowserPackages(ctx)
        val cmd = browsers.joinToString("; ") { "am force-stop '$it' >/dev/null 2>&1" }
        RobloxInspector.execRoot(cmd, timeoutSec = 10L)
    }

    private fun ensureClipboardAccess(ctx: Context) {
        RobloxInspector.execRoot("cmd appops set ${ctx.packageName} READ_CLIPBOARD allow >/dev/null 2>&1", timeoutSec = 4L)
    }

    private fun tryAutoEnterSavedKey(
        ctx: Context,
        pkg: String,
        liveHosted: Boolean,
        liveW: Int,
        liveH: Int,
        box: Rect,
        vision: DeltaPanelCoords,
        savedKey: String
    ): Boolean {
        return runCatching {
            // 1) Tap "Enter Key" box
            if (liveHosted && liveW > 0 && liveH > 0) {
                val nx = (vision.cx.toFloat() / liveW.toFloat()).coerceIn(0f, 1f)
                val ny = (vision.enterKeyY.toFloat() / liveH.toFloat()).coerceIn(0f, 1f)
                pressVirtualDisplay(pkg, nx, ny, 150L)
            } else {
                pressScreen(vision.cx, vision.enterKeyY, 150)
            }
            Thread.sleep(380L)

            // 2) Inject the saved Delta key directly
            if (liveHosted) {
                RootDisplayClient.sendText(pkg, savedKey, false)
                Thread.sleep((450L + savedKey.length * 22L).coerceAtMost(2400L))
            } else {
                val safeKey = savedKey.replace(Regex("""['"`$\\;<>|&()\s]"""), "")
                if (safeKey.isNotEmpty()) {
                    RobloxInspector.execRoot("input text '$safeKey'", timeoutSec = 6L)
                }
                Thread.sleep(500L)
            }

            // 3) Tap the blue "Continue" button
            if (liveHosted && liveW > 0 && liveH > 0) {
                val nx = (vision.cx.toFloat() / liveW.toFloat()).coerceIn(0f, 1f)
                val ny = (vision.continueY.toFloat() / liveH.toFloat()).coerceIn(0f, 1f)
                pressVirtualDisplay(pkg, nx, ny, 150L)
            } else {
                pressScreen(vision.cx, vision.continueY, 150)
            }

            // 4) Wait for Delta to validate the key with PlatoBoost and dismiss "Welcome Back!"
            Thread.sleep(3500L)
            val after = if (liveHosted) {
                val bmp = RootDisplayClient.captureSnapshot(ctx, pkg)
                if (bmp != null) {
                    try {
                        detectDeltaWelcomePanelOnBitmap(bmp, Rect(0, 0, bmp.width, bmp.height))
                    } finally {
                        bmp.recycle()
                    }
                } else null
            } else {
                detectDeltaWelcomePanel(ctx, box)
            }
            after == null || after.blueScore < 14
        }.getOrDefault(false)
    }

    private fun pressScreen(x: Int, y: Int, holdMs: Int = 150) {
        RobloxInspector.execRoot("input swipe $x $y $x $y $holdMs", timeoutSec = 5L)
    }

    private fun pressVirtualDisplay(pkg: String, nx: Float, ny: Float, holdMs: Long = 150L) {
        RootDisplayClient.touch(pkg, "down", 99, nx, ny)
        runCatching { Thread.sleep(holdMs) }
        RootDisplayClient.touch(pkg, "up", 99, nx, ny)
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
            host.contains("relife-app.netlify.app") || host.contains("relife-app-seven.vercel.app") || host.contains("github.com")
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
