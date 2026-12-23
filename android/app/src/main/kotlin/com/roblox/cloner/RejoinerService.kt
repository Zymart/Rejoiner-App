package com.roblox.cloner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.view.Display
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * Foreground service keeping the ReLife Auto-Rejoiner alive while minimized or screen-locked.
 */
class RejoinerService : Service() {
    companion object {
        const val ACTION_START = "com.roblox.cloner.ACTION_START_REJOINER"
        const val ACTION_RESTORE = "com.roblox.cloner.ACTION_RESTORE_REJOINER"
        const val ACTION_STOP = "com.roblox.cloner.ACTION_STOP_REJOINER"
        private const val CHANNEL_ID = "relife_rejoiner_fg"
        private const val NOTIF_ID = 7101

        fun startService(ctx: Context) {
            val intent = Intent(ctx, RejoinerService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }

        fun restoreService(ctx: Context) {
            val intent = Intent(ctx, RejoinerService::class.java).apply { action = ACTION_RESTORE }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }

        fun stopService(ctx: Context) {
            val intent = Intent(ctx, RejoinerService::class.java).apply { action = ACTION_STOP }
            ctx.startService(intent)
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    // A portrait-locked activity can be letterboxed and miss the physical rotation.
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                RejoinerEngine.onLandscapeDetected(this@RejoinerService)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayListener, null)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                RejoinerOverlayController.hide()
                RejoinerEngine.stop(this, clearSavedState = true)
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                ensureChannel()
                val notif = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                if (RejoinerEngine.loadConfig(this).keepAwake) {
                    acquireWakeLock()
                }
                RejoinerEngine.start(this, skipPurge = false, restoreFromSaved = false)
                return START_STICKY
            }
            // ACTION_RESTORE AND null intent (Android START_STICKY restart after memory reclaim)
            // MUST NEVER purge already-running Roblox clones!
            else -> {
                ensureChannel()
                val notif = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                if (RejoinerEngine.loadConfig(this).keepAwake) {
                    acquireWakeLock()
                }
                RejoinerEngine.start(this, skipPurge = true, restoreFromSaved = true)
                return START_STICKY
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            RejoinerEngine.onLandscapeDetected(this)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep Rejoiner running even if the user swipes ReLife out of Recents!
        if (RejoinerEngine.shouldRestoreOnLaunch(this)) {
            runCatching { restoreService(applicationContext) }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener)
        // Keep persisted running/paused state intact when Android updates or restarts the service
        RejoinerEngine.stop(this, clearSavedState = false)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relife:rejoiner").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "ReLife Auto-Rejoiner",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Keeps ReLife Auto-Rejoiner monitoring clones in the background"
                    }
                )
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ReLife Auto-Rejoiner Active")
            .setContentText("Monitoring Roblox clones in the background")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
