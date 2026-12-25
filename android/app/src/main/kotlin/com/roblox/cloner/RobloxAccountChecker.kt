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
        val checkedAtMs: Long = 0L,
        val hasCookieCandidate: Boolean = false
    )

    private const val CACHE_TTL_MS = 5 * 60_000L
    private const val LOGGED_OUT_CACHE_TTL_MS = 30_000L
    private val cache = ConcurrentHashMap<String, AccountStatus>()

    fun checkClone(pkg: String, forceRefresh: Boolean = false): AccountStatus {
        if (!RobloxInspector.isRootAvailable()) {
            return AccountStatus(LoginState.UNKNOWN, reason = "Root unavailable", checkedAtMs = System.currentTimeMillis())
        }

        val now = System.currentTimeMillis()
        val cached = cache[pkg]
        if (!forceRefresh && cached != null) {
            val ttl = if (cached.state == LoginState.LOGGED_IN) CACHE_TTL_MS else LOGGED_OUT_CACHE_TTL_MS
            if ((now - cached.checkedAtMs) < ttl) return cached
        }

        val (diskUser, diskUid, hasDataDir, appStorageSignedOut, diskShellOk) = readDiskAccount(pkg)
        if (!diskShellOk) {
            // Root shell timed out or returned empty — NEVER falsely mark a signed-in clone as LOGGED OUT!
            val status = if (cached != null && cached.state == LoginState.LOGGED_IN) {
                cached.copy(checkedAtMs = now)
            } else {
                AccountStatus(
                    state = LoginState.UNKNOWN,
                    username = cached?.username.orEmpty(),
                    userId = cached?.userId ?: 0L,
                    reason = "Session check timed out",
                    checkedAtMs = now
                )
            }
            cache[pkg] = status
            return status
        }
        if (hasDataDir && appStorageSignedOut) {
            val status = AccountStatus(
                state = LoginState.LOGGED_OUT,
                username = "",
                userId = 0L,
                reason = "Signed out (Login screen)",
                checkedAtMs = now
            )
            cache[pkg] = status
            return status
        }

        val extraction = extractCookieCandidates(pkg)
        val candidates = extraction.fullCookies

        if (!extraction.scanOk) {
            // Cookie scan shell failed/timed out — preserve previous LOGGED_IN state, never false-logout!
            val status = if (cached != null && cached.state == LoginState.LOGGED_IN) {
                cached.copy(checkedAtMs = now)
            } else {
                AccountStatus(
                    state = LoginState.UNKNOWN,
                    username = diskUser.ifBlank { cached?.username.orEmpty() },
                    userId = if (diskUid > 0L) diskUid else (cached?.userId ?: 0L),
                    reason = "Cookie scan unavailable",
                    checkedAtMs = now
                )
            }
            cache[pkg] = status
            return status
        }

        if (candidates.isEmpty()) {
            // Only keep UNKNOWN when we ALSO have corroborating account identity (username/UID on disk
            // or a previously verified LOGGED_IN session). If a user merely opened a clone and cancelled
            // login, WebView may leave an empty/deleted .ROBLOSECURITY entry in Cookies/WAL with NO disk
            // account — that must be treated as LOGGED_OUT, never auto-launched!
            val hasDiskIdentity = diskUser.isNotBlank() || diskUid > 0L || cached?.state == LoginState.LOGGED_IN
            if (hasDiskIdentity && (
                    extraction.sawTruncatedBanner ||
                        (extraction.cookiesDbExists && extraction.cookieRowPresent) ||
                        (cached != null && cached.state == LoginState.LOGGED_IN && (diskUser.isNotBlank() || diskUid > 0L))
                )
            ) {
                val status = if (cached != null && cached.state == LoginState.LOGGED_IN) {
                    cached.copy(checkedAtMs = now)
                } else {
                    AccountStatus(
                        state = LoginState.UNKNOWN,
                        username = diskUser,
                        userId = diskUid,
                        reason = "Session cookie unreadable",
                        checkedAtMs = now
                    )
                }
                cache[pkg] = status
                return status
            }
            val status = if (!hasDataDir || (diskUser.isBlank() && diskUid <= 0L) || extraction.cookiesDbExists) {
                AccountStatus(
                    state = LoginState.LOGGED_OUT,
                    username = "",
                    userId = 0L,
                    reason = "No active Roblox session",
                    checkedAtMs = now
                )
            } else {
                AccountStatus(
                    state = LoginState.UNKNOWN,
                    username = diskUser,
                    userId = diskUid,
                    reason = "Session check unavailable",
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
                username = "",
                userId = 0L,
                reason = "Session expired (401)",
                checkedAtMs = now
            )
            cached != null && cached.state == LoginState.LOGGED_IN -> cached.copy(checkedAtMs = now, hasCookieCandidate = true)
            else -> AccountStatus(
                state = LoginState.UNKNOWN,
                username = diskUser,
                userId = diskUid,
                reason = "Session verify pending",
                checkedAtMs = now,
                hasCookieCandidate = true
            )
        }
        cache[pkg] = status
        return status
    }

    fun getCached(pkg: String): AccountStatus? = cache[pkg]
    fun invalidate(pkg: String) {
        cache.remove(pkg)
    }
    fun invalidateAll() {
        cache.clear()
    }

    private data class CookieExtraction(
        val fullCookies: List<String>,
        val sawTruncatedBanner: Boolean,
        val cookiesDbExists: Boolean,
        val cookieRowPresent: Boolean,
        val scanOk: Boolean
    )

    private fun extractCookieCandidates(pkg: String): CookieExtraction {
        val cmd = """
            db_found=0
            row_found=0
            for f in \
              /data/data/$pkg/app_webview/Default/Network/Cookies-wal \
              /data/data/$pkg/app_webview/Default/Network/Cookies \
              /data/data/$pkg/app_webview/Default/Cookies-wal \
              /data/data/$pkg/app_webview/Default/Cookies \
              /data/data/$pkg/app_webview/Cookies-wal \
              /data/data/$pkg/app_webview/Cookies; do
              if [ -f "${'$'}f" ]; then
                db_found=1
                if command -v sqlite3 >/dev/null 2>&1; then
                  case "${'$'}f" in
                    *-wal) ;;
                    *)
                      val=${'$'}(sqlite3 "${'$'}f" "SELECT value FROM cookies WHERE name='.ROBLOSECURITY' AND length(value) > 0 ORDER BY last_update_utc DESC LIMIT 3;" 2>/dev/null)
                      if [ -n "${'$'}val" ]; then
                        row_found=1
                        printf 'SQL:%s\n' "${'$'}val"
                      fi
                      enc=${'$'}(sqlite3 "${'$'}f" "SELECT length(encrypted_value) FROM cookies WHERE name='.ROBLOSECURITY' AND length(encrypted_value) > 0 LIMIT 1;" 2>/dev/null)
                      if [ -n "${'$'}enc" ] && [ "${'$'}enc" != "0" ]; then
                        row_found=1
                      fi
                      ;;
                  esac
                else
                  if grep -aq '\.ROBLOSECURITY' "${'$'}f" 2>/dev/null; then
                    row_found=1
                  fi
                fi
                # IMPORTANT: include literal '|' in character class so we do NOT truncate at the second '|_' separator!
                grep -aoE '_\|WARNING:-DO-NOT-SHARE-THIS\.?--[A-Za-z0-9_.%-]+\|_[A-Za-z0-9_.%+/=\-]+' "${'$'}f" 2>/dev/null | tail -n 5 | sed 's/^/FULL:/'
                if grep -aq '_|WARNING:-DO-NOT-SHARE-THIS' "${'$'}f" 2>/dev/null; then
                  echo 'BANNER:1'
                fi
              fi
            done
            echo "DB:${'$'}db_found"
            echo "ROW:${'$'}row_found"
        """.trimIndent()
        val raw = RobloxInspector.execRoot(cmd, timeoutSec = 10L)
        if (raw.isBlank() || !raw.contains("DB:")) return CookieExtraction(emptyList(), false, false, false, false)

        var dbFound = false
        var rowFound = false
        var sawBanner = false
        val collected = LinkedHashSet<String>()

        for (line in raw.lines()) {
            val t = line.trim()
            when {
                t == "DB:1" -> dbFound = true
                t == "ROW:1" -> rowFound = true
                t == "BANNER:1" -> sawBanner = true
                t.startsWith("SQL:") || t.startsWith("FULL:") -> {
                    val v = sanitizeCookie(t.substringAfter(':'))
                    if (isCompleteRobloxCookie(v)) {
                        collected.add(v)
                    }
                }
            }
        }
        // Prefer latest-seen cookies (WAL entries appear last in grep output)
        return CookieExtraction(
            fullCookies = collected.toList().reversed(),
            sawTruncatedBanner = sawBanner && collected.isEmpty(),
            cookiesDbExists = dbFound,
            cookieRowPresent = rowFound,
            scanOk = true
        )
    }

    private fun sanitizeCookie(raw: String): String {
        var s = raw.trim()
        // If SQLite binary layout bled an adjacent column (e.g. ".roblox.com" or "/"), strip it cleanly.
        val pathIdx = s.indexOf('/')
        val payloadStart = s.lastIndexOf("|_")
        if (pathIdx > payloadStart && payloadStart >= 0) {
            s = s.substring(0, pathIdx)
        }
        val dotRoblox = s.indexOf(".roblox.com")
        if (dotRoblox > payloadStart && payloadStart >= 0) {
            s = s.substring(0, dotRoblox)
        }
        return s.trim()
    }

    private fun isCompleteRobloxCookie(cookie: String): Boolean {
        val sep = cookie.lastIndexOf("|_")
        if (sep < 0) return false
        val payload = cookie.substring(sep + 2)
        return payload.length >= 80
    }

    private data class DiskAccountInfo(
        val username: String,
        val userId: Long,
        val hasDataDir: Boolean,
        val explicitlySignedOut: Boolean,
        val shellOk: Boolean
    )

    private fun readDiskAccount(pkg: String): DiskAccountInfo {
        val raw = RobloxInspector.execRoot(
            "[ -d '/data/data/$pkg' ] && echo '__DIR_OK__' || echo '__DIR_NO__'; " +
                "for ap in '/data/data/$pkg/files/appData/LocalStorage/appStorage.json' '/data/data/$pkg/files/LocalStorage/appStorage.json'; do " +
                "[ -f \"${'$'}ap\" ] && { echo '__APPSTORAGE_OK__'; cat \"${'$'}ap\" 2>/dev/null; }; done; " +
                "grep -rnEI 'UserName|Username|UserId|userId' '/data/data/$pkg/shared_prefs/' 2>/dev/null | head -n 20",
            timeoutSec = 8L
        )
        val shellOk = raw.contains("__DIR_OK__") || raw.contains("__DIR_NO__")
        val hasDir = raw.contains("__DIR_OK__")
        val hasAppStorage = raw.contains("__APPSTORAGE_OK__")
        val badUsers = setOf("null", "none", "true", "false", "unknown", "empty", "value", "string", "name", "key")
        val jsonUser = Regex("\"(?:UserName|Username)\"\\s*:\\s*\"([a-zA-Z0-9_]{3,20})\"")
            .findAll(raw)
            .map { it.groupValues[1] }
            .firstOrNull { it.lowercase() !in badUsers }
            .orEmpty()
        val xmlUser = if (jsonUser.isBlank()) {
            Regex("name=\"[^\"]*(?:UserName|Username)[^\"]*\">([a-zA-Z0-9_]{3,20})<")
                .findAll(raw)
                .map { it.groupValues[1] }
                .firstOrNull { it.lowercase() !in badUsers }
                .orEmpty()
        } else ""
        val user = jsonUser.ifBlank { xmlUser }
        val jsonUid = Regex("\"(?:UserId|userId)\"\\s*:\\s*\"?(-?\\d+)\"?")
            .findAll(raw)
            .mapNotNull { it.groupValues[1].toLongOrNull() }
            .firstOrNull { it > 0L } ?: 0L
        val xmlUid = if (jsonUid <= 0L) {
            Regex("(?:UserId|userId)[^0-9\\-]{1,16}(-?\\d+)")
                .findAll(raw)
                .mapNotNull { it.groupValues[1].toLongOrNull() }
                .firstOrNull { it > 0L } ?: 0L
        } else 0L
        val uid = if (jsonUid > 0L) jsonUid else xmlUid

        val explicitEmptyUid = hasAppStorage &&
            Regex("\"UserId\"\\s*:\\s*(\"\"|\"-1\"|\"0\"|-1|0)").containsMatchIn(raw)
        val explicitEmptyUser = hasAppStorage &&
            Regex("\"User[nN]ame\"\\s*:\\s*\"\"").containsMatchIn(raw)
        val signedOut = hasAppStorage && user.isBlank() && uid <= 0L && (explicitEmptyUid || explicitEmptyUser)

        return DiskAccountInfo(user, uid, hasDir, signedOut, shellOk)
    }

    private enum class CookieState { VALID, REVOKED, NET_ERROR }
    private data class CookieOutcome(val status: CookieState, val username: String = "", val userId: Long = 0L)

    private fun validateCookie(cookie: String): CookieOutcome {
        if (!isCompleteRobloxCookie(cookie)) return CookieOutcome(CookieState.NET_ERROR)
        return runCatching {
            val conn = (URL("https://users.roblox.com/v1/users/authenticated").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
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
                    else CookieOutcome(CookieState.NET_ERROR)
                }
                // Only HTTP 401 confirms an invalidated cookie; 403/429 can be Cloudflare or rate limits.
                401 -> CookieOutcome(CookieState.REVOKED)
                else -> CookieOutcome(CookieState.NET_ERROR)
            }
            conn.disconnect()
            res
        }.getOrDefault(CookieOutcome(CookieState.NET_ERROR))
    }
}
