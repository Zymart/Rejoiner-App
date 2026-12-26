package com.roblox.cloner

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Retire the phone-wide display override from 1.0.161–162 without creating new ones. */
object LegacyDisplayRestore {
    private fun screen(): FullscreenProfile? {
        if (!RobloxInspector.isRootAvailable()) return null
        return FullscreenProfile.parse(RobloxInspector.execRoot("wm size && wm density", timeoutSec = 4L))
    }

    // No Flutter channel. Only app startup, the upgrade receiver and the local
    // restore prompt can reach this code. Check the backup before requesting root.
    @Synchronized
    fun check(ctx: Context, action: String = "check"): String? {
        val file = AtomicFile(File(ctx.noBackupFilesDir, "fullscreen-lite.json"))
        val record = runCatching { JSONObject(String(file.readFully(), Charsets.UTF_8)) }.getOrNull() ?: return null
        return runCatching<String?> {
            val pending = record.getLong("deadline") > 0L
            if (!pending && action == "pending") return null
            val original = FullscreenProfile.parse(record.getString("original")) ?: return null
            val target = FullscreenProfile.parse(record.getString("target")) ?: return null
            if (!pending && action == "keep") {
                file.delete()
                return null
            }
            val current = screen() ?: return "failed"
            if (original.matches(current) || !original.canRestore(current, target)) {
                // The user or phone changed the settings separately. Never overwrite those changes.
                file.delete()
                return null
            }
            if (!pending && action != "restore") return original.label()
            RobloxInspector.execRoot(original.command(), timeoutSec = 5L)
            if (screen()?.matches(original) != true) return "failed"
            file.delete()
            null
        }.getOrElse { "failed" }
    }
}
