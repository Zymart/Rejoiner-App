package com.roblox.cloner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts the standalone ReLife Auto-Rejoiner on device boot if enabled in Configure tab.
 */
class RejoinerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        val cfg = RejoinerEngine.loadConfig(context)
        if (cfg.autoStartOnBoot && LicenseManager.getSavedKey(context).isNotBlank()) {
            runCatching { RejoinerService.startService(context) }
        }
    }
}
