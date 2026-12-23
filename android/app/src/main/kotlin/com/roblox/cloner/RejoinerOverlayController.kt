package com.roblox.cloner

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Always-on-top mini floating control pill rendered ABOVE all Roblox clone windows.
 * Contains ONLY two compact icon buttons:
 *  - Pause / Resume (2 vertical bars when running -> right-pointing triangle when paused)
 *  - Stop (solid red square/box)
 * Draggable so the user can reposition it anytime without hiding behind any clone.
 */
object RejoinerOverlayController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var rootView: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var pauseBtnView: View? = null
    private var pauseIconView: View? = null
    private var density: Float = 1f

    fun showOrUpdate(ctx: Context, isPaused: Boolean) {
        val appCtx = ctx.applicationContext
        mainHandler.post {
            if (!canDraw(appCtx)) return@post
            if (rootView == null) {
                attachOverlay(appCtx, isPaused)
            } else {
                updatePauseVisual(appCtx, isPaused)
            }
        }
    }

    // Reposition the controls when Android changes the display geometry.
    fun refreshGeometry(ctx: Context) {
        mainHandler.post {
            if (!RejoinerEngine.isRunning() || !canDraw(ctx)) return@post
            rootView?.let { view -> runCatching { wm?.removeViewImmediate(view) } }
            rootView = null
            attachOverlay(ctx.applicationContext, RejoinerEngine.isPaused())
        }
    }

    private fun movePill(view: View, params: WindowManager.LayoutParams, x: Int, y: Int) {
        val screen = RobloxInspector.getRealScreenMetrics(view.context)
        params.x = x.coerceIn(screen.insetLeft, maxOf(screen.insetLeft, screen.width - screen.insetRight - view.width))
        params.y = y.coerceIn(screen.statusBarH, maxOf(screen.statusBarH, screen.height - screen.navBarH - view.height))
    }

    fun hide() {
        mainHandler.post {
            val view = rootView
            if (view != null && wm != null) {
                runCatching { wm?.removeViewImmediate(view) }
            }
            rootView = null
            pauseBtnView = null
            pauseIconView = null
            lp = null
        }
    }

    private fun canDraw(ctx: Context): Boolean {
        return !LiveDashboard.enabled() && !LiveDashboard.isPersistedEnabled(ctx) &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx))
    }

    private fun attachOverlay(ctx: Context, isPaused: Boolean) {
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        wm = manager
        density = ctx.resources.displayMetrics.density

        fun dp(v: Float): Int = Math.round(v * density)

        val pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = GradientDrawable().apply {
                setColor(0xEE070C14.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1.4f), 0xAA22C55E.toInt())
            }
            elevation = dp(12f).toFloat()
        }

        // Pause / Resume icon button (2 bars <-> right-pointing triangle)
        val pauseBtn = FrameLayout(ctx).apply {
            val sz = dp(44f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            isClickable = true
            isFocusable = false
        }
        val iconHolder = FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        pauseBtn.addView(iconHolder)
        pauseBtn.setOnClickListener {
            if (RejoinerEngine.isPaused()) {
                RejoinerEngine.resume(ctx)
            } else {
                RejoinerEngine.pause(ctx)
            }
        }

        // Spacer
        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10f), 1)
        }

        // Red Stop square/box button
        val stopBtn = FrameLayout(ctx).apply {
            val sz = dp(44f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = GradientDrawable().apply {
                setColor(0xFFEF4444.toInt())
                cornerRadius = dp(12f).toFloat()
            }
            isClickable = true
            isFocusable = false
        }
        val stopSquare = View(ctx).apply {
            val inner = dp(16f)
            layoutParams = FrameLayout.LayoutParams(inner, inner, Gravity.CENTER)
            background = GradientDrawable().apply {
                setColor(0xFF070C14.toInt())
                cornerRadius = dp(3f).toFloat()
            }
        }
        stopBtn.addView(stopSquare)
        stopBtn.setOnClickListener {
            runCatching { RejoinerService.stopService(ctx) }
            hide()
        }

        pill.addView(pauseBtn)
        pill.addView(spacer)
        pill.addView(stopBtn)

        pauseBtnView = pauseBtn
        pauseIconView = iconHolder
        updatePauseVisual(ctx, isPaused)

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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            val m = RobloxInspector.getRealScreenMetrics(ctx)
            val estW = dp(118f)
            val estH = dp(60f)
            // Keep the center of the game stack clear.
            x = (m.width - m.insetRight - estW - dp(8f)).coerceAtLeast(m.insetLeft)
            y = (m.height - m.navBarH - estH - dp(8f)).coerceAtLeast(m.statusBarH)
        }

        // Allow dragging the mini control pill anywhere over the Roblox grid
        pill.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var dragged = false

            override fun onTouch(v: View, ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        downY = ev.rawY
                        startX = params.x
                        startY = params.y
                        dragged = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = Math.round(ev.rawX - downX)
                        val dy = Math.round(ev.rawY - downY)
                        if (!dragged && (Math.abs(dx) > 6 || Math.abs(dy) > 6)) dragged = true
                        if (dragged) {
                            movePill(pill, params, startX + dx, startY + dy)
                            runCatching { manager.updateViewLayout(pill, params) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return dragged
                }
                return false
            }
        })

        // Also enable drag-on-pill when touching the buttons (only if moved past slop)
        attachDragSupport(pauseBtn, params, manager, pill)
        attachDragSupport(stopBtn, params, manager, pill)

        rootView = pill
        lp = params
        runCatching { manager.addView(pill, params) }.onFailure {
            rootView = null
            lp = null
        }
    }

    private fun attachDragSupport(
        btn: View,
        params: WindowManager.LayoutParams,
        manager: WindowManager,
        pill: View
    ) {
        btn.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var moved = false

            override fun onTouch(v: View, ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        downY = ev.rawY
                        startX = params.x
                        startY = params.y
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = Math.round(ev.rawX - downX)
                        val dy = Math.round(ev.rawY - downY)
                        if (!moved && (Math.abs(dx) > 10 || Math.abs(dy) > 10)) moved = true
                        if (moved) {
                            movePill(pill, params, startX + dx, startY + dy)
                            runCatching { manager.updateViewLayout(pill, params) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) v.performClick()
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> return true
                }
                return false
            }
        })
    }

    private fun updatePauseVisual(ctx: Context, isPaused: Boolean) {
        fun dp(v: Float): Int = Math.round(v * density)
        val btn = pauseBtnView ?: return
        val holder = pauseIconView as? FrameLayout ?: return
        val bgColor = if (isPaused) 0xFF22C55E.toInt() else 0xFFF59E0B.toInt()

        btn.background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(12f).toFloat()
        }
        (rootView?.background as? GradientDrawable)?.setStroke(
            dp(1.4f),
            if (isPaused) 0xAAF59E0B.toInt() else 0xAA22C55E.toInt()
        )

        holder.removeAllViews()
        if (!isPaused) {
            // 2 vertical pause bars
            val bars = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }
            val barW = dp(5f)
            val barH = dp(18f)
            val b1 = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(barW, barH)
                background = GradientDrawable().apply {
                    setColor(0xFF070C14.toInt())
                    cornerRadius = dp(2f).toFloat()
                }
            }
            val gap = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(5f), 1)
            }
            val b2 = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(barW, barH)
                background = GradientDrawable().apply {
                    setColor(0xFF070C14.toInt())
                    cornerRadius = dp(2f).toFloat()
                }
            }
            bars.addView(b1)
            bars.addView(gap)
            bars.addView(b2)
            holder.addView(bars)
        } else {
            // Right-pointing triangle (Resume)
            val tri = object : View(ctx) {
                private val path = android.graphics.Path()
                private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF070C14.toInt()
                    style = android.graphics.Paint.Style.FILL
                }

                override fun onDraw(canvas: android.graphics.Canvas) {
                    super.onDraw(canvas)
                    val w = width.toFloat()
                    val h = height.toFloat()
                    path.reset()
                    path.moveTo(w * 0.16f, h * 0.08f)
                    path.lineTo(w * 0.92f, h * 0.5f)
                    path.lineTo(w * 0.16f, h * 0.92f)
                    path.close()
                    canvas.drawPath(path, paint)
                }
            }.apply {
                val sz = dp(20f)
                layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.CENTER)
                setBackgroundColor(Color.TRANSPARENT)
            }
            holder.addView(tri)
        }
    }
}
