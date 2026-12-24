package com.roblox.cloner

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.VideoView

/**
 * Fullscreen pure-black native video splash screen playing `res/raw/relife_intro.mp4`.
 * Plays immediately on cold start before Flutter initializes, with tap-to-skip and a safety timeout.
 */
class SplashActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var navigated = false
    private var videoView: VideoView? = null

    private val watchdog = Runnable { openMain() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Pre-warm root probe + saved license check in parallel while splash opens!
        LicenseManager.prewarmAsync(applicationContext)

        // When Rejoiner is already active (or persisted across a memory restart), jump straight into Console!
        if (RejoinerEngine.isRunning() || RejoinerEngine.shouldRestoreOnLaunch(this)) {
            openMain()
            return
        }

        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        window.decorView.setBackgroundColor(Color.BLACK)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { openMain() }
        }

        val vv = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
            }
            setOnPreparedListener { mp ->
                mp.isLooping = false
                mp.setVolume(0f, 0f)
                start()
            }
            setOnCompletionListener { openMain() }
            setOnErrorListener { _, _, _ ->
                openMain()
                true
            }
            setOnClickListener { openMain() }
        }
        videoView = vv
        root.addView(vv)
        setContentView(root)

        val uri = Uri.parse("android.resource://$packageName/${R.raw.relife_intro}")
        runCatching {
            vv.setVideoURI(uri)
        }.onFailure {
            openMain()
        }

        // Safety watchdog in case a device decoder stalls on startup
        handler.postDelayed(watchdog, 4800L)
    }

    private fun openMain() {
        if (navigated) return
        navigated = true
        handler.removeCallbacks(watchdog)
        runCatching { videoView?.stopPlayback() }
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(watchdog)
        runCatching { videoView?.stopPlayback() }
        super.onDestroy()
    }
}
