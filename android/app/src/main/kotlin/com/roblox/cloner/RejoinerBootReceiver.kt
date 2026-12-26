package com.roblox.cloner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts the standalone ReLife Auto-Rejoiner on device boot if enabled in Configure tab.
 */
class RejoinerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                LicenseManager.confirmSelfUpdate(context)
                // ReLife just updated itself — restore running/paused state without killing active clones!
                RejoinerEngine.restoreIfPersisted(context)
                recoverInterruptedPreview(context)
            }
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                val cfg = RejoinerEngine.loadConfig(context)
                if (cfg.autoStartOnBoot && LicenseManager.getSavedKey(context).isNotBlank()) {
                    runCatching { RejoinerService.startService(context) }
                }
                recoverInterruptedPreview(context)
            }
        }
    }

    private fun recoverInterruptedPreview(context: Context) {
        val result = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                LegacyDisplayRestore.check(app, "pending")
            } finally {
                result.finish()
            }
        }.start()
    }
}
