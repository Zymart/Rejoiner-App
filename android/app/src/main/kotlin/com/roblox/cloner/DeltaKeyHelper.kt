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
    val continueHeight: Int = 0,
    val continueTop: Int = 0,
    val continueBottom: Int = 0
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
    private const val EMPTY_RETRY_MS = 45 * 1000L
    private const val MAX_SILENT_EMPTY_RETRIES = 2

    private val DELTA_PORTAL_HOSTS = listOf(
        "platorelay.com", "platorelay.net", "platorelay.app", "platorelay.gg",
        "platoboost.com", "platoboost.app", "platoboost.net", "platoboost.gg", "plato.gg",
        "deltaexploits.gg", "deltaexploits.net", "deltaexploits.com",
        "delta-executor.com", "deltaexecuter.com", "delta.gg",
        "luarmor.net", "spdmteam.com",
        "lootlabs.gg", "loot-link.com", "loot-links.com",
        "lootdest.org", "lootdest.com", "linkvertise.com", "link-target.net",
        "link-to.net", "direct-link.net", "work.ink", "bstlar.com",
        "keyrblx.com", "pandadevelopment.net", "rekonise.com", "linkunlocker.com"
    )

    private val inFlight = AtomicBoolean(false)
    private val lastNotifyByPkg = ConcurrentHashMap<String, Long>()
    private val emptyCaptureCountByPkg = ConcurrentHashMap<String, Int>()
    private val lastAutoEnteredKeyByPkg = ConcurrentHashMap<String, String>()
    private val lastGlobalLinkSentMs = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var peekLatch: CountDownLatch? = null
    @Volatile private var peekResult: String = ""

    fun clearAutoEnterHistory() {
        lastAutoEnteredKeyByPkg.clear()
        lastNotifyByPkg.clear()
        emptyCaptureCountByPkg.clear()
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
            var box: Rect
            var vision: DeltaPanelCoords?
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
                // Re-snapshot after failed auto-enter so Get key coordinates are fresh
                // (IME dismissal or error toast can shift or close the panel).
                if (liveHosted) {
                    val refreshedBmp = RootDisplayClient.captureSnapshot(ctx, pkg)
                    if (refreshedBmp != null) {
                        try {
                            liveW = refreshedBmp.width
                            liveH = refreshedBmp.height
                            box = Rect(0, 0, liveW, liveH)
                            vision = detectDeltaWelcomePanelOnBitmap(refreshedBmp, box)
                        } finally {
                            refreshedBmp.recycle()
                        }
                    }
                } else {
                    vision = detectDeltaWelcomePanel(ctx, box)
                }
                if (vision == null || vision.blueScore < 14) {
                    return false
                }
            }

            val activeVision = vision
            ensureClipboardAccess(ctx)
            clearClipboardEverywhere(ctx)

            // Targeted sweep around exact detected Get key / Receive Key pill.
            // On New Delta UI, strictly clamp below Continue bottom so NO tap ever hits Continue!
            val stepY = if (activeVision.isNewUi && activeVision.continueHeight > 0) {
                max(4, (activeVision.continueHeight * 0.25f).roundToInt())
            } else {
                max(8, (activeVision.cardRect.height() * 0.045f).roundToInt())
            }
            val minSafeY = if (activeVision.isNewUi && activeVision.continueBottom > 0) {
                (activeVision.continueBottom + max(3, (activeVision.continueHeight * 0.15f).roundToInt()))
                    .coerceAtMost(box.bottom - 8)
            } else {
                box.top + 8
            }
            val maxSafeY = (activeVision.cardRect.bottom - (activeVision.cardRect.height() * 0.14f).roundToInt())
                .coerceAtLeast(activeVision.receiveKeyY)
                .coerceAtLeast(minSafeY)
            val clampedCenterY = activeVision.receiveKeyY.coerceIn(minSafeY, maxSafeY)
            val tapPoints = buildList {
                add(activeVision.cx to clampedCenterY)
                add(activeVision.cx to (clampedCenterY + stepY).coerceIn(minSafeY, maxSafeY))
                add(activeVision.cx to (clampedCenterY - stepY).coerceIn(minSafeY, maxSafeY))
                if (activeVision.isNewUi) {
                    val leftBtnX = (activeVision.cardRect.left + (activeVision.cardRect.width() * 0.34f).roundToInt())
                        .coerceIn(box.left + 8, box.right - 8)
                    add(leftBtnX to clampedCenterY)
                }
            }.distinct()

            var finalUrl = ""
            for ((tx, ty) in tapPoints) {
                // Stationary 160ms press — Roblox/Delta ImGui drops 0ms instant taps!
                if (liveHosted && liveW > 0 && liveH > 0) {
                    val nx = (tx.toFloat() / liveW.toFloat()).coerceIn(0f, 1f)
                    val ny = (ty.toFloat() / liveH.toFloat()).coerceIn(0f, 1f)
                    pressVirtualDisplay(pkg, nx, ny, 160L)
                } else {
                    pressScreen(tx, ty, 160)
                }

                // Poll up to ~3.1s per tap (New Delta UI may fetch the PlatoBoost session link
                // asynchronously before copying it to the clipboard). Breaks immediately on hit!
                val pollDelays = longArrayOf(400L, 450L, 500L, 550L, 600L, 600L)
                for (attemptIdx in pollDelays.indices) {
                    Thread.sleep(pollDelays[attemptIdx])
                    val captured = captureClipboardOrIntent(
                        ctx = ctx,
                        allowPeek = (attemptIdx == 1 || attemptIdx == 3 || attemptIdx == 5)
                    )
                    if (captured.isNotBlank()) {
                        finalUrl = captured
                        break
                    }
                    // If Delta popped Chrome open, kill it right AFTER reading browser intents
                    // so Chromium renderers never OOM-kill ReLife on low-RAM cloud phones.
                    if (attemptIdx == 0 && isBrowserActive(browsers)) {
                        killBrowsers(ctx, browsers)
                    }
                }
                if (finalUrl.isNotBlank()) break
            }

            // Immediately stop Chrome / default browser that Delta popped up so it never lags or OOM-kills ReLife
            killBrowsers(ctx, browsers)

            // One more check right after killing browser in case browser was holding focus
            if (finalUrl.isBlank()) {
                Thread.sleep(350L)
                finalUrl = captureClipboardOrIntent(ctx = ctx, allowPeek = true)
            }

            // Bring ReLife Console back to foreground cleanly whenever ReLife was active before
            // Delta popped Chrome (prevents dropping to Home Screen after killing Chrome).
            if (relifeWasForeground || !liveHosted || finalUrl.isBlank()) {
                RobloxInspector.execRoot(
                    "am start -n '${ctx.packageName}/.MainActivity' --activity-reorder-to-front >/dev/null 2>&1",
                    timeoutSec = 6L
                )
            }

            // Final direct + daemon check now that ReLife holds focus
            if (finalUrl.isBlank()) {
                Thread.sleep(450L)
                finalUrl = captureClipboardOrIntent(ctx = ctx, allowPeek = false)
            }

            if (finalUrl.isNotBlank()) {
                emptyCaptureCountByPkg.remove(pkg)
                lastNotifyByPkg[pkg] = System.currentTimeMillis()
                lastGlobalLinkSentMs.set(System.currentTimeMillis())
                clearClipboardEverywhere(ctx)
            } else {
                // Do NOT spam link-less notifications on a transient capture miss!
                // Retry automatically in 45s up to MAX_SILENT_EMPTY_RETRIES times before
                // falling back to a link-less alert.
                val misses = (emptyCaptureCountByPkg[pkg] ?: 0) + 1
                if (misses <= MAX_SILENT_EMPTY_RETRIES) {
                    emptyCaptureCountByPkg[pkg] = misses
                    lastNotifyByPkg[pkg] = System.currentTimeMillis() - COOLDOWN_MS + EMPTY_RETRY_MS
                    return false
                }
                emptyCaptureCountByPkg.remove(pkg)
                lastNotifyByPkg[pkg] = System.currentTimeMillis()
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
                    append("_(Could not auto-copy Delta key link after retries — open the clone in Live Dashboard and tap Get key.)_\n")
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
        // Anchor Enter text and Get key directly to contT / contB + contH so Eco (320x180),
        // Fast (640x360), SD (960x540), and Portrait resolutions all hit dead-center.
        val eY = (contT - (contH * 1.05f).roundToInt())
            .coerceIn(bestT + 8, (contT - 4).coerceAtLeast(bestT + 8))

        // Visually locate the dark rounded "Get key" pill directly below Continue
        // (fill RGB ~28,40,54 vs sidebar background ~15,22,32), falling back to contB + 0.67*contH.
        fun isGetKeyPill(r: Int, g: Int, b: Int): Boolean {
            val sum = r + g + b
            return r in 20..68 && g in 28..82 && b in 40..98 && sum >= 86 && b >= r + 6
        }
        val getKeyScanTop = (contB + 2).coerceAtMost(bestB - 4)
        val getKeyScanBot = (contB + (contH * 1.9f).roundToInt()).coerceAtMost(bestB - 8)
        var gkBestScore = 0
        var gkT = -1
        var gkB = -1
        var gkRunStart = -1
        var gkRunEnd = -1
        var gkRunScore = 0
        var gkGap = 0
        var gy = getKeyScanTop
        while (gy <= getKeyScanBot) {
            var pillPx = 0
            var totalGx = 0
            var gx = blueXStart
            while (gx <= blueXEnd) {
                val px = bmp.getPixel(gx, gy)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                totalGx++
                if (isGetKeyPill(r, g, b)) pillPx++
                gx += 2
            }
            val rowRatio = if (totalGx > 0) pillPx.toFloat() / totalGx.toFloat() else 0f
            if (rowRatio >= 0.35f) {
                if (gkRunStart < 0) {
                    gkRunStart = gy
                    gkRunScore = 0
                }
                gkRunEnd = gy
                gkRunScore += pillPx
                gkGap = 0
                if (gkRunScore > gkBestScore) {
                    gkBestScore = gkRunScore
                    gkT = gkRunStart
                    gkB = gkRunEnd
                }
            } else {
                gkGap++
                if (gkGap > 3) {
                    gkRunStart = -1
                    gkRunScore = 0
                }
            }
            gy += 1
        }
        val detectedGetKeyH = if (gkT > 0 && gkB >= gkT) (gkB - gkT + 1) else 0
        val minGetKeyY = (contB + max(3, (contH * 0.20f).roundToInt())).coerceAtMost(bB - 8)
        val fallbackGetKeyY = (contB + (contH * 0.67f).roundToInt()).coerceIn(minGetKeyY, bB - 8)
        val rY = if (detectedGetKeyH >= max(4, (contH * 0.45f).roundToInt())) {
            ((gkT + gkB) / 2).coerceIn(minGetKeyY, bB - 8)
        } else {
            fallbackGetKeyY
        }

        return DeltaPanelCoords(
            cardRect = Rect(bestRunL, bestT, bestRunR, bestB),
            cx = cardCx,
            enterKeyY = eY,
            continueY = cY,
            receiveKeyY = rY,
            blueScore = bestSolidScore,
            isNewUi = true,
            continueHeight = contH,
            continueTop = contT,
            continueBottom = contB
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

            // 2) Inject the saved Delta key directly (enter=true commits the input box & closes IME)
            if (liveHosted) {
                RootDisplayClient.sendText(pkg, savedKey, true)
                Thread.sleep((500L + savedKey.length * 22L).coerceAtMost(2400L))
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
        RootDisplayClient.clearClipboard()
    }

    private fun captureClipboardOrIntent(ctx: Context, allowPeek: Boolean): String {
        val viaDaemon = RootDisplayClient.readClipboard(ctx).trim()
        if (isDeltaPortalUrl(viaDaemon) || isLikelyCapturedDeltaLink(viaDaemon)) return viaDaemon

        val direct = readClipboardDirect(ctx).trim()
        if (isDeltaPortalUrl(direct) || isLikelyCapturedDeltaLink(direct)) return direct

        val viaRoot = readClipboardViaRoot().trim()
        if (isDeltaPortalUrl(viaRoot) || isLikelyCapturedDeltaLink(viaRoot)) return viaRoot

        val fromIntent = readBrowserIntentUrl()
        if (isDeltaPortalUrl(fromIntent)) return fromIntent

        if (allowPeek) {
            val viaPeek = readClipboardViaPeekActivity(ctx).trim()
            if (isDeltaPortalUrl(viaPeek) || isLikelyCapturedDeltaLink(viaPeek)) return viaPeek
        }
        return ""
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

    /**
     * Strictly read-only shell fallback for clipboard URLs (Android 14+ `cmd clipboard` and `dumpsys clipboard`).
     * Never invokes hardcoded `service call clipboard 3`, which maps to `clearPrimaryClip` on Android 13/14!
     */
    private fun readClipboardViaRoot(): String {
        val raw = RobloxInspector.execRoot(
            "(cmd clipboard get-primary-clip 2>/dev/null || true); " +
                "(dumpsys clipboard 2>/dev/null | head -n 80 || true)",
            timeoutSec = 4L
        )
        if (raw.isBlank()) return ""
        val urls = Regex("""https?://[^\s\x00-\x1f\x7f"'<>\\{}\[\]|^`]+""")
            .findAll(raw)
            .map { it.value.trim().trimEnd('.', ',', ';', ')', ']') }
            .filter { it.length >= 16 && !it.contains("...") && !it.contains("…") }
            .toList()
        return urls.firstOrNull { isDeltaPortalUrl(it) }
            ?: urls.firstOrNull { isLikelyCapturedDeltaLink(it) }
            ?: ""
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
                "logcat -d -t 600 2>/dev/null | grep -iE 'platoboost|platorelay|auth\\.plato|gateway\\.plato|luarmor|deltaexploits|deltaexecuter|spdmteam|work\\.ink|loot-link|lootlabs|lootdest|linkvertise|keyrblx|pandadevelopment' | tail -n 30",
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
