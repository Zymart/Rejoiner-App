package com.roblox.cloner

import android.content.Context

/**
 * Cleanly unmounts any legacy bind mounts on hidden Live clones (`com.roblox.live01`..`09`),
 * repairs world-writable FUSE permissions (`chmod 777`/`666`, keeping native `media_rw`/`ext_data_rw`
 * ownership intact so Delta ALWAYS saves its UI choice, configs, and workspace natively!),
 * and syncs custom user scripts from `/sdcard/ReLife/Autoexecute/Live1..9`.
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
        sb.appendLine("unmount_if_bound() {")
        sb.appendLine("  d=\"\$1\"")
        sb.appendLine("  if grep -Fq \" \$d \" /proc/1/mounts 2>/dev/null || grep -Fq \" \$d \" /proc/mounts 2>/dev/null; then")
        sb.appendLine("    nsenter -t 1 -m -- umount -l \"\$d\" 2>/dev/null || umount -l \"\$d\" 2>/dev/null || :")
        sb.appendLine("  fi")
        sb.appendLine("}")
        // Copy only missing/newer files into dst using dst's native media_rw/ext_data_rw owner + 666/777 perms
        sb.appendLine("sync_newer() {")
        sb.appendLine("  src=\"\$1\"; dst=\"\$2\"; owner=\"\$3\"")
        sb.appendLine("  [ -d \"\$src\" ] && [ -d \"\$dst\" ] || return 0")
        sb.appendLine("  for f in \"\$src\"/*; do")
        sb.appendLine("    [ -e \"\$f\" ] || continue")
        sb.appendLine("    bn=\$(basename \"\$f\")")
        sb.appendLine("    case \"\$bn\" in relife_hb_*.json|*.tmp.*) continue ;; esac")
        sb.appendLine("    target=\"\$dst/\$bn\"")
        sb.appendLine("    if [ -f \"\$f\" ]; then")
        sb.appendLine("      if [ ! -e \"\$target\" ] || [ \"\$f\" -nt \"\$target\" ]; then")
        sb.appendLine("        cp -p \"\$f\" \"\$target\" 2>/dev/null || cp \"\$f\" \"\$target\" 2>/dev/null || :")
        sb.appendLine("        if [ -n \"\$owner\" ] && [ \"\$owner\" != \"0:0\" ]; then chown \"\$owner\" \"\$target\" 2>/dev/null || :; fi")
        sb.appendLine("        chmod 666 \"\$target\" 2>/dev/null || :")
        sb.appendLine("      fi")
        sb.appendLine("    elif [ -d \"\$f\" ]; then")
        sb.appendLine("      mkdir -p \"\$target\" 2>/dev/null || :")
        sb.appendLine("      if [ -n \"\$owner\" ] && [ \"\$owner\" != \"0:0\" ]; then chown \"\$owner\" \"\$target\" 2>/dev/null || :; fi")
        sb.appendLine("      chmod 777 \"\$target\" 2>/dev/null || :")
        sb.appendLine("      sync_newer \"\$f\" \"\$target\" \"\$owner\"")
        sb.appendLine("    fi")
        sb.appendLine("  done")
        sb.appendLine("}")
        sb.appendLine("repair_and_sync_live_clone() {")
        sb.appendLine("  pkg=\"\$1\"; slot=\"\$2\"")
        sb.appendLine("  files=\"\$data_root/\$pkg/files\"")
        sb.appendLine("  [ -d \"\$files\" ] || return 0")
        sb.appendLine("  ext=\"\"")
        sb.appendLine("  for cand in \"\$files/gloop/external\" \"\$files/gloop/External\" \"\$files/gloop/gloop/external\" \"\$files/gloop/gloop/External\" \"\$files/Delta\" \"\$files/external\" \"\$files/External\"; do")
        sb.appendLine("    if [ -d \"\$cand\" ]; then ext=\"\$cand\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  [ -n \"\$ext\" ] || return 0")
        sb.appendLine("  # Preserve Android FUSE's real media_rw/ext_data_rw owner from files/ (NEVER overwrite with /data/data GID!)")
        sb.appendLine("  owner=\$(stat -c '%u:%g' \"\$files\" 2>/dev/null) || owner=\"\"")
        sb.appendLine("  # 1) Unmount any old bind mounts so Delta writes natively")
        sb.appendLine("  for sub in Workspace workspace Scripts scripts Autoexecute AutoExecute autoexecute Internals/Cache Internals/cache internals/Cache internals/cache Cache cache; do")
        sb.appendLine("    unmount_if_bound \"\$ext/\$sub\"")
        sb.appendLine("  done")
        sb.appendLine("  # 2) Repair ownership + writable permissions so Delta NEVER loses saved UI/config state")
        sb.appendLine("  if [ -n \"\$owner\" ] && [ \"\$owner\" != \"0:0\" ]; then")
        sb.appendLine("    chown -R \"\$owner\" \"\$ext\" 2>/dev/null || :")
        sb.appendLine("  fi")
        sb.appendLine("  chmod -R a+rwX \"\$ext\" 2>/dev/null || :")
        sb.appendLine("  # 3) Restore any saved Internals/Cache files from SharedDelta if missing")
        sb.appendLine("  if [ -d \"\$shared/Internals/Cache\" ]; then")
        sb.appendLine("    for c in \"\$ext/Internals/Cache\" \"\$ext/Internals/cache\" \"\$ext/internals/Cache\" \"\$ext/internals/cache\"; do")
        sb.appendLine("      [ -d \"\$c\" ] && sync_newer \"\$shared/Internals/Cache\" \"\$c\" \"\$owner\"")
        sb.appendLine("    done")
        sb.appendLine("  fi")
        sb.appendLine("  # 4) Sync custom user scripts from /sdcard/ReLife/Autoexecute/Live<N> if present")
        sb.appendLine("  slot_auto=\"\$auto_root/Live\$slot\"")
        sb.appendLine("  if [ -d \"\$slot_auto\" ]; then")
        sb.appendLine("    for ae in \"\$ext/Autoexecute\" \"\$ext/AutoExecute\" \"\$ext/autoexecute\"; do")
        sb.appendLine("      [ -d \"\$ae\" ] && sync_newer \"\$slot_auto\" \"\$ae\" \"\$owner\"")
        sb.appendLine("    done")
        sb.appendLine("  fi")
        sb.appendLine("}")
        for ((pkg, slot) in targets) {
            val safePkg = pkg.replace("'", "")
            sb.appendLine("repair_and_sync_live_clone '$safePkg' '$slot'")
        }
        RobloxInspector.execRoot(sb.toString(), timeoutSec = 10L)
    }
}
