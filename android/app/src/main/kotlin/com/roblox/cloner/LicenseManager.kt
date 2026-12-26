package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Enforces strictly 1-HWID server-signed license verification against Delta Dashboard (Netlify).
 * Responses are verified with a pinned ECDSA P-256 Public Key so offline/HTTP-proxy mocks cannot bypass.
 */
object LicenseManager {
    private const val PREF_NAME = "delta_cloner_license"
    private const val KEY_SAVED_LICENSE = "saved_license_key"
    private const val KEY_SERVER_URL = "saved_server_url"
    private const val KEY_SEEN_UPDATE_EPOCH = "seen_update_epoch"

    const val DEFAULT_DASHBOARD_URL = "https://relife-app-seven.vercel.app"
    private const val VAULT_FILENAME = ".relife_vault.json"
    private const val ROOT_VAULT_PATH = "/data/adb/.relife_vault.json"

    // Pinned ECDSA P-256 SPKI Public Key matching Netlify LICENSE_PRIVATE_KEY (public key only!)
    private const val SERVER_PUBLIC_KEY_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGjXfVuofimtDSvGdQzkSdm4hlOKY9zr4hwKemj90HF4SlURryx1janIWOf1TdS/+fzV/7fqqFHi30HgQO5p7gQ=="

    data class VerifiedLicense(
        val valid: Boolean,
        val key: String,
        val tier: String,
        val maxClones: Int,
        val boundDeviceLabel: String,
        val webhookUrl: String,
        val code: String,
        val message: String,
        val hwidPreview: String,
        val installedAppVersion: String,
        val latestAppVersion: String,
        val minAppVersion: String,
        val forceUpdate: Boolean,
        val updateNotes: String,
        val clonerApkUrl: String,
        val updateEpoch: Int,
        val hasAppUpdate: Boolean,
        val forceUpdateRequired: Boolean,
        val isOwner: Boolean,
        val broadcastBanner: String,
        val allowCustomScripts: Boolean,
        val maintenanceMode: Boolean,
        val appKillSwitch: Boolean,
        val verifiedAtMs: Long
    )

    // The splash screen can finish verification before Flutter attaches. Keep
    // the grant only for this verified session, never in preferences or the vault.
    private val previewLock = Any()
    private var previewGrant: LiveRelayStreamer.Grant? = null

    @Volatile
    private var activeSession: VerifiedLicense? = null
        set(value) {
            synchronized(previewLock) {
                if (value == null || value.key != field?.key || !isLicensedInSession()) {
                    LiveRelayStreamer.stop()
                }
                previewGrant = null
                field = value
            }
            if (!isLicensedInSession()) LiveDashboard.revoke()
        }

    internal fun resumeLivePreview(ctx: Context) = synchronized(previewLock) {
        if (!isLicensedInSession()) previewGrant = null
        val grant = previewGrant
        if (grant == null) LiveRelayStreamer.stop()
        else LiveRelayStreamer.configure(ctx.applicationContext, grant)
    }

    fun getSavedKey(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        var saved = prefs.getString(KEY_SAVED_LICENSE, "").orEmpty().trim()
        if (saved.isBlank()) {
            val fromVault = readVaultValue("key")
            if (fromVault.isNotBlank()) {
                saved = fromVault
                prefs.edit().putString(KEY_SAVED_LICENSE, saved).apply()
            }
        }
        return saved
    }

    fun getServerUrl(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        var url = prefs.getString(KEY_SERVER_URL, "").orEmpty().trim().trimEnd('/')
        if (url.isBlank()) {
            val fromVault = readVaultValue("serverUrl").trimEnd('/')
            if (fromVault.isNotBlank()) {
                url = fromVault
                prefs.edit().putString(KEY_SERVER_URL, url).apply()
            }
        }
        if (url.contains("relife-app.netlify.app", ignoreCase = true)) {
            url = DEFAULT_DASHBOARD_URL
            prefs.edit().putString(KEY_SERVER_URL, url).apply()
            writeVaultField("serverUrl", url)
        }
        return url.ifBlank { DEFAULT_DASHBOARD_URL }
    }

    fun setServerUrl(ctx: Context, url: String) {
        val clean = url.trim().trimEnd('/').ifBlank { DEFAULT_DASHBOARD_URL }
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SERVER_URL, clean).apply()
        writeVaultField("serverUrl", clean)
    }

    fun clearSession(ctx: Context) {
        activeSession = null
        DeltaCloneStorage.clearKey(ctx)
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_SAVED_LICENSE).apply()
        writeVaultField("key", "")
    }

    fun startEmailLogin(
        ctx: Context,
        email: String,
        password: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        val cleanEmail = email.trim().lowercase()
        if (cleanEmail.isBlank() || password.isBlank()) {
            return mapOf("ok" to false, "message" to "Enter your registered Gmail and ReLife password.")
        }

        val hwHash = DeviceIdentity.computeHardwareHash()
        val label = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})".trim().take(80)
        val payload = JSONObject().apply {
            put("action", "startLogin")
            put("email", cleanEmail)
            put("password", password)
            put("deviceLabel", label)
            put("hardwareHash", hwHash)
        }

        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            mapOf(
                "ok" to ok,
                "challengeId" to json.optString("challengeId", ""),
                "expiresInSec" to json.optInt("expiresInSec", 300),
                "cooldownSec" to json.optInt("cooldownSec", 30),
                "code" to json.optString("code", if (ok) "OTP_SENT" else "HTTP_$code"),
                "message" to json.optString("message", if (ok) "Verification code sent to your website Notifications tab!" else "Login failed ($code)")
            )
        } catch (t: Throwable) {
            mapOf("ok" to false, "code" to "NETWORK_ERROR", "message" to "Network error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun resendEmailLoginCode(
        ctx: Context,
        challengeId: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        if (challengeId.isBlank()) {
            return mapOf("ok" to false, "code" to "INVALID_CHALLENGE", "message" to "Sign in again to request a new code.")
        }
        val payload = JSONObject().apply {
            put("action", "resendCode")
            put("challengeId", challengeId.trim())
        }
        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            mapOf(
                "ok" to ok,
                "challengeId" to json.optString("challengeId", challengeId.trim()),
                "cooldownSec" to json.optInt("cooldownSec", json.optInt("waitSec", 30)),
                "code" to json.optString("code", if (ok) "OTP_RESENT" else "HTTP_$code"),
                "message" to json.optString("message", if (ok) "A new 6-digit code was sent to your website Notifications tab!" else "Could not resend code ($code)")
            )
        } catch (t: Throwable) {
            mapOf("ok" to false, "code" to "NETWORK_ERROR", "message" to "Network error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun parsePickerKeys(json: JSONObject): List<Map<String, Any?>> {
        val keysArr = json.optJSONArray("keys") ?: JSONArray()
        val keysList = mutableListOf<Map<String, Any?>>()
        for (i in 0 until keysArr.length()) {
            val obj = keysArr.optJSONObject(i) ?: continue
            keysList.add(
                mapOf(
                    "keyId" to obj.optString("keyId", ""),
                    "keyPreview" to obj.optString("keyPreview", ""),
                    "label" to obj.optString("label", ""),
                    "tier" to obj.optString("tier", "standard"),
                    "maxClones" to obj.optInt("maxClones", 9),
                    "durationDays" to obj.optInt("durationDays", 0),
                    "firstActivatedAt" to obj.optString("firstActivatedAt", ""),
                    "expiresAt" to obj.optString("expiresAt", ""),
                    "hwidBound" to obj.optBoolean("hwidBound", false),
                    "boundDeviceLabel" to obj.optString("boundDeviceLabel", ""),
                    "boundToThisDevice" to obj.optBoolean("boundToThisDevice", false),
                    "boundToOtherDevice" to obj.optBoolean("boundToOtherDevice", false),
                    "canResetHwid" to obj.optBoolean("canResetHwid", false),
                    "nextSelfHwidResetAt" to obj.optString("nextSelfHwidResetAt", ""),
                    "expired" to obj.optBoolean("expired", false),
                    "banned" to obj.optBoolean("banned", false),
                    "selectable" to obj.optBoolean("selectable", false),
                    "stateReason" to obj.optString("stateReason", "")
                )
            )
        }
        return keysList
    }

    fun verifyEmailLoginCode(
        ctx: Context,
        challengeId: String,
        otpCode: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        val cleanOtp = otpCode.filter { it.isDigit() }.trim()
        if (challengeId.isBlank() || cleanOtp.length != 6) {
            return mapOf(
                "ok" to false,
                "code" to "INVALID_CODE",
                "message" to "Enter the 6-digit verification code from your website Notifications tab."
            )
        }

        val hwHash = DeviceIdentity.computeHardwareHash()
        val payload = JSONObject().apply {
            put("action", "verifyCode")
            put("challengeId", challengeId.trim())
            put("code", cleanOtp)
            put("fingerprint", JSONObject().apply {
                put("hardwareHash", hwHash)
            })
        }

        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            val selToken = json.optString("selectionToken", "").trim()

            if (!ok || selToken.isBlank()) {
                return mapOf(
                    "ok" to false,
                    "code" to json.optString("code", "OTP_FAILED"),
                    "message" to json.optString("message", "Verification code invalid or expired.")
                )
            }

            val keysList = parsePickerKeys(json)

            mapOf(
                "ok" to true,
                "selectionToken" to selToken,
                "email" to json.optString("email", ""),
                "username" to json.optString("username", ""),
                "keys" to keysList,
                "message" to json.optString("message", "Select an available key to bind to this device.")
            )
        } catch (t: Throwable) {
            mapOf(
                "ok" to false,
                "code" to "NETWORK_ERROR",
                "message" to "Verification error: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    fun refreshAccountKeys(
        ctx: Context,
        selectionToken: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        if (selectionToken.isBlank()) {
            return mapOf("ok" to false, "code" to "INVALID_SESSION", "message" to "Sign in again.")
        }
        val hwHash = DeviceIdentity.computeHardwareHash()
        val payload = JSONObject().apply {
            put("action", "refreshKeys")
            put("selectionToken", selectionToken.trim())
            put("hardwareHash", hwHash)
        }
        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            if (!ok) {
                return mapOf(
                    "ok" to false,
                    "code" to json.optString("code", "REFRESH_FAILED"),
                    "message" to json.optString("message", "Could not refresh keys.")
                )
            }
            val keysList = parsePickerKeys(json)
            mapOf(
                "ok" to true,
                "keys" to keysList,
                "message" to json.optString("message", "")
            )
        } catch (t: Throwable) {
            mapOf(
                "ok" to false,
                "code" to "NETWORK_ERROR",
                "message" to "Network error: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    fun resetAccountKeyHwid(
        ctx: Context,
        selectionToken: String,
        keyId: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        if (selectionToken.isBlank() || keyId.isBlank()) {
            return mapOf("ok" to false, "code" to "INVALID_SELECTION", "message" to "Pick a key to reset first.")
        }
        val hwHash = DeviceIdentity.computeHardwareHash()
        val payload = JSONObject().apply {
            put("action", "resetKeyHwid")
            put("selectionToken", selectionToken.trim())
            put("keyId", keyId.trim())
            put("hardwareHash", hwHash)
        }
        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            if (!ok) {
                return mapOf(
                    "ok" to false,
                    "code" to json.optString("code", "RESET_FAILED"),
                    "message" to json.optString("message", "Could not reset HWID ($code).")
                )
            }
            mapOf(
                "ok" to true,
                "resetKeyId" to json.optString("resetKeyId", keyId.trim()),
                "keys" to parsePickerKeys(json),
                "message" to json.optString("message", "HWID reset! You can now select this key.")
            )
        } catch (t: Throwable) {
            mapOf(
                "ok" to false,
                "code" to "NETWORK_ERROR",
                "message" to "Reset error: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    fun selectAccountKey(
        ctx: Context,
        selectionToken: String,
        keyId: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        val preview = DeviceIdentity.getShortPreview(ctx)
        if (selectionToken.isBlank() || keyId.isBlank()) {
            return mapOf(
                "valid" to false,
                "code" to "INVALID_SELECTION",
                "message" to "Please select an available key.",
                "hwidPreview" to preview,
                "serverUrl" to baseUrl
            )
        }

        val hwHash = DeviceIdentity.computeHardwareHash()
        val payload = JSONObject().apply {
            put("action", "selectKey")
            put("selectionToken", selectionToken.trim())
            put("keyId", keyId.trim())
            put("hardwareHash", hwHash)
        }

        return try {
            val conn = (URL("$baseUrl/api/app-auth").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })
            val ok = code in 200..299 && json.optBoolean("ok", false)
            val chosenKey = json.optString("key", "").trim().uppercase()

            if (!ok || chosenKey.isBlank()) {
                return mapOf(
                    "valid" to false,
                    "code" to json.optString("code", "KEY_SELECT_FAILED"),
                    "message" to json.optString("message", "Could not activate selected key."),
                    "hwidPreview" to preview,
                    "serverUrl" to baseUrl
                )
            }

            verifyAndActivate(ctx, chosenKey, baseUrl)
        } catch (t: Throwable) {
            mapOf(
                "valid" to false,
                "code" to "NETWORK_ERROR",
                "message" to "Activation error: ${t.message ?: t.javaClass.simpleName}",
                "hwidPreview" to preview,
                "serverUrl" to baseUrl
            )
        }
    }

    private val vaultExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val bgSyncExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun wasVerifiedRecently(windowMs: Long): Boolean {
        val cur = activeSession ?: return false
        return cur.valid && (System.currentTimeMillis() - cur.verifiedAtMs) < windowMs
    }

    fun prewarmAsync(ctx: Context) {
        if (wasVerifiedRecently(30_000L)) return
        val appCtx = ctx.applicationContext
        bgSyncExec.execute {
            runCatching { RobloxInspector.isRootAvailable() }
            val saved = getSavedKey(appCtx)
            if (saved.isNotBlank() && !wasVerifiedRecently(30_000L)) {
                runCatching { verifyAndActivate(appCtx, saved) }
            }
        }
    }

    @Synchronized
    fun readVaultValue(field: String): String {
        return readVaultJson().optString(field, "").trim()
    }

    fun writeVaultField(field: String, value: String) {
        // Offload root vault persistence off the UI thread so Start/Stop/Pause/Resume never freeze!
        vaultExec.execute {
            writeVaultFieldSync(field, value)
        }
    }

    @Synchronized
    private fun writeVaultFieldSync(field: String, value: String) {
        runCatching {
            val obj = readVaultJson()
            if (value.isBlank()) {
                obj.remove(field)
            } else {
                obj.put(field, value)
            }
            val raw = obj.toString()
            val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            runCatching {
                if (!docsDir.exists()) docsDir.mkdirs()
                File(docsDir, VAULT_FILENAME).writeText(raw)
            }
            runCatching {
                val mediaDir = File("/storage/emulated/0/Android/media")
                if (mediaDir.exists()) {
                    File(mediaDir, VAULT_FILENAME).writeText(raw)
                }
            }
            runCatching {
                val b64 = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val p = ProcessBuilder("su", "-c", "printf '%s' '$b64' | base64 -d > $ROOT_VAULT_PATH && chmod 600 $ROOT_VAULT_PATH")
                    .redirectErrorStream(true)
                    .start()
                p.waitFor(2, TimeUnit.SECONDS)
            }
        }
    }

    private fun readVaultJson(): JSONObject {
        val candidates = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), VAULT_FILENAME),
            File("/storage/emulated/0/Android/media", VAULT_FILENAME)
        )
        for (f in candidates) {
            val txt = runCatching { if (f.exists() && f.canRead()) f.readText() else "" }.getOrDefault("")
            if (txt.isNotBlank()) {
                val parsed = runCatching { JSONObject(txt) }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        val rootTxt = runCatching {
            val p = ProcessBuilder("su", "-c", "cat $ROOT_VAULT_PATH 2>/dev/null")
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor(2, TimeUnit.SECONDS)
            out.trim()
        }.getOrDefault("")
        if (rootTxt.startsWith("{")) {
            val parsed = runCatching { JSONObject(rootTxt) }.getOrNull()
            if (parsed != null) return parsed
        }
        return JSONObject()
    }

    fun isLicensedInSession(): Boolean {
        val cur = activeSession ?: return false
        if (!cur.valid) return false
        // Require periodic re-check every 12 hours
        return (System.currentTimeMillis() - cur.verifiedAtMs) < 12L * 3600L * 1000L
    }

    fun isOwnerInSession(): Boolean {
        val cur = activeSession ?: return false
        return isLicensedInSession() && (cur.isOwner || cur.tier.equals("owner", ignoreCase = true))
    }

    private fun jsonToKotlin(v: Any?): Any? {
        return when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> {
                val out = mutableMapOf<String, Any?>()
                val keys = v.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = jsonToKotlin(v.opt(k))
                }
                out
            }
            is JSONArray -> {
                val list = mutableListOf<Any?>()
                for (i in 0 until v.length()) {
                    list.add(jsonToKotlin(v.opt(i)))
                }
                list
            }
            else -> v
        }
    }

    fun callOwnerAppApi(
        ctx: Context,
        action: String,
        params: Map<String, Any?> = emptyMap()
    ): Map<String, Any?> {
        if (!isOwnerInSession()) {
            return mapOf("ok" to false, "error" to "Owner privilege required.")
        }
        val ownerKey = activeSession?.key?.trim()?.uppercase().orEmpty()
        if (ownerKey.isBlank()) {
            return mapOf("ok" to false, "error" to "Owner session not initialized.")
        }
        val baseUrl = getServerUrl(ctx)
        val nonce = UUID.randomUUID().toString().replace("-", "").take(24)
        val timestamp = System.currentTimeMillis()
        val attestation = DeviceIdentity.buildSignedAttestation(ctx, ownerKey, nonce, timestamp)

        val payload = JSONObject().apply {
            put("ownerKey", ownerKey)
            put("nonce", nonce)
            put("timestamp", timestamp)
            put("action", action)
            put("fingerprint", JSONObject().apply {
                put("hardwareHash", attestation.hardwareHash)
                put("widevineId", attestation.widevineId)
                put("androidId", attestation.androidId)
                put("keystorePubKey", attestation.keystorePubKey)
                put("signature", attestation.signature)
            })
            for ((k, v) in params) {
                if (v != null) put(k, v)
            }
        }

        return try {
            val conn = (URL("$baseUrl/api/owner-app").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val parsed = jsonToKotlin(JSONObject(bodyStr.ifBlank { "{}" }))
            @Suppress("UNCHECKED_CAST")
            (parsed as? Map<String, Any?>) ?: mapOf("ok" to false, "error" to "Invalid server response")
        } catch (t: Throwable) {
            mapOf("ok" to false, "error" to "Network error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun getMaxClonesAllowed(): Int =
        (activeSession?.takeIf { it.valid }?.maxClones ?: 0).coerceIn(0, 9)

    fun getCurrentMap(ctx: Context): Map<String, Any?> {
        val cur = activeSession
        return mapOf(
            "valid" to isLicensedInSession(),
            "key" to (cur?.key ?: getSavedKey(ctx)),
            "tier" to (cur?.tier ?: ""),
            "maxClones" to (cur?.maxClones ?: 0),
            "boundDeviceLabel" to (cur?.boundDeviceLabel ?: ""),
            "webhookUrl" to (cur?.webhookUrl ?: ""),
            "code" to (cur?.code ?: if (getSavedKey(ctx).isEmpty()) "NOT_ACTIVATED" else "UNVERIFIED"),
            "message" to (cur?.message ?: ""),
            "hwidPreview" to DeviceIdentity.getShortPreview(ctx),
            "serverUrl" to getServerUrl(ctx),
            "installedAppVersion" to (cur?.installedAppVersion ?: ""),
            "latestAppVersion" to (cur?.latestAppVersion ?: ""),
            "minAppVersion" to (cur?.minAppVersion ?: ""),
            "forceUpdate" to (cur?.forceUpdate == true),
            "updateNotes" to (cur?.updateNotes ?: ""),
            "clonerApkUrl" to (cur?.clonerApkUrl ?: ""),
            "updateEpoch" to (cur?.updateEpoch ?: 0),
            "hasAppUpdate" to (cur?.hasAppUpdate == true),
            "forceUpdateRequired" to (cur?.forceUpdateRequired == true),
            "isOwner" to (cur?.isOwner == true || cur?.tier.equals("owner", ignoreCase = true)),
            "broadcastBanner" to (cur?.broadcastBanner ?: ""),
            "allowCustomScripts" to (cur?.allowCustomScripts ?: true),
            "maintenanceMode" to (cur?.maintenanceMode == true),
            "appKillSwitch" to (cur?.appKillSwitch == true)
        )
    }

    fun verifyAndActivate(
        ctx: Context,
        rawKey: String,
        serverUrlOverride: String? = null
    ): Map<String, Any?> {
        val key = rawKey.trim().uppercase()
        if (!serverUrlOverride.isNullOrBlank()) {
            setServerUrl(ctx, serverUrlOverride)
        }
        val baseUrl = getServerUrl(ctx)
        val preview = DeviceIdentity.getShortPreview(ctx)

        if (key.isBlank()) {
            activeSession = null
            return mapOf(
                "valid" to false,
                "code" to "EMPTY_KEY",
                "message" to "Please enter your license key from the dashboard.",
                "hwidPreview" to preview,
                "serverUrl" to baseUrl
            )
        }

        val nonce = UUID.randomUUID().toString().replace("-", "").take(24)
        val timestamp = System.currentTimeMillis()
        val attestation = DeviceIdentity.buildSignedAttestation(ctx, key, nonce, timestamp)

        val clones = runCatching {
            RobloxInspector.listInstalledClones(ctx).size
        }.getOrDefault(0)

        val appVer = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")

        val payload = JSONObject().apply {
            put("key", key)
            put("nonce", nonce)
            put("timestamp", timestamp)
            put("fingerprint", JSONObject().apply {
                put("hardwareHash", attestation.hardwareHash)
                put("widevineId", attestation.widevineId)
                put("androidId", attestation.androidId)
                put("keystorePubKey", attestation.keystorePubKey)
                put("signature", attestation.signature)
                put("deviceLabel", attestation.deviceLabel)
                put("tamperFlags", JSONArray(attestation.tamperFlags))
            })
            put("telemetry", JSONObject().apply {
                put("cloneCount", clones)
                put("appVersion", appVer)
            })
        }

        val endpoint = "$baseUrl/api/verify-key"
        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(bodyStr.ifBlank { "{}" })

            val validFlag = json.optBoolean("valid", false)
            val respCode = json.optString("code", if (validFlag) "OK" else "HTTP_$code")
            val msg = json.optString("message", "Verification failed ($code)")
            val sig = json.optString("sig", "")
            val respNonce = json.optString("nonce", "")
            val serverTime = json.optLong("serverTime", 0L)
            val tier = json.optString("tier", "starter")
            val maxClones = json.optInt("maxClones", 9).coerceIn(1, 9)
            val expiresAt = json.optString("expiresAt", "")
            val boundLabel = json.optString("boundDeviceLabel", attestation.deviceLabel)
            val webhookUrl = json.optString("webhookUrl", "")
            val pendingDeltaKey = json.optString("pendingDeltaKey", "").trim()
            val liveRelayUrl = json.optString("liveRelayUrl", "").trim()
            val liveDeviceToken = json.optString("liveDeviceToken", "").trim()
            var driveUrl = json.optString("deltaDriveUrl", "").trim()

            if (!validFlag || code !in 200..299) {
                activeSession = null
                return mapOf(
                    "valid" to false,
                    "key" to key,
                    "code" to respCode,
                    "message" to msg,
                    "hwidPreview" to preview,
                    "serverUrl" to baseUrl
                )
            }

            if (respNonce != nonce) {
                activeSession = null
                return mapOf(
                    "valid" to false,
                    "key" to key,
                    "code" to "NONCE_MISMATCH",
                    "message" to "Server nonce mismatch (possible replay/proxy).",
                    "hwidPreview" to preview,
                    "serverUrl" to baseUrl
                )
            }

            if (!verifyServerSignature(
                    valid = true,
                    key = key,
                    nonce = respNonce,
                    serverTime = serverTime,
                    tier = tier,
                    maxClones = maxClones,
                    expiresAt = expiresAt,
                    hardwareHash = attestation.hardwareHash,
                    signatureB64 = sig
                )
            ) {
                activeSession = null
                return mapOf(
                    "valid" to false,
                    "key" to key,
                    "code" to "INVALID_SERVER_SIGNATURE",
                    "message" to "Server cryptographic signature invalid (ensure LICENSE_PRIVATE_KEY is set on Netlify).",
                    "hwidPreview" to preview,
                    "serverUrl" to baseUrl
                )
            }

            if (getSavedKey(ctx) != key) DeltaCloneStorage.clearKey(ctx)
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_SAVED_LICENSE, key).apply()
            writeVaultField("key", key)
            writeVaultField("serverUrl", baseUrl)

            var appUpdObj = json.optJSONObject("appUpdate")
            if (appUpdObj == null) {
                appUpdObj = fetchWebsiteConfig(baseUrl)
            }
            if (driveUrl.isBlank()) {
                driveUrl = appUpdObj?.optString("deltaDriveUrl", "").orEmpty().trim()
            }
            if (driveUrl.isNotBlank()) {
                DeltaDriveDownloader.setWebsiteDefaultUrl(ctx, driveUrl)
            }

            val latestAppVer = appUpdObj?.optString("latestAppVersion", "").orEmpty().trim()
            val minAppVer = appUpdObj?.optString("minAppVersion", "").orEmpty().trim()
            val forceUpd = appUpdObj?.optBoolean("forceUpdate", false) == true
            val notes = appUpdObj?.optString("updateNotes", "").orEmpty().trim()
            val clonerUrl = appUpdObj?.optString("clonerApkUrl", "").orEmpty().trim()
            val remoteEpoch = appUpdObj?.optInt("updateEpoch", 0) ?: 0

            val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            confirmSelfUpdate(ctx)
            if (!prefs.contains(KEY_SEEN_UPDATE_EPOCH)) {
                prefs.edit().putInt(KEY_SEEN_UPDATE_EPOCH, remoteEpoch).apply()
            }
            val seenEpoch = prefs.getInt(KEY_SEEN_UPDATE_EPOCH, remoteEpoch)
            val isDowngrade = latestAppVer.isNotBlank() && DeltaUpdateDetector.compareVersions(latestAppVer, appVer) < 0
            val newerVer = latestAppVer.isNotBlank() && DeltaUpdateDetector.compareVersions(latestAppVer, appVer) > 0
            val newerEpoch = !isDowngrade && remoteEpoch > 0 && remoteEpoch > seenEpoch
            val belowMin = minAppVer.isNotBlank() && DeltaUpdateDetector.compareVersions(minAppVer, appVer) > 0
            val hasAppUpdate = newerVer || newerEpoch || belowMin
            val forceUpdateRequired = forceUpd && hasAppUpdate
            if (isDowngrade && remoteEpoch > seenEpoch) {
                prefs.edit().putInt(KEY_SEEN_UPDATE_EPOCH, remoteEpoch).apply()
            }
            if (hasAppUpdate && !forceUpdateRequired) {
                UpdateOverlayController.show(ctx, latestAppVer, notes, remoteEpoch)
            } else {
                UpdateOverlayController.hide(ctx)
            }

            val ownerAppCfg = json.optJSONObject("ownerAppConfig")
            val isOwnerFlag = json.optBoolean("isOwner", false) || tier.equals("owner", ignoreCase = true)

            val verified = VerifiedLicense(
                valid = true,
                key = key,
                tier = tier,
                maxClones = maxClones,
                boundDeviceLabel = boundLabel,
                webhookUrl = webhookUrl,
                code = respCode,
                message = msg,
                hwidPreview = preview,
                installedAppVersion = appVer,
                latestAppVersion = latestAppVer,
                minAppVersion = minAppVer,
                forceUpdate = forceUpd,
                updateNotes = notes,
                clonerApkUrl = clonerUrl,
                updateEpoch = remoteEpoch,
                hasAppUpdate = hasAppUpdate,
                forceUpdateRequired = forceUpdateRequired,
                isOwner = isOwnerFlag,
                broadcastBanner = ownerAppCfg?.optString("broadcastBanner", "").orEmpty().trim(),
                allowCustomScripts = ownerAppCfg?.optBoolean("allowCustomScripts", true) ?: true,
                maintenanceMode = ownerAppCfg?.optBoolean("maintenanceMode", false) == true,
                appKillSwitch = ownerAppCfg?.optBoolean("appKillSwitch", false) == true,
                verifiedAtMs = System.currentTimeMillis()
            )
            synchronized(previewLock) {
                activeSession = verified
                previewGrant = LiveRelayStreamer.Grant.from(liveRelayUrl, liveDeviceToken, boundLabel, baseUrl)
                resumeLivePreview(ctx)
            }
            // Run Delta storage sync asynchronously so opening ReLife never blocks waiting on root I/O!
            if (pendingDeltaKey.isNotEmpty() || !RejoinerEngine.isRunning()) {
                val appCtx = ctx.applicationContext
                bgSyncExec.execute {
                    runCatching {
                        val storage = DeltaCloneStorage.sync(appCtx, dashboardKey = pendingDeltaKey)
                        if (storage.keyApplied) {
                            DeltaKeyHelper.ackDeltaKey(baseUrl, key, attestation.hardwareHash)
                            if (RejoinerEngine.isRunning() || RejoinerEngine.shouldRestoreOnLaunch(appCtx)) {
                                RejoinerEngine.restartFreshAfterKeyUpdate(appCtx)
                            } else if (LiveDashboard.enabled()) {
                                LiveDashboard.restartActiveSessions()
                            }
                        }
                    }
                }
            }
            getCurrentMap(ctx)
        } catch (t: Throwable) {
            activeSession = null
            mapOf(
                "valid" to false,
                "key" to key,
                "code" to "NETWORK_ERROR",
                "message" to "License check error: ${t.message ?: t.javaClass.simpleName}",
                "hwidPreview" to preview,
                "serverUrl" to baseUrl
            )
        }
    }

    private val selfUpdateInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    fun installSelfUpdate(
        ctx: Context,
        customUrl: String?,
        onProgress: (Int, String) -> Unit
    ): Map<String, Any?> {
        if (!selfUpdateInFlight.compareAndSet(false, true)) {
            return mapOf("ok" to false, "message" to "Update already downloading — please wait...")
        }
        try {
            return installSelfUpdateLocked(ctx, customUrl, onProgress)
        } catch (e: Exception) {
            return mapOf("ok" to false, "message" to (e.message ?: "ReLife update failed."))
        } finally {
            selfUpdateInFlight.set(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.buildCode() =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.signers(): Array<ByteArray>? = runCatching {
        (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)
            ?.map { it.toByteArray() }?.toTypedArray()
    }.getOrNull()

    // An install request can be cancelled, rejected or interrupted. Confirm the
    // installed build on the replacement broadcast or the next app verification.
    fun confirmSelfUpdate(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val pending = prefs.getInt("pending_update_epoch", 0)
        if (pending <= 0) return
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (installed.buildCode() < prefs.getLong("pending_update_code", Long.MAX_VALUE) ||
            installed.lastUpdateTime <= prefs.getLong("pending_update_time", Long.MAX_VALUE)) return
        prefs.edit().putInt(KEY_SEEN_UPDATE_EPOCH, maxOf(pending, prefs.getInt(KEY_SEEN_UPDATE_EPOCH, 0)))
            .remove("pending_update_epoch").remove("pending_update_code").remove("pending_update_time").apply()
    }

    @Suppress("DEPRECATION")
    private fun installSelfUpdateLocked(
        ctx: Context,
        customUrl: String?,
        onProgress: (Int, String) -> Unit
    ): Map<String, Any?> {
        val github = "https://github.com/Zymart/Rejoiner-App/releases/download/latest/DeltaCloner.apk"
        val primary = customUrl?.trim().orEmpty().ifBlank { activeSession?.clonerApkUrl.orEmpty() }
        val sources = listOf(primary, github).filter { it.isNotBlank() }.distinct()
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = runCatching { pm.getPackageInfo(ctx.packageName, flags) }
            .getOrElse { pm.getPackageInfo(ctx.packageName, 0) }
        val target = activeSession?.latestAppVersion.orEmpty()
        val minVersion = activeSession?.minAppVersion.orEmpty()
        var failure = "ReLife download failed."
        for ((index, url) in sources.withIndex()) {
            onProgress(5, if (index == 0) "Downloading ReLife update..." else "Trying the official GitHub release...")
            val dl = DeltaDriveDownloader.downloadApkPrivate(ctx, url, onProgress)
            if (!dl.ok || dl.apkPath.isBlank()) {
                failure = dl.message.ifBlank { "ReLife download failed." }
                continue
            }
            val apk = File(dl.apkPath)
            val info = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, flags) }.getOrNull()
                ?: runCatching { pm.getPackageArchiveInfo(apk.absolutePath, 0) }.getOrNull()
            if (info == null) {
                failure = "Android could not read the downloaded APK. Check the update link."
                apk.delete()
                continue
            }
            val candidate = info.versionName.orEmpty()
            val behind = listOf(target, minVersion, installed.versionName.orEmpty()).any {
                it.isNotBlank() && DeltaUpdateDetector.compareVersions(candidate, it) < 0
            }
            val problem = ReLifeUpdate.check(ctx.packageName, info.packageName,
                installed.buildCode(), info.buildCode(), behind).ifEmpty {
                onProgress(92, "Verifying ReLife signing certificates...")
                ReLifeApkSigners.check(installed.signers(), File(ctx.applicationInfo.sourceDir),
                    info.signers(), apk, Build.VERSION.SDK_INT)
            }
            if (problem.isNotEmpty()) {
                failure = problem
                apk.delete()
                continue
            }
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                .putInt("pending_update_epoch", activeSession?.updateEpoch ?: 0)
                .putLong("pending_update_code", info.buildCode())
                .putLong("pending_update_time", installed.lastUpdateTime).commit()

            if (RobloxInspector.isRootAvailable(forceRecheck = true)) {
                onProgress(94, "Installing verified ReLife v$candidate...")
                // Stream directly to Package Manager. It verifies this update against
                // the installed package without a second public copy of the APK.
                val install = """
                    out=${'$'}(pm install -r -S ${apk.length()} < '${apk.absolutePath}' 2>&1)
                    echo "${'$'}out"
                    case "${'$'}out" in
                        *Success*) am start -n '${ctx.packageName}/.MainActivity' >/dev/null 2>&1 ;;
                    esac
                """.trimIndent()
                val result = RobloxInspector.execRoot(install, timeoutSec = 150L)
                if (result.lineSequence().any { it.trim() == "Success" }) {
                    apk.delete()
                    return mapOf("ok" to true, "installedViaRoot" to true, "message" to "ReLife v$candidate installed.")
                }
                val code = Regex("INSTALL_[A-Z_]+").find(result)?.value
                if (code != null) return mapOf("ok" to false, "message" to "Android refused the ReLife update ($code).")
            }
            if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
                return mapOf("needsPermission" to true, "path" to apk.absolutePath)
            }
            onProgress(96, "Waiting for Android install confirmation...")
            return ReLifeInstallReceiver.requestInstall(ctx, apk)
        }
        return mapOf("ok" to false, "message" to failure)
    }

    private fun fetchWebsiteConfig(baseUrl: String): JSONObject? {
        return runCatching {
            val conn = (URL("$baseUrl/api/config").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode in 200..299) {
                JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            } else {
                null
            }
        }.getOrNull()
    }

    private fun verifyServerSignature(
        valid: Boolean,
        key: String,
        nonce: String,
        serverTime: Long,
        tier: String,
        maxClones: Int,
        expiresAt: String,
        hardwareHash: String,
        signatureB64: String
    ): Boolean {
        if (signatureB64.isBlank()) return false
        return runCatching {
            val spkiBytes = Base64.decode(SERVER_PUBLIC_KEY_B64, Base64.DEFAULT)
            val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiBytes))
            val canonical = "${if (valid) "1" else "0"}|$key|$nonce|$serverTime|$tier|$maxClones|$expiresAt|$hardwareHash"
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pubKey)
            verifier.update(canonical.toByteArray(Charsets.UTF_8))
            verifier.verify(Base64.decode(signatureB64, Base64.DEFAULT))
        }.getOrDefault(false)
    }
}
