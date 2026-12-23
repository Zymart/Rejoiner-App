package com.roblox.cloner

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Shows a compact right-edge floating pill + system notification whenever a NON-FORCED
 * ReLife update is available — works even when the ReLife app UI is closed/minimized.
 * Tapping either opens ReLife so the user can update when ready (never auto-updates).
 */
object UpdateOverlayController {
    private const val CHANNEL_ID = "relife_updates"
    private const val NOTIF_ID = 7202
    private const val PREF_NAME = "relife_update_notice"
    private const val KEY_DISMISSED_TAG = "dismissed_tag"
    private const val CHECK_INTERVAL_MS = 5 * 60 * 1000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastCheckMs = AtomicLong(0L)
    private val checking = AtomicBoolean(false)

    private var wm: WindowManager? = null
    private var rootView: View? = null
    private var currentTag: String = ""
    private var density: Float = 1f

    fun show(ctx: Context, version: String, notes: String = "", epoch: Int = 0) {
        val appCtx = ctx.applicationContext
        val cleanVer = version.trim().ifBlank { "New" }
        val tag = "${cleanVer}_$epoch"
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val dismissed = prefs.getString(KEY_DISMISSED_TAG, "").orEmpty()

        // Always keep Android system notification updated when a non-forced update exists
        postNotification(appCtx, cleanVer, notes, tag)

        if (dismissed == tag) return
        mainHandler.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appCtx)) {
                return@post
            }
            if (rootView != null && currentTag == tag) return@post
            removeOverlayView()
            attachPill(appCtx, cleanVer, tag)
        }
    }

    fun hide(ctx: Context) {
        val appCtx = ctx.applicationContext
        mainHandler.post { removeOverlayView() }
        runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
        }
    }

    fun checkInBackgroundIfDue(ctx: Context) {
        val now = System.currentTimeMillis()
        val prev = lastCheckMs.get()
        if (prev > 0L && (now - prev) < CHECK_INTERVAL_MS) return
        if (!checking.compareAndSet(false, true)) return
        lastCheckMs.set(now)
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val baseUrl = LicenseManager.getServerUrl(appCtx).trimEnd('/')
                val conn = (URL("$baseUrl/.netlify/functions/config").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val obj = JSONObject(body)
                val latest = obj.optString("latestAppVersion", "").trim()
                val force = obj.optBoolean("forceUpdate", false)
                val notes = obj.optString("updateNotes", "").trim()
                val epoch = obj.optInt("updateEpoch", 0)
                val installed = runCatching {
                    appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName ?: "1.0"
                }.getOrDefault("1.0")
                val newer = latest.isNotBlank() && DeltaUpdateDetector.compareVersions(latest, installed) > 0
                if (newer && !force) {
                    show(appCtx, latest, notes, epoch)
                } else if (!newer) {
                    hide(appCtx)
                }
            } catch (_: Throwable) {
            } finally {
                checking.set(false)
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun postNotification(ctx: Context, version: String, notes: String, tag: String) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "ReLife Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Notifies when a new ReLife update is available"
                    }
                )
            }
            val openIntent = PendingIntent.getActivity(
                ctx,
                7202,
                Intent(ctx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    putExtra("relife_open_update", tag)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val text = if (notes.isNotBlank()) {
                "$notes — Tap to open ReLife and update."
            } else {
                "Tap to open ReLife and update when you're ready."
            }
            val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("New ReLife Update • v$version")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(NOTIF_ID, notif)
        }
    }

    private fun attachPill(ctx: Context, version: String, tag: String) {
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        wm = manager
        density = ctx.resources.displayMetrics.density
        fun dp(v: Float): Int = Math.round(v * density)

        val pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
            background = GradientDrawable().apply {
                setColor(0xF2081018.toInt())
                val r = dp(16f).toFloat()
                cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                setStroke(dp(1.4f), 0xCC22C55E.toInt())
            }
            elevation = dp(10f).toFloat()
        }

        val dot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { rightMargin = dp(7f) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF22C55E.toInt())
            }
        }
        val label = TextView(ctx).apply {
            text = "NEW UPDATE\nv$version"
            setTextColor(0xFFEAFDF2.toInt())
            textSize = 10.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setLineSpacing(dp(1f).toFloat(), 1f)
        }
        val closeBtn = TextView(ctx).apply {
            text = "×"
            setTextColor(0xFF94A3B8.toInt())
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(2f), dp(4f), dp(2f))
            setOnClickListener {
                ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_DISMISSED_TAG, tag).apply()
                removeOverlayView()
            }
        }

        pill.addView(dot)
        pill.addView(label)
        pill.addView(closeBtn)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 0
            y = dp(110f)
        }

        var startY = 0
        var downRawY = 0f
        var moved = false
        pill.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    downRawY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downRawY
                    if (kotlin.math.abs(dy) > dp(6f)) moved = true
                    if (moved) {
                        params.y = (startY + dy.toInt()).coerceAtLeast(dp(36f))
                        runCatching { manager.updateViewLayout(pill, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        runCatching {
                            ctx.startActivity(
                                Intent(ctx, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                }
                            )
                        }
                        removeOverlayView()
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            manager.addView(pill, params)
            rootView = pill
            currentTag = tag
        }
    }

    private fun removeOverlayView() {
        val v = rootView
        if (v != null && wm != null) {
            runCatching { wm?.removeViewImmediate(v) }
        }
        rootView = null
        currentTag = ""
    }
}
