package com.roblox.cloner

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** User-controlled default-display scaling. Never invoked by the clone launch loop. */
object FullscreenLite {
    private const val PREVIEW_MS = 25_000L
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private data class Saved(val original: FullscreenProfile, val target: FullscreenProfile, val deadline: Long)

    private fun file(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "fullscreen-lite.json"))

    private fun load(ctx: Context): Saved? {
        val data = try { file(ctx).readFully() } catch (_: java.io.FileNotFoundException) { return null }
        val json = JSONObject(String(data, Charsets.UTF_8))
        return Saved(
            checkNotNull(FullscreenProfile.parse(json.getString("original"))),
            checkNotNull(FullscreenProfile.parse(json.getString("target"))),
            json.getLong("deadline")
        )
    }

    private fun save(ctx: Context, session: Saved) {
        val data = JSONObject()
            .put("original", session.original.report()).put("target", session.target.report())
            .put("deadline", session.deadline).toString().toByteArray()
        val settings = file(ctx)
        val out = settings.startWrite()
        try {
            out.write(data)
            settings.finishWrite(out)
        } catch (e: Exception) {
            settings.failWrite(out)
            throw e
        }
        check(settings.readFully().contentEquals(data))
    }

    private fun alarm(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 8012, Intent(ctx, FullscreenRollbackReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun arm(ctx: Context, deadline: Long) {
        // Use a process-local timer for an accurate countdown and an inexact backup
        // broadcast for Android memory reclamation. Neither polls the running game.
        val delay = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        worker.schedule({ recover(ctx) }, delay, TimeUnit.MILLISECONDS)
        checkNotNull(ctx.getSystemService(AlarmManager::class.java)).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, alarm(ctx)
        )
    }

    private fun clear(ctx: Context) {
        file(ctx).delete()
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(alarm(ctx)) }
    }

    private fun screen(): FullscreenProfile? {
        if (!RobloxInspector.isRootAvailable()) return null
        return FullscreenProfile.parse(RobloxInspector.execRoot("wm size && wm density", timeoutSec = 4L))
    }

    private fun result(status: String, original: FullscreenProfile? = null, target: FullscreenProfile? = null,
                       message: String = "", deadline: Long = 0, ok: Boolean = true) = mapOf<String, Any>(
        "ok" to ok, "status" to status, "message" to message,
        "original" to (original?.label() ?: ""), "target" to (target?.label() ?: ""),
        "remainingSeconds" to ((deadline - SystemClock.elapsedRealtime() + 999L) / 1000L).coerceIn(0, 25).toInt()
    )

    private fun error(message: String) = result("unavailable", message = message, ok = false)

    private fun restore(ctx: Context, saved: Saved, current: FullscreenProfile, note: String = ""): Map<String, Any> {
        val (original, target) = saved
        if (!original.canRestore(current, target)) {
            return result("changed", original, target, "Android display settings changed elsewhere. ReLife left them alone.", ok = false)
        }
        if (!original.matches(current)) {
            RobloxInspector.execRoot(original.command(), timeoutSec = 5L)
            if (screen()?.matches(original) != true) {
                return result("active", original, target, "Could not verify the original display. Check root access and try Restore again.", ok = false)
            }
        }
        clear(ctx)
        return result("off", original, target, note, ok = note.isEmpty())
    }

    // Runs on one worker so a timeout cannot race a confirmation or a manual restore.
    private fun handle(ctx: Context, action: String): Map<String, Any> {
        val saved = load(ctx)
        val current = screen() ?: return error("Cannot read the display. Check ReLife’s root access and try again.")
        if (saved != null) {
            val (original, target, deadline) = saved
            if (!original.canRestore(current, target)) {
                if (action != "forget") return result("changed", original, target,
                    "The display was changed outside ReLife. Discard the saved profile to keep the current settings.")
                clear(ctx)
                val next = current.lite() ?: return error("This display is already at a low resolution or density.")
                return result("off", current, next)
            }
            val now = SystemClock.elapsedRealtime()
            if (action == "restore" || !current.matches(target) || (deadline != 0L && now >= deadline)) {
                return restore(ctx, saved, current)
            }
            if (deadline == 0L) return result("active", original, target)
            if (action == "confirm") {
                save(ctx, saved.copy(deadline = 0L))
                runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(alarm(ctx)) }
                return result("active", original, target)
            }
            return result("preview", original, target, deadline = deadline)
        }
        val target = current.lite() ?: return error("This display is already at a low resolution or density.")
        if (action != "preview") return result("off", current, target)
        if (!LicenseManager.isLicensedInSession()) return error("Sign in before starting a new preview.")
        val preview = Saved(current, target, SystemClock.elapsedRealtime() + PREVIEW_MS)
        // Refuse to make any change unless both recovery mechanisms are armed.
        save(ctx, preview)
        arm(ctx, preview.deadline)
        RobloxInspector.execRoot(target.command(), timeoutSec = 5L)
        val applied = screen() ?: return error("Display check failed. Keep root enabled for automatic recovery.")
        if (!applied.matches(target) || SystemClock.elapsedRealtime() >= preview.deadline) {
            return restore(ctx, preview, applied, "The phone did not accept this preview. Original settings restored.")
        }
        return result("preview", current, target, deadline = preview.deadline)
    }

    fun request(ctx: Context, action: String, callback: (Map<String, Any>) -> Unit) {
        worker.execute {
            val response = runCatching { handle(ctx, action) }
                .getOrElse { error("Unable to verify display settings. Reopen Fullscreen Lite to retry.") }
            callback(response)
        }
    }

    fun recover(ctx: Context, reboot: Boolean = false, done: () -> Unit = {}) {
        worker.execute {
            try {
                val pending = load(ctx) ?: return@execute
                if (pending.deadline == 0L) return@execute
                val remaining = pending.deadline - SystemClock.elapsedRealtime()
                if (!reboot && remaining in 1L..PREVIEW_MS) arm(ctx, pending.deadline)
                else screen()?.let { restore(ctx, pending, it) }
            } finally {
                done()
            }
        }
    }
}

class FullscreenRollbackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        FullscreenLite.recover(context.applicationContext) { pending.finish() }
    }
}
