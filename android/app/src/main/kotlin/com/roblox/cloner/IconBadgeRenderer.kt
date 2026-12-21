package com.roblox.cloner

import android.graphics.*
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Renders a crisp corner slot badge (`#1`..`#12`) + optional hue shift directly onto
 * Roblox / Delta mipmap PNG/WebP icons so cloned icons look unmistakable on the launcher.
 */
object IconBadgeRenderer {

    fun isLauncherIconEntry(entryName: String): Boolean {
        val lo = entryName.lowercase()
        if (!lo.startsWith("res/mipmap") && !lo.startsWith("res/drawable")) return false
        if (!lo.endsWith(".png") && !lo.endsWith(".webp")) return false
        return lo.contains("ic_launcher") && !lo.contains("_background.")
    }

    fun badgeIconBytes(
        rawBytes: ByteArray,
        entryName: String,
        slotNumber: Int,
        badgeColorArgb: Int,
        hueShiftDeg: Float
    ): ByteArray {
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val w = decoded.width
        val h = decoded.height
        if (w < 24 || h < 24) {
            decoded.recycle()
            return rawBytes
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (hueShiftDeg != 0f) {
            paint.colorFilter = ColorMatrixColorFilter(createHueMatrix(hueShiftDeg))
        }
        canvas.drawBitmap(decoded, 0f, 0f, paint)
        decoded.recycle()

        // Draw neon slot pill at bottom-right (inset cleanly for adaptive icon safe zone)
        val isForeground = entryName.lowercase().contains("foreground")
        val inset = if (isForeground) (w * 0.20f) else (w * 0.05f)
        val radius = max(7f, w * if (isForeground) 0.145f else 0.20f)
        val cx = w - inset - radius
        val cy = h - inset - radius

        // Dark outer obsidian halo
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xEE060913.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius * 1.15f, haloPaint)

        // Bright accent fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = badgeColorArgb or 0xFF000000.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Crisp white rim
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, radius * 0.14f)
        }
        canvas.drawCircle(cx, cy, radius, rimPaint)

        // Slot digit text
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF050811.toInt()
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = radius * (if (slotNumber >= 10) 1.05f else 1.25f)
        }
        val label = slotNumber.toString()
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, cx, textY, textPaint)

        val bos = ByteArrayOutputStream()
        val isWebp = entryName.lowercase().endsWith(".webp")
        val format = if (isWebp && Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSLESS
        } else if (isWebp) {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        } else {
            Bitmap.CompressFormat.PNG
        }
        out.compress(format, 95, bos)
        out.recycle()
        return bos.toByteArray()
    }

    private fun createHueMatrix(deg: Float): ColorMatrix {
        val rad = Math.toRadians(deg.toDouble())
        val cosA = kotlin.math.cos(rad).toFloat()
        val sinA = kotlin.math.sin(rad).toFloat()
        val lumR = 0.213f
        val lumG = 0.715f
        val lumB = 0.072f
        val mat = floatArrayOf(
            lumR + cosA * (1 - lumR) + sinA * (-lumR), lumG + cosA * (-lumG) + sinA * (-lumG), lumB + cosA * (-lumB) + sinA * (1 - lumB), 0f, 0f,
            lumR + cosA * (-lumR) + sinA * 0.143f, lumG + cosA * (1 - lumG) + sinA * 0.140f, lumB + cosA * (-lumB) + sinA * (-0.283f), 0f, 0f,
            lumR + cosA * (-lumR) + sinA * (-(1 - lumR)), lumG + cosA * (-lumG) + sinA * lumG, lumB + cosA * (1 - lumB) + sinA * lumB, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        return ColorMatrix(mat)
    }
}
