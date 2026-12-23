package com.roblox.cloner

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import java.io.File

/** Android delivers the install result even if it replaces the running ReLife process. */
class ReLifeInstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null && runCatching {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess) return
            Toast.makeText(context, "Open ReLife and retry the update to confirm installation.", Toast.LENGTH_LONG).show()
            return
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            LicenseManager.confirmSelfUpdate(context)
            return
        }
        val reason = when (status) {
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Free storage and retry the ReLife update."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Check Install unknown apps permission for ReLife and device restrictions."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "The installed ReLife conflicts with this update."
            PackageInstaller.STATUS_FAILURE_INVALID -> "Android rejected the downloaded APK."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This APK is incompatible with this device."
            PackageInstaller.STATUS_FAILURE_ABORTED -> "ReLife update cancelled."
            else -> "ReLife update failed."
        }
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(160)
        Toast.makeText(context, "$reason $detail", Toast.LENGTH_LONG).show()
    }

    companion object {
        fun requestInstall(ctx: Context, apk: File): Map<String, Any?> {
            val installer = ctx.packageManager.packageInstaller
            var sessionId = -1
            return try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(ctx.packageName)
                    setSize(apk.length())
                }
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        apk.inputStream().use { input -> check(input.copyTo(output) == apk.length()) }
                        session.fsync(output)
                    }
                    val callback = Intent(ctx, ReLifeInstallReceiver::class.java)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val pending = PendingIntent.getBroadcast(ctx, sessionId, callback, flags)
                    session.commit(pending.intentSender)
                }
                apk.delete()
                mapOf("ok" to true, "message" to "Confirm Update in Android to finish installing ReLife.")
            } catch (e: Exception) {
                if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
                val opened = ApkClonerEngine.launchPackageInstaller(ctx, apk)
                val message = if (opened) "Tap Update in the Android installer."
                    else "Cannot open installer. ${e.message ?: e.javaClass.simpleName}"
                mapOf("ok" to opened, "message" to message)
            }
        }
    }
}
