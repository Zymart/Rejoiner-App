package com.roblox.cloner

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Checks whether an installed Roblox clone actually has a valid logged-in session
 * (distinguishing real in-game/signed-in accounts from clones sitting on the Login screen).
 */
object RobloxAccountChecker {
    enum class LoginState { LOGGED_IN, LOGGED_OUT, UNKNOWN }

    data class AccountStatus(
        val state: LoginState,
        val username: String = "",
        val userId: Long = 0L,
        val reason: String = "",
        val checkedAtMs: Long = 0L
    )

    private const val CACHE_TTL_MS = 45_000L
    private const val LOGGED_OUT_CACHE_TTL_MS = 12_000L
    private val cache = ConcurrentHashMap<String, AccountStatus>()

    fun checkClone(pkg: String, forceRefresh: Boolean = false): AccountStatus {
        if (!RobloxInspector.isRootAvailable()) {
            return AccountStatus(LoginState.UNKNOWN, reason = "Root unavailable", checkedAtMs = System.currentTimeMillis())
        }

        val now = System.currentTimeMillis()
        val cached = cache[pkg]
        if (!forceRefresh && cached != null) {
            val ttl = if (cached.state == LoginState.LOGGED_OUT) LOGGED_OUT_CACHE_TTL_MS else CACHE_TTL_MS
            if ((now - cached.checkedAtMs) < ttl) return cached
        }

        val (diskUser, diskUid, hasDataDir) = readDiskAccount(pkg)
        val candidates = extractCookieCandidates(pkg)

        if (candidates.isEmpty()) {
            val status = if (!hasDataDir || (diskUser.isBlank() && diskUid <= 0L)) {
                AccountStatus(
                    state = LoginState.LOGGED_OUT,
                    reason = "No Roblox login session found",
                    checkedAtMs = now
                )
            } else {
                // Disk shows an account name/id, wait for WebView cookie file or confirm logged out
                AccountStatus(
                    state = LoginState.LOGGED_OUT,
                    username = diskUser,
                    userId = diskUid,
                    reason = "Session cookie missing (logged out)",
                    checkedAtMs = now
                )
            }
            cache[pkg] = status
            return status
        }

        var sawRevoked = false
        var sawNetErr = false
        for (cookie in candidates) {
            val outcome = validateCookie(cookie)
            when (outcome.status) {
                CookieState.VALID -> {
                    val status = AccountStatus(
                        state = LoginState.LOGGED_IN,
                        username = outcome.username.ifBlank { diskUser },
                        userId = if (outcome.userId > 0L) outcome.userId else diskUid,
                        reason = "Verified session",
                        checkedAtMs = now
                    )
                    cache[pkg] = status
                    return status
                }
                CookieState.REVOKED -> sawRevoked = true
                CookieState.NET_ERROR -> sawNetErr = true
            }
        }

        val status = when {
            sawRevoked && !sawNetErr -> AccountStatus(
                state = LoginState.LOGGED_OUT,
                username = diskUser,
                userId = diskUid,
                reason = "Account signed out (cookie revoked)",
                checkedAtMs = now
            )
            cached != null && cached.state == LoginState.LOGGED_IN -> cached.copy(checkedAtMs = now)
            else -> AccountStatus(
                state = LoginState.UNKNOWN,
                username = diskUser,
                userId = diskUid,
                reason = "Network check skipped",
                checkedAtMs = now
            )
        }
        cache[pkg] = status
        return status
    }

    fun getCached(pkg: String): AccountStatus? = cache[pkg]

    private fun extractCookieCandidates(pkg: String): List<String> {
        val cmd = """
            for f in \
              /data/data/$pkg/app_webview/Default/Network/Cookies-wal \
              /data/data/$pkg/app_webview/Default/Network/Cookies \
              /data/data/$pkg/app_webview/Default/Cookies-wal \
              /data/data/$pkg/app_webview/Default/Cookies \
              /data/data/$pkg/app_webview/Cookies-wal \
              /data/data/$pkg/app_webview/Cookies; do
              if [ -f "${'$'}f" ]; then
                grep -aoE '_\|WARNING:-DO-NOT-SHARE-THIS\.?--[A-Za-z0-9_.%-]{40,}' "${'$'}f" 2>/dev/null | tail -n 3
              fi
            done
        """.trimIndent()
        val raw = RobloxInspector.execRoot(cmd, timeoutSec = 10L)
        if (raw.isBlank()) return emptyList()
        return raw.lines()
            .map { it.trim() }
            .filter { it.length >= 40 }
            .distinct()
    }

    private fun readDiskAccount(pkg: String): Triple<String, Long, Boolean> {
        val raw = RobloxInspector.execRoot(
            "[ -d '/data/data/$pkg' ] && echo '__DIR_OK__' || echo '__DIR_NO__'; " +
                "cat '/data/data/$pkg/files/appData/LocalStorage/appStorage.json' " +
                "'/data/data/$pkg/files/LocalStorage/appStorage.json' 2>/dev/null; " +
                "grep -rnEI 'UserName|Username|UserId|userId' '/data/data/$pkg/shared_prefs/' 2>/dev/null | head -n 20",
            timeoutSec = 8L
        )
        val hasDir = raw.contains("__DIR_OK__")
        val badUsers = setOf("null", "none", "true", "false", "unknown", "empty")
        val user = Regex("""(?:UserName|Username)["'>:\s]+([a-zA-Z0-9_]{3,20})""")
            .findAll(raw)
            .map { it.groupValues[1] }
            .firstOrNull { it.lowercase() !in badUsers }
            .orEmpty()
        val uid = Regex("""(?:UserId|userId)["'>:\s]+(-?\d+)""")
            .findAll(raw)
            .mapNotNull { it.groupValues[1].toLongOrNull() }
            .firstOrNull { it > 0L } ?: 0L
        return Triple(user, uid, hasDir)
    }

    private enum class CookieState { VALID, REVOKED, NET_ERROR }
    private data class CookieOutcome(val status: CookieState, val username: String = "", val userId: Long = 0L)

    private fun validateCookie(cookie: String): CookieOutcome {
        if (cookie.length < 40) return CookieOutcome(CookieState.REVOKED)
        return runCatching {
            val conn = (URL("https://users.roblox.com/v1/users/authenticated").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("Cookie", ".ROBLOSECURITY=$cookie")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val res = when (code) {
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val name = json.optString("name", "")
                    val id = json.optLong("id", 0L)
                    if (name.isNotBlank()) CookieOutcome(CookieState.VALID, name, id)
                    else CookieOutcome(CookieState.REVOKED)
                }
                401, 403 -> CookieOutcome(CookieState.REVOKED)
                else -> CookieOutcome(CookieState.NET_ERROR)
            }
            conn.disconnect()
            res
        }.getOrDefault(CookieOutcome(CookieState.NET_ERROR))
    }
}
