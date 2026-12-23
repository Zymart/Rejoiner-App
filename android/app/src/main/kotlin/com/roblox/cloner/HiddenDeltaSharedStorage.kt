package com.roblox.cloner

import android.content.Context

/**
 * Provides a shared Delta folder (`/sdcard/ReLife/SharedDelta`) for hidden Live clones
 * (`com.roblox.live01`..`live09`) while keeping each clone's `Autoexecute` separate
 * (`/sdcard/ReLife/Autoexecute/Live1`..`Live9`).
 *
 * Uses root `mount --bind` (checking `/proc/mounts` first so it is idempotent and never
 * double-mounts). If a ROM kernel blocks bind mounts, fails open silently so standard
 * `DeltaCloneStorage.sync()` file copy continues working with zero interruption.
 */
object HiddenDeltaSharedStorage {
    private val livePkgRegex = Regex("""^com\.roblox\.live0?([1-9]\d*)$""")

    fun slotForLivePackage(pkg: String): Int? =
        livePkgRegex.matchEntire(pkg)?.groupValues?.get(1)?.toIntOrNull()

    fun ensureSharedMounts(ctx: Context, pkgs: Collection<String>) {
        if (!RobloxInspector.isRootAvailable()) return
        val targets = pkgs.mapNotNull { pkg ->
            val slot = slotForLivePackage(pkg) ?: return@mapNotNull null
            pkg to slot
        }.distinctBy { it.first }
        if (targets.isEmpty()) return

        val sb = StringBuilder()
        sb.appendLine("if [ -d /data/media/0/Android/data ]; then")
        sb.appendLine("  base=/data/media/0")
        sb.appendLine("  data_root=/data/media/0/Android/data")
        sb.appendLine("else")
        sb.appendLine("  base=/storage/emulated/0")
        sb.appendLine("  data_root=/storage/emulated/0/Android/data")
        sb.appendLine("fi")
        sb.appendLine("shared=\"\$base/ReLife/SharedDelta\"")
        sb.appendLine("auto_root=\"\$base/ReLife/Autoexecute\"")
        sb.appendLine("mkdir -p \"\$shared/Workspace\" \"\$shared/Scripts\" \"\$shared/Internals/Cache\" \"\$auto_root\" 2>/dev/null || :")
        sb.appendLine("chmod 777 \"\$base/ReLife\" \"\$shared\" \"\$shared/Workspace\" \"\$shared/Scripts\" \"\$shared/Internals\" \"\$shared/Internals/Cache\" \"\$auto_root\" 2>/dev/null || :")
        sb.appendLine("is_mounted() { grep -Fq \" \$1 \" /proc/1/mounts 2>/dev/null || grep -Fq \" \$1 \" /proc/mounts 2>/dev/null; }")
        sb.appendLine("seed_dir() {")
        sb.appendLine("  src=\"\$1\"; dst=\"\$2\"")
        sb.appendLine("  [ -d \"\$src\" ] || return 0")
        sb.appendLine("  for f in \"\$src\"/* \"\$src\"/.[!.]*; do")
        sb.appendLine("    [ -e \"\$f\" ] || continue")
        sb.appendLine("    bn=\$(basename \"\$f\")")
        sb.appendLine("    [ -e \"\$dst/\$bn\" ] || cp -r \"\$f\" \"\$dst/\$bn\" 2>/dev/null || :")
        sb.appendLine("  done")
        sb.appendLine("}")
        sb.appendLine("bind_dir() {")
        sb.appendLine("  src=\"\$1\"; dst=\"\$2\"")
        sb.appendLine("  [ -d \"\$src\" ] || return 0")
        sb.appendLine("  [ -d \"\$dst\" ] || mkdir -p \"\$dst\" 2>/dev/null || return 0")
        sb.appendLine("  is_mounted \"\$dst\" && return 0")
        sb.appendLine("  seed_dir \"\$dst\" \"\$src\"")
        sb.appendLine("  # Run bind mount in PID 1 global mount namespace so MediaProvider/FUSE & all clones see it!")
        sb.appendLine("  nsenter -t 1 -m -- mount -o bind \"\$src\" \"\$dst\" 2>/dev/null || nsenter -t 1 -m -- mount --bind \"\$src\" \"\$dst\" 2>/dev/null || mount -o bind \"\$src\" \"\$dst\" 2>/dev/null || mount --bind \"\$src\" \"\$dst\" 2>/dev/null || :")
        sb.appendLine("}")
        sb.appendLine("mount_live_clone() {")
        sb.appendLine("  pkg=\"\$1\"; slot=\"\$2\"")
        sb.appendLine("  files=\"\$data_root/\$pkg/files\"")
        sb.appendLine("  [ -d \"\$files\" ] || return 0")
        sb.appendLine("  ext=\"\"")
        sb.appendLine("  for cand in \"\$files/gloop/external\" \"\$files/gloop/External\" \"\$files/gloop/gloop/external\" \"\$files/gloop/gloop/External\" \"\$files/Delta\" \"\$files/external\" \"\$files/External\"; do")
        sb.appendLine("    if [ -d \"\$cand\" ]; then ext=\"\$cand\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  [ -n \"\$ext\" ] || return 0")
        sb.appendLine("  slot_auto=\"\$auto_root/Live\$slot\"")
        sb.appendLine("  mkdir -p \"\$slot_auto\" 2>/dev/null || :")
        sb.appendLine("  chmod 777 \"\$slot_auto\" 2>/dev/null || :")
        sb.appendLine("  # Shared Delta Workspace + Scripts across all hidden clones")
        sb.appendLine("  ws=\"\$ext/Workspace\"; [ -d \"\$ext/workspace\" ] && ws=\"\$ext/workspace\"")
        sb.appendLine("  sc=\"\$ext/Scripts\"; [ -d \"\$ext/scripts\" ] && sc=\"\$ext/scripts\"")
        sb.appendLine("  bind_dir \"\$shared/Workspace\" \"\$ws\"")
        sb.appendLine("  bind_dir \"\$shared/Scripts\" \"\$sc\"")
        sb.appendLine("  # Shared Delta Internals/Cache (.license) across all hidden clones")
        sb.appendLine("  cache=\"\"")
        sb.appendLine("  for c in \"\$ext/Internals/Cache\" \"\$ext/Internals/cache\" \"\$ext/internals/Cache\" \"\$ext/internals/cache\" \"\$ext/Cache\" \"\$ext/cache\"; do")
        sb.appendLine("    if [ -d \"\$c\" ]; then cache=\"\$c\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  if [ -n \"\$cache\" ]; then bind_dir \"\$shared/Internals/Cache\" \"\$cache\"; fi")
        sb.appendLine("  # Separate Autoexecute per hidden clone (Live1..Live9)")
        sb.appendLine("  ae=\"\$ext/Autoexecute\"")
        sb.appendLine("  for a in \"\$ext/Autoexecute\" \"\$ext/AutoExecute\" \"\$ext/autoexecute\"; do")
        sb.appendLine("    if [ -d \"\$a\" ]; then ae=\"\$a\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  bind_dir \"\$slot_auto\" \"\$ae\"")
        sb.appendLine("}")
        for ((pkg, slot) in targets) {
            val safePkg = pkg.replace("'", "")
            sb.appendLine("mount_live_clone '$safePkg' '$slot'")
        }
        RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
    }
}
