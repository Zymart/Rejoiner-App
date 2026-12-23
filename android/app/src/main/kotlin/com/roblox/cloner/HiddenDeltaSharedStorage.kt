package com.roblox.cloner

import android.content.Context

/**
 * Syncs a user-friendly Shared Delta folder (`/sdcard/ReLife/SharedDelta/{Workspace,Scripts}`)
 * and per-clone Autoexecute folders (`/sdcard/ReLife/Autoexecute/Live1`..`Live9`) with each
 * hidden Live clone's native `Android/data/<pkg>/files/...` folder using proper per-clone UID/GID
 * ownership (`chown`).
 *
 * IMPORTANT: Never uses `mount --bind` over `Android/data/<pkg>` because Android 11+ FUSE
 * (`MediaProvider` / `ext_data_rw`) rejects writes to root-owned bind-mounted directories with
 * `EACCES`, preventing Delta from saving configs/scripts. Any legacy bind mounts from earlier
 * versions are cleanly unmounted (`umount -l`) automatically so Delta can save natively.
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
        sb.appendLine("mkdir -p \"\$shared/Workspace\" \"\$shared/Scripts\" \"\$auto_root\" 2>/dev/null || :")
        // Cleanly unmount any legacy bind mounts from v1.0.104-v1.0.109 so Delta can write natively!
        sb.appendLine("unmount_if_bound() {")
        sb.appendLine("  d=\"\$1\"")
        sb.appendLine("  if grep -Fq \" \$d \" /proc/1/mounts 2>/dev/null || grep -Fq \" \$d \" /proc/mounts 2>/dev/null; then")
        sb.appendLine("    nsenter -t 1 -m -- umount -l \"\$d\" 2>/dev/null || umount -l \"\$d\" 2>/dev/null || :")
        sb.appendLine("  fi")
        sb.appendLine("}")
        // Copy newer/missing files from src -> dst, preserving/fixing ownership for Android FUSE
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
        sb.appendLine("        if [ -n \"\$owner\" ]; then chown \"\$owner\" \"\$target\" 2>/dev/null || :; fi")
        sb.appendLine("        chmod 664 \"\$target\" 2>/dev/null || :")
        sb.appendLine("      fi")
        sb.appendLine("    elif [ -d \"\$f\" ]; then")
        sb.appendLine("      mkdir -p \"\$target\" 2>/dev/null || :")
        sb.appendLine("      if [ -n \"\$owner\" ]; then chown \"\$owner\" \"\$target\" 2>/dev/null || :; fi")
        sb.appendLine("      sync_newer \"\$f\" \"\$target\" \"\$owner\"")
        sb.appendLine("    fi")
        sb.appendLine("  done")
        sb.appendLine("}")
        sb.appendLine("sync_live_clone() {")
        sb.appendLine("  pkg=\"\$1\"; slot=\"\$2\"")
        sb.appendLine("  files=\"\$data_root/\$pkg/files\"")
        sb.appendLine("  [ -d \"\$files\" ] || return 0")
        sb.appendLine("  ext=\"\"")
        sb.appendLine("  for cand in \"\$files/gloop/external\" \"\$files/gloop/External\" \"\$files/gloop/gloop/external\" \"\$files/gloop/gloop/External\" \"\$files/Delta\" \"\$files/external\" \"\$files/External\"; do")
        sb.appendLine("    if [ -d \"\$cand\" ]; then ext=\"\$cand\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  [ -n \"\$ext\" ] || return 0")
        sb.appendLine("  owner=\$(stat -c '%u:%g' \"\$ext\" 2>/dev/null) || owner=\"\"")
        sb.appendLine("  if [ -z \"\$owner\" ] || [ \"\$owner\" = \"0:0\" ]; then owner=\$(stat -c '%u:%g' \"/data/data/\$pkg\" 2>/dev/null) || owner=\"\"; fi")
        sb.appendLine("  slot_auto=\"\$auto_root/Live\$slot\"")
        sb.appendLine("  mkdir -p \"\$slot_auto\" 2>/dev/null || :")
        sb.appendLine("  # 1) Unmount any old bind mounts first so Delta owns its real folders again")
        sb.appendLine("  for sub in Workspace workspace Scripts scripts Autoexecute AutoExecute autoexecute Internals/Cache Internals/cache internals/Cache internals/cache Cache cache; do")
        sb.appendLine("    unmount_if_bound \"\$ext/\$sub\"")
        sb.appendLine("  done")
        sb.appendLine("  # 2) Fix ownership on Delta's real folders so Delta can always save configs/scripts")
        sb.appendLine("  if [ -n \"\$owner\" ] && [ \"\$owner\" != \"0:0\" ]; then")
        sb.appendLine("    for sub in Workspace workspace Scripts scripts Autoexecute AutoExecute autoexecute; do")
        sb.appendLine("      [ -d \"\$ext/\$sub\" ] && chown -R \"\$owner\" \"\$ext/\$sub\" 2>/dev/null || :")
        sb.appendLine("    done")
        sb.appendLine("  fi")
        sb.appendLine("  # 3) Pull any newer Workspace/Scripts from clone -> SharedDelta (then push back in pass 2)")
        sb.appendLine("  for ws in \"\$ext/Workspace\" \"\$ext/workspace\"; do [ -d \"\$ws\" ] && sync_newer \"\$ws\" \"\$shared/Workspace\" \"\"; done")
        sb.appendLine("  for sc in \"\$ext/Scripts\" \"\$ext/scripts\"; do [ -d \"\$sc\" ] && sync_newer \"\$sc\" \"\$shared/Scripts\" \"\"; done")
        sb.appendLine("  # 4) Push user custom scripts from /sdcard/ReLife/Autoexecute/Live<N> -> clone's real Autoexecute")
        sb.appendLine("  for ae in \"\$ext/Autoexecute\" \"\$ext/AutoExecute\" \"\$ext/autoexecute\"; do")
        sb.appendLine("    [ -d \"\$ae\" ] && sync_newer \"\$slot_auto\" \"\$ae\" \"\$owner\"")
        sb.appendLine("  done")
        sb.appendLine("}")
        sb.appendLine("push_shared_to_clone() {")
        sb.appendLine("  pkg=\"\$1\"")
        sb.appendLine("  files=\"\$data_root/\$pkg/files\"")
        sb.appendLine("  [ -d \"\$files\" ] || return 0")
        sb.appendLine("  ext=\"\"")
        sb.appendLine("  for cand in \"\$files/gloop/external\" \"\$files/gloop/External\" \"\$files/gloop/gloop/external\" \"\$files/gloop/gloop/External\" \"\$files/Delta\" \"\$files/external\" \"\$files/External\"; do")
        sb.appendLine("    if [ -d \"\$cand\" ]; then ext=\"\$cand\"; break; fi")
        sb.appendLine("  done")
        sb.appendLine("  [ -n \"\$ext\" ] || return 0")
        sb.appendLine("  owner=\$(stat -c '%u:%g' \"\$ext\" 2>/dev/null) || owner=\"\"")
        sb.appendLine("  if [ -z \"\$owner\" ] || [ \"\$owner\" = \"0:0\" ]; then owner=\$(stat -c '%u:%g' \"/data/data/\$pkg\" 2>/dev/null) || owner=\"\"; fi")
        sb.appendLine("  for ws in \"\$ext/Workspace\" \"\$ext/workspace\"; do [ -d \"\$ws\" ] && sync_newer \"\$shared/Workspace\" \"\$ws\" \"\$owner\"; done")
        sb.appendLine("  for sc in \"\$ext/Scripts\" \"\$ext/scripts\"; do [ -d \"\$sc\" ] && sync_newer \"\$shared/Scripts\" \"\$sc\" \"\$owner\"; done")
        sb.appendLine("}")
        for ((pkg, slot) in targets) {
            val safePkg = pkg.replace("'", "")
            sb.appendLine("sync_live_clone '$safePkg' '$slot'")
        }
        for ((pkg, _) in targets) {
            val safePkg = pkg.replace("'", "")
            sb.appendLine("push_shared_to_clone '$safePkg'")
        }
        RobloxInspector.execRoot(sb.toString(), timeoutSec = 12L)
    }
}
