package com.roblox.cloner

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Root-powered Cloud Phone / Seaphone optimizer adapted to ReLife's clone layout:
 * 1. One-tap reversible OS debloat (disables Google Play Services/Store/bloat + sets 0x animations;
 *    intentionally preserves Android System WebView so Roblox login & 2FA never break).
 * 2. Per-clone Potato / Low-FPS ClientAppSettings.json (FFlags) injection into each clone's real
 *    data paths with proper package UID/GID ownership.
 * 3. Safe pre-launch cache & Roblox log wipe (never touches app_webview cookies, appStorage.json,
 *    shared_prefs, or Delta Autoexecute / license files).
 */
object DeviceOptimizer {

    // Safe-to-disable background Google bloat packages on cloud phones.
    // NOTE: WebView (com.google.android.webview / com.android.webview) is NEVER disabled because
    // Roblox 2FA & login screens depend on it; disabling Play Store stops WebView auto-updates.
    private val BLOAT_PACKAGES = listOf(
        "com.google.android.gms",
        "com.android.vending",
        "com.google.android.gsf",
        "com.google.android.googlequicksearchbox",
        "com.google.android.partnersetup",
        "com.google.android.feedback",
        "com.google.android.gms.location.history"
    )

    private val SAFE_PKG_REGEX = Regex("^[a-zA-Z0-9._]+$")

    fun disableSystemAnimations(): Boolean {
        if (!RobloxInspector.isRootAvailable()) return false
        RobloxInspector.execRoot(
            "settings put global window_animation_scale 0 >/dev/null 2>&1; " +
                "settings put global transition_animation_scale 0 >/dev/null 2>&1; " +
                "settings put global animator_duration_scale 0 >/dev/null 2>&1",
            timeoutSec = 8L
        )
        return true
    }

    /**
     * Enables Android multi-resume / multi-display concurrent execution and disables
     * the cached-apps cgroup freezer so all VirtualDisplay clones stay RESUMED simultaneously
     * instead of Android pausing clones 2-9 whenever another display gains focus.
     */
    fun enableMultiDisplaySupport(): Boolean {
        if (!RobloxInspector.isRootAvailable()) return false
        RobloxInspector.execRoot(
            "settings put global force_resizable_activities 1 >/dev/null 2>&1; " +
                "settings put global enable_freeform_support 1 >/dev/null 2>&1; " +
                "settings put global enable_non_resizable_multi_window 1 >/dev/null 2>&1; " +
                "settings put global development_enable_freeform_windows_support 1 >/dev/null 2>&1; " +
                "settings put global cached_apps_freezer disabled >/dev/null 2>&1; " +
                "setprop persist.sys.multi_resume 1 >/dev/null 2>&1 || true",
            timeoutSec = 8L
        )
        return true
    }

    private fun readAvailableRamMb(): Int {
        val out = RobloxInspector.execRoot(
            "awk '/MemAvailable:/ {printf \"%d\", \$2/1024}' /proc/meminfo 2>/dev/null",
            timeoutSec = 5L
        ).trim()
        return out.toIntOrNull() ?: 0
    }

    /**
     * Disables non-essential Play Services / Play Store bloat, forces 0x system animations,
     * while retaining game assets cached on disk for the next launch.
     */
    fun optimizeDeviceForClones(): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf(
                "ok" to false,
                "message" to "Root (su) is required to optimize system services."
            )
        }
        val memBefore = readAvailableRamMb()
        val sb = StringBuilder()
        sb.append(
            "settings put global window_animation_scale 0 >/dev/null 2>&1; " +
                "settings put global transition_animation_scale 0 >/dev/null 2>&1; " +
                "settings put global animator_duration_scale 0 >/dev/null 2>&1; " +
                "settings put global force_resizable_activities 1 >/dev/null 2>&1; " +
                "settings put global enable_freeform_support 1 >/dev/null 2>&1; " +
                "settings put global enable_non_resizable_multi_window 1 >/dev/null 2>&1; " +
                "settings put global development_enable_freeform_windows_support 1 >/dev/null 2>&1; " +
                "settings put global cached_apps_freezer disabled >/dev/null 2>&1; "
        )
        sb.append("disabled=0; already=0; ")
        for (pkg in BLOAT_PACKAGES) {
            sb.append(
                "if pm path '$pkg' >/dev/null 2>&1; then " +
                    "if pm list packages -d 2>/dev/null | grep -qx 'package:$pkg'; then " +
                    "already=\$((already+1)); " +
                    "else " +
                    "am force-stop '$pkg' >/dev/null 2>&1; " +
                    "pm disable-user --user 0 '$pkg' >/dev/null 2>&1 && disabled=\$((disabled+1)); " +
                    "fi; " +
                    "fi; "
            )
        }
        sb.append("echo \"RES:\${disabled}:\${already}\"")

        val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 25L)
        val match = Regex("""RES:(\d+):(\d+)""").find(out)
        val disabled = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val already = match?.groupValues?.get(2)?.toIntOrNull() ?: 0
        val memAfter = readAvailableRamMb()
        val freed = (memAfter - memBefore).coerceAtLeast(0)

        val msg = buildString {
            append("0x animations applied")
            if (disabled > 0) append(" • Disabled $disabled Google bloat service(s)")
            else if (already > 0) append(" • $already bloat service(s) already disabled")
            if (memAfter > 0) {
                append(" • Free RAM: ${memAfter}MB")
                if (freed >= 15) append(" (+${freed}MB freed)")
            }
        }
        return mapOf(
            "ok" to true,
            "disabledCount" to disabled,
            "alreadyDisabledCount" to already,
            "memBeforeMb" to memBefore,
            "memAfterMb" to memAfter,
            "freedMb" to freed,
            "message" to msg
        )
    }

    /** Re-enables Google Play Services / Play Store and restores standard 1x animations. */
    fun restoreDeviceDefaults(): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf(
                "ok" to false,
                "message" to "Root (su) is required to restore system services."
            )
        }
        val sb = StringBuilder()
        sb.append(
            "settings put global window_animation_scale 1 >/dev/null 2>&1; " +
                "settings put global transition_animation_scale 1 >/dev/null 2>&1; " +
                "settings put global animator_duration_scale 1 >/dev/null 2>&1; "
        )
        sb.append("restored=0; ")
        for (pkg in BLOAT_PACKAGES) {
            sb.append(
                "if pm path '$pkg' >/dev/null 2>&1; then " +
                    "pm enable '$pkg' >/dev/null 2>&1 && restored=\$((restored+1)); " +
                    "fi; "
            )
        }
        sb.append("echo \"RESTORED:\${restored}\"")
        val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 25L)
        val restored = Regex("""RESTORED:(\d+)""").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return mapOf(
            "ok" to true,
            "restoredCount" to restored,
            "message" to "Restored $restored system service(s) & 1x animations."
        )
    }

    fun buildPotatoFFlagsJson(fpsCap: Int): String {
        val safeFps = fpsCap.coerceIn(5, 60)
        return JSONObject().apply {
            put("DFIntTaskSchedulerTargetFps", safeFps)
            put("FIntRenderShadowIntensity", 0)
            put("FFlagDisablePostFx", true)
            put("DFIntTextureQualityOverride", 0)
            put("DFFlagTextureQualityOverrideEnabled", true)
        }.toString(2)
    }

    /**
     * Auto-heals any clone whose /data/data/<pkg>/files directory was accidentally created as
     * root:root (which causes Roblox to hang on a pure white screen with EACCES!).
     * Restores exact package UID/GID ownership and SELinux context without touching user data.
     */
    fun repairCloneDataPermissions(pkgs: List<String>): Boolean {
        if (!RobloxInspector.isRootAvailable()) return false
        val safePkgs = pkgs.filter { SAFE_PKG_REGEX.matches(it) }.distinct()
        if (safePkgs.isEmpty()) return false
        val sb = StringBuilder()
        for (pkg in safePkgs) {
            sb.append(
                "if [ -d '/data/data/$pkg/files' ]; then " +
                    "owner=\$(stat -c '%u:%g' '/data/data/$pkg' 2>/dev/null || true); " +
                    "f_owner=\$(stat -c '%u:%g' '/data/data/$pkg/files' 2>/dev/null || true); " +
                    "if [ -n \"\$owner\" ] && [ \"\$f_owner\" != \"\$owner\" ]; then " +
                    "chown -R \"\$owner\" '/data/data/$pkg/files' 2>/dev/null || true; " +
                    "chmod 771 '/data/data/$pkg/files' 2>/dev/null || true; " +
                    "restorecon -RF '/data/data/$pkg/files' 2>/dev/null || true; " +
                    "fi; " +
                    "fi; "
            )
        }
        if (sb.isNotEmpty()) {
            RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
        }
        return true
    }

    /**
     * Writes (or removes when disabled) ClientAppSettings.json inside each clone's real Android data
     * directories while preserving the package's exact UID/GID ownership and SELinux context.
     * IMPORTANT: NEVER creates /data/data/<pkg>/files before Roblox creates it itself!
     */
    fun applyFFlagsForPackages(
        ctx: Context,
        pkgs: List<String>,
        enabled: Boolean,
        fpsCap: Int
    ): Int {
        if (!RobloxInspector.isRootAvailable()) return 0
        val safePkgs = pkgs.filter { SAFE_PKG_REGEX.matches(it) }.distinct()
        if (safePkgs.isEmpty()) return 0

        // Always heal any previously root-owned /files dir first so clones never white-screen
        repairCloneDataPermissions(safePkgs)

        if (!enabled) {
            val sb = StringBuilder()
            for (pkg in safePkgs) {
                sb.append(
                    "rm -f '/data/data/$pkg/files/ClientSettings/ClientAppSettings.json' " +
                        "'/data/data/$pkg/files/exe/ClientSettings/ClientAppSettings.json' " +
                        "'/data/media/0/Android/data/$pkg/files/ClientSettings/ClientAppSettings.json' " +
                        "'/storage/emulated/0/Android/data/$pkg/files/ClientSettings/ClientAppSettings.json' 2>/dev/null; "
                )
            }
            RobloxInspector.execRoot(sb.toString(), timeoutSec = 12L)
            return safePkgs.size
        }

        val staged = File(ctx.cacheDir, "relife_client_app_settings.json")
        return try {
            staged.writeText(buildPotatoFFlagsJson(fpsCap), Charsets.UTF_8)
            runCatching { staged.setReadable(true, false) }
            val safeStage = staged.absolutePath.replace("'", "'\\''")
            val sb = StringBuilder("applied=0; ")
            for (pkg in safePkgs) {
                // Only write if Roblox has ALREADY initialized /data/data/$pkg/files!
                sb.append(
                    "if [ -d '/data/data/$pkg/files' ]; then " +
                        "owner=\$(stat -c '%u:%g' '/data/data/$pkg' 2>/dev/null || true); " +
                        "mkdir -p '/data/data/$pkg/files/ClientSettings' 2>/dev/null; " +
                        "cp -f '$safeStage' '/data/data/$pkg/files/ClientSettings/ClientAppSettings.json' 2>/dev/null && " +
                        "applied=\$((applied+1)); " +
                        "chmod 644 '/data/data/$pkg/files/ClientSettings/ClientAppSettings.json' 2>/dev/null; " +
                        "if [ -n \"\$owner\" ]; then chown -R \"\$owner\" '/data/data/$pkg/files/ClientSettings' 2>/dev/null; fi; " +
                        "restorecon -RF '/data/data/$pkg/files/ClientSettings' 2>/dev/null || true; " +
                        "for ext in '/data/media/0/Android/data/$pkg/files' '/storage/emulated/0/Android/data/$pkg/files'; do " +
                        "if [ -d \"\$ext\" ]; then " +
                        "mkdir -p \"\$ext/ClientSettings\" 2>/dev/null; " +
                        "cp -f '$safeStage' \"\$ext/ClientSettings/ClientAppSettings.json\" 2>/dev/null; " +
                        "chmod 644 \"\$ext/ClientSettings/ClientAppSettings.json\" 2>/dev/null; " +
                        "break; " +
                        "fi; done; " +
                        "fi; "
                )
            }
            sb.append("echo \"APPLIED:\${applied}\"")
            val out = RobloxInspector.execRoot(sb.toString(), timeoutSec = 15L)
            Regex("""APPLIED:(\d+)""").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: safePkgs.size
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { staged.delete() }
        }
    }

    /**
     * Safely trims stale Roblox log files before launch while PRESERVING warm HTTP game assets
     * so clones don't freeze re-downloading entire maps (like Neo-Tokyo) on every launch!
     * Only clears `cache/http` if it exceeds 180 MB of disk bloat.
     * NEVER touches code_cache, app_webview (login cookies), appStorage.json, shared_prefs,
     * ClientSettings, or Delta Autoexecute / license files!
     */
    fun wipeCacheAndLogsBeforeLaunch(pkg: String): Boolean {
        if (!RobloxInspector.isRootAvailable() || !SAFE_PKG_REGEX.matches(pkg)) return false
        val cmd = "if [ -d '/data/data/$pkg/cache/http' ]; then " +
            "kb=\$(du -sk '/data/data/$pkg/cache/http' 2>/dev/null | awk '{print \$1}'); " +
            "if [ -n \"\$kb\" ] && [ \"\$kb\" -gt 184320 ]; then rm -rf '/data/data/$pkg/cache/http/'* 2>/dev/null; fi; " +
            "fi; " +
            "for d in '/data/data/$pkg/cache/logs' " +
            "'/data/data/$pkg/files/appData/logs' " +
            "'/data/media/0/Android/data/$pkg/files/logs' " +
            "'/storage/emulated/0/Android/data/$pkg/files/logs'; do " +
            "if [ -d \"\$d\" ]; then rm -f \"\$d\"/*.log \"\$d\"/*.txt 2>/dev/null; fi; " +
            "done"
        RobloxInspector.execRoot(cmd, timeoutSec = 8L)
        return true
    }
}
