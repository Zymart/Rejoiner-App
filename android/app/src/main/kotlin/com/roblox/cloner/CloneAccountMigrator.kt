package com.roblox.cloner

import android.content.Context

/**
 * Inspects, copies, or clears Roblox login sessions when switching between
 * Floating Windows clones and Live Dashboard (hidden) clones.
 */
object CloneAccountMigrator {

    private data class SlotAccount(
        val pkg: String,
        val slot: Int,
        val label: String,
        val signedIn: Boolean,
        val username: String,
        val userId: Long
    ) {
        fun identityKey(): String = when {
            userId > 0L -> "id:$userId"
            username.isNotBlank() -> "u:${username.trim().lowercase()}"
            else -> ""
        }
    }

    private fun isHeadlessRow(row: Map<String, Any?>): Boolean {
        val pkg = row["pkg"]?.toString().orEmpty()
        return row["isHeadless"] == true || pkg.startsWith("com.roblox.live")
    }

    private fun readModeSlots(ctx: Context, liveMode: Boolean): List<SlotAccount> {
        val rows = RobloxInspector.listInstalledClones(ctx)
            .filter { it["isDelta"] == true && isHeadlessRow(it) == liveMode }
        return rows.map { row ->
            val pkg = row["pkg"]?.toString().orEmpty()
            val slot = (row["slotNumber"] as? Number)?.toInt() ?: 1
            val label = row["label"]?.toString() ?: pkg
            val acct = RobloxAccountChecker.checkClone(pkg, forceRefresh = false)
            val signedIn = acct.state == RobloxAccountChecker.LoginState.LOGGED_IN ||
                (acct.state != RobloxAccountChecker.LoginState.LOGGED_OUT &&
                    (acct.username.isNotBlank() || acct.userId > 0L))
            SlotAccount(
                pkg = pkg,
                slot = slot,
                label = label,
                signedIn = signedIn,
                username = acct.username,
                userId = acct.userId
            )
        }.sortedBy { it.slot }
    }

    fun inspectModeSwitch(ctx: Context, fromLive: Boolean, toLive: Boolean): Map<String, Any?> {
        val oldModeName = if (fromLive) "Live Dashboard" else "Floating Windows"
        val newModeName = if (toLive) "Live Dashboard" else "Floating Windows"
        if (!RobloxInspector.isRootAvailable() || fromLive == toLive) {
            return mapOf(
                "case" to "none",
                "oldModeName" to oldModeName,
                "newModeName" to newModeName
            )
        }

        val oldSlots = readModeSlots(ctx, fromLive)
        val newSlots = readModeSlots(ctx, toLive)
        if (oldSlots.isEmpty() || newSlots.isEmpty()) {
            return mapOf(
                "case" to "none",
                "oldModeName" to oldModeName,
                "newModeName" to newModeName
            )
        }

        val oldSigned = oldSlots.filter { it.signedIn }
        val newSigned = newSlots.filter { it.signedIn }
        if (oldSigned.isEmpty()) {
            return mapOf(
                "case" to "none",
                "oldModeName" to oldModeName,
                "newModeName" to newModeName
            )
        }

        val oldNames = oldSigned.map { if (it.username.isNotBlank()) "@${it.username}" else it.label }
        val newNames = newSigned.map { if (it.username.isNotBlank()) "@${it.username}" else it.label }

        val switchCase = when {
            newSigned.isEmpty() -> "copy_empty"
            else -> {
                val oldIds = oldSigned.map { it.identityKey() }.filter { it.isNotBlank() }.toSet()
                val newIds = newSigned.map { it.identityKey() }.filter { it.isNotBlank() }.toSet()
                val hasSame = oldIds.isNotEmpty() && newIds.isNotEmpty() && oldIds.intersect(newIds).isNotEmpty()
                if (hasSame) "same_accounts" else "different_accounts"
            }
        }

        return mapOf(
            "case" to switchCase,
            "oldModeName" to oldModeName,
            "newModeName" to newModeName,
            "oldCount" to oldSigned.size,
            "newCount" to newSigned.size,
            "targetInstalledCount" to newSlots.size,
            "oldAccounts" to oldNames.take(5).joinToString(", "),
            "newAccounts" to newNames.take(5).joinToString(", ")
        )
    }

    fun migrateAccounts(ctx: Context, fromLive: Boolean, toLive: Boolean): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "migratedCount" to 0, "message" to "Root (su) required to transfer accounts.")
        }
        val oldSigned = readModeSlots(ctx, fromLive).filter { it.signedIn }
        val newSlots = readModeSlots(ctx, toLive)
        if (oldSigned.isEmpty() || newSlots.isEmpty()) {
            return mapOf("ok" to false, "migratedCount" to 0, "message" to "No matching clone slots available.")
        }

        val newBySlot = newSlots.associateBy { it.slot }.toMutableMap()
        val pairs = mutableListOf<Pair<SlotAccount, SlotAccount>>()
        val remainingOld = mutableListOf<SlotAccount>()
        for (src in oldSigned) {
            val exact = newBySlot.remove(src.slot)
            if (exact != null) pairs.add(src to exact) else remainingOld.add(src)
        }
        val leftoverNew = newBySlot.values.sortedBy { it.slot }.toMutableList()
        for (src in remainingOld) {
            if (leftoverNew.isEmpty()) break
            pairs.add(src to leftoverNew.removeAt(0))
        }

        var migrated = 0
        for ((src, dst) in pairs) {
            val s = src.pkg.replace("'", "")
            val d = dst.pkg.replace("'", "")
            val cmd = """
                am force-stop '$s' >/dev/null 2>&1
                am force-stop '$d' >/dev/null 2>&1
                if [ -d '/data/data/$s' ] && [ -d '/data/data/$d' ]; then
                  owner=${'$'}(stat -c '%u:%g' '/data/data/$d' 2>/dev/null)
                  rm -rf '/data/data/$d/app_webview' '/data/data/$d/shared_prefs' '/data/data/$d/files/appData'
                  mkdir -p '/data/data/$d/files'
                  [ -d '/data/data/$s/app_webview' ] && cp -a '/data/data/$s/app_webview' '/data/data/$d/'
                  [ -d '/data/data/$s/shared_prefs' ] && cp -a '/data/data/$s/shared_prefs' '/data/data/$d/'
                  [ -d '/data/data/$s/files/appData' ] && cp -a '/data/data/$s/files/appData' '/data/data/$d/files/'
                  if [ -n "${'$'}owner" ]; then
                    chown -R "${'$'}owner" '/data/data/$d/app_webview' '/data/data/$d/shared_prefs' '/data/data/$d/files/appData' 2>/dev/null
                  fi
                  restorecon -R '/data/data/$d' >/dev/null 2>&1 || true
                  echo 'MIGRATE_OK'
                fi
            """.trimIndent()
            val out = RobloxInspector.execRoot(cmd, timeoutSec = 15L)
            if (out.contains("MIGRATE_OK")) {
                migrated++
                RobloxAccountChecker.invalidate(dst.pkg)
                RobloxAccountChecker.checkClone(dst.pkg, forceRefresh = true)
            }
        }
        val modeLabel = if (toLive) "Live Dashboard" else "Floating Windows"
        return mapOf(
            "ok" to (migrated > 0),
            "migratedCount" to migrated,
            "message" to if (migrated > 0) "Transferred $migrated account(s) into $modeLabel (old accounts kept)."
            else "Could not transfer accounts."
        )
    }

    fun logoutModeAccounts(ctx: Context, liveMode: Boolean): Map<String, Any?> {
        if (!RobloxInspector.isRootAvailable()) {
            return mapOf("ok" to false, "clearedCount" to 0, "message" to "Root (su) required to log out clones.")
        }
        val targets = readModeSlots(ctx, liveMode)
        var cleared = 0
        for (slot in targets) {
            val p = slot.pkg.replace("'", "")
            val cmd = """
                am force-stop '$p' >/dev/null 2>&1
                if [ -d '/data/data/$p' ]; then
                  rm -rf '/data/data/$p/app_webview' '/data/data/$p/shared_prefs' '/data/data/$p/files/appData'
                  echo 'LOGOUT_OK'
                fi
            """.trimIndent()
            val out = RobloxInspector.execRoot(cmd, timeoutSec = 10L)
            if (out.contains("LOGOUT_OK")) {
                cleared++
                RobloxAccountChecker.invalidate(slot.pkg)
                RobloxAccountChecker.checkClone(slot.pkg, forceRefresh = true)
            }
        }
        val modeLabel = if (liveMode) "Live Dashboard" else "Floating Windows"
        return mapOf(
            "ok" to (cleared > 0),
            "clearedCount" to cleared,
            "message" to "Logged out $cleared clone(s) in $modeLabel."
        )
    }
}
