package com.roblox.cloner

import android.content.Context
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

    const val DEFAULT_DASHBOARD_URL = "https://relife-app.netlify.app"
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

    @Volatile
    private var activeSession: VerifiedLicense? = null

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
                "code" to json.optString("code", if (ok) "OTP_SENT" else "HTTP_$code"),
                "message" to json.optString("message", if (ok) "Verification code sent to your website Notifications tab!" else "Login failed ($code)")
            )
        } catch (t: Throwable) {
            mapOf("ok" to false, "code" to "NETWORK_ERROR", "message" to "Network error: ${t.message ?: t.javaClass.simpleName}")
        }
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
                        "expired" to obj.optBoolean("expired", false),
                        "banned" to obj.optBoolean("banned", false),
                        "selectable" to obj.optBoolean("selectable", false),
                        "stateReason" to obj.optString("stateReason", "")
                    )
                )
            }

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
                        "expired" to obj.optBoolean("expired", false),
                        "banned" to obj.optBoolean("banned", false),
                        "selectable" to obj.optBoolean("selectable", false),
                        "stateReason" to obj.optString("stateReason", "")
                    )
                )
            }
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

    @Synchronized
    fun readVaultValue(field: String): String {
        return readVaultJson().optString(field, "").trim()
    }

    @Synchronized
    fun writeVaultField(field: String, value: String) {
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
            RobloxInspector.listInstalledClonesWithLiveTelemetry(ctx).size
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
            val maxClones = json.optInt("maxClones", 4).coerceIn(1, 9)
            val expiresAt = json.optString("expiresAt", "")
            val boundLabel = json.optString("boundDeviceLabel", attestation.deviceLabel)
            val webhookUrl = json.optString("webhookUrl", "")
            val pendingDeltaKey = json.optString("pendingDeltaKey", "").trim()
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
            activeSession = verified
            // While idle, the dashboard refresh also catches folders created by manual launches.
            if (pendingDeltaKey.isNotEmpty() || !RejoinerEngine.isRunning()) {
                val storage = DeltaCloneStorage.sync(ctx, dashboardKey = pendingDeltaKey)
                if (storage.keyApplied) {
                    DeltaKeyHelper.ackDeltaKey(baseUrl, key, attestation.hardwareHash)
                    if (RejoinerEngine.isRunning() || RejoinerEngine.shouldRestoreOnLaunch(ctx)) {
                        RejoinerEngine.restartFreshAfterKeyUpdate(ctx)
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
        } finally {
            selfUpdateInFlight.set(false)
        }
    }

    private fun installSelfUpdateLocked(
        ctx: Context,
        customUrl: String?,
        onProgress: (Int, String) -> Unit
    ): Map<String, Any?> {
        val ghFallback = "https://github.com/Zymart/Rejoiner-App/releases/download/latest/DeltaCloner.apk"
        val rawUrl = customUrl?.trim()?.takeIf { it.isNotBlank() }
            ?: activeSession?.clonerApkUrl?.takeIf { it.isNotBlank() }
            ?: ""
        val isHtmlShareHost = rawUrl.contains("mediafire.com", ignoreCase = true) ||
            rawUrl.contains("drive.google.com", ignoreCase = true)
        val primaryUrl = if (rawUrl.isBlank() || isHtmlShareHost) ghFallback else rawUrl

        onProgress(5, "Downloading ReLife update...")
        var dl = DeltaDriveDownloader.downloadApkPrivate(ctx, primaryUrl, onProgress)
        if ((!dl.ok || dl.apkPath.isBlank()) && primaryUrl != ghFallback) {
            onProgress(5, "Retrying from direct ReLife release...")
            dl = DeltaDriveDownloader.downloadApkPrivate(ctx, ghFallback, onProgress)
        }
        if (!dl.ok || dl.apkPath.isBlank()) {
            return mapOf("ok" to false, "message" to dl.message.ifBlank { "Download failed" })
        }

        val apkFile = File(dl.apkPath)
        val zipOk = runCatching {
            java.util.zip.ZipFile(apkFile).use { z ->
                z.getEntry("AndroidManifest.xml") != null && z.getEntry("classes.dex") != null
            }
        }.getOrDefault(false)
        val pkgInfo = runCatching { ctx.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0) }.getOrNull()
        val pkgName = pkgInfo?.packageName.orEmpty()
        if (!zipOk || (pkgName.isNotEmpty() && pkgName != ctx.packageName)) {
            runCatching { apkFile.delete() }
            return mapOf(
                "ok" to false,
                "message" to "Downloaded file is not a valid ReLife APK (${pkgName.ifBlank { "zip=${zipOk}, size=${apkFile.length()}" }})."
            )
        }

        val curEpoch = activeSession?.updateEpoch ?: 0
        val installedVer = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")
        val downloadedVer = pkgInfo?.versionName.orEmpty()
        val targetVer = activeSession?.latestAppVersion.orEmpty()
        val isStaleBuild = downloadedVer.isNotBlank() &&
            DeltaUpdateDetector.compareVersions(downloadedVer, installedVer) <= 0 &&
            (targetVer.isBlank() || DeltaUpdateDetector.compareVersions(downloadedVer, targetVer) < 0)
        if (isStaleBuild) {
            runCatching { apkFile.delete() }
            return mapOf(
                "ok" to false,
                "alreadyLatest" to true,
                "message" to "v$targetVer is still building (latest APK is v$downloadedVer). Skipped reinstall to prevent loop."
            )
        }
        if (curEpoch > 0) {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putInt(KEY_SEEN_UPDATE_EPOCH, curEpoch).apply()
        }

        if (RobloxInspector.isRootAvailable(forceRecheck = true)) {
            onProgress(90, "Staging silent terminal update...")
            val apkSize = apkFile.length()
            val tmpPath = "/data/local/tmp/relife_self_upd.apk"
            val scriptPath = "/data/local/tmp/relife_do_install.sh"
            val logPath = "/data/local/tmp/relife_upd.log"

            // Ensure apkFile is readable by root even across Android scoped mount namespaces
            runCatching { apkFile.setReadable(true, false) }
            val stageOut = RobloxInspector.execRoot(
                "settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1; " +
                    "settings put global package_verifier_enable 0 >/dev/null 2>&1; " +
                    "rm -f '$tmpPath'; " +
                    "cat '${apkFile.absolutePath}' > '$tmpPath' 2>/dev/null || cp -f '${apkFile.absolutePath}' '$tmpPath' 2>/dev/null; " +
                    "chmod 644 '$tmpPath' 2>/dev/null; " +
                    "chcon u:object_r:shell_data_file:s0 '$tmpPath' 2>/dev/null; " +
                    "[ -s '$tmpPath' ] && echo READY || echo STAGE_FAIL",
                timeoutSec = 40L
            )
            if (!stageOut.contains("READY")) {
                return mapOf(
                    "ok" to false,
                    "installedViaRoot" to true,
                    "message" to "Root stage failed (will NOT show popup): $stageOut"
                )
            }

            apkFile.delete()
            onProgress(94, "Creating silent install session...")
            val createOut = RobloxInspector.execRoot(
                "cmd package install-create -r -S $apkSize 2>&1 || cmd package install-create -r 2>&1"
            )
            val sessionId = Regex("""\[(\d+)\]""").find(createOut)?.groupValues?.get(1).orEmpty()
            var writeOk = false
            if (sessionId.isNotEmpty()) {
                var writeOut = RobloxInspector.execRoot(
                    "cmd package install-write -S $apkSize $sessionId base.apk '$tmpPath' 2>&1",
                    timeoutSec = 45L
                )
                if (!writeOut.contains("Success", ignoreCase = true)) {
                    writeOut = RobloxInspector.execRoot(
                        "cat '$tmpPath' | cmd package install-write -S $apkSize $sessionId base.apk - 2>&1",
                        timeoutSec = 45L
                    )
                }
                writeOk = writeOut.contains("Success", ignoreCase = true)
            }

            val commitBlock = if (writeOk && sessionId.isNotEmpty()) {
                """
                out=${'$'}(cmd package install-commit $sessionId 2>&1)
                echo "[UPD] commit: ${'$'}out"
                case "${'$'}out" in *Success*) install_ok=1;; esac
                """.trimIndent()
            } else {
                ""
            }

            val pkg = ctx.packageName
            val swapScript = """
                #!/system/bin/sh
                trap '' HUP PIPE INT TERM
                exec >"$logPath" 2>&1
                echo "[UPD] ReLife silent install started ${'$'}(date)"
                sleep 1
                install_ok=0
                $commitBlock
                if [ "${'$'}install_ok" -eq 0 ]; then
                  for attempt in 1 2; do
                    out=${'$'}(pm install -r "$tmpPath" 2>&1)
                    echo "[UPD] pm -r (${'$'}attempt): ${'$'}out"
                    case "${'$'}out" in *Success*) install_ok=1; break;; esac
                    out2=${'$'}(cmd package install -r -S "$apkSize" < "$tmpPath" 2>&1)
                    echo "[UPD] cmd -r (${'$'}attempt): ${'$'}out2"
                    case "${'$'}out2" in *Success*) install_ok=1; break;; esac
                    out3=${'$'}(pm install -r -t -d "$tmpPath" 2>&1)
                    echo "[UPD] pm -r -t -d (${'$'}attempt): ${'$'}out3"
                    case "${'$'}out3" in *Success*) install_ok=1; break;; esac
                    sleep 2
                  done
                fi
                rm -f "$tmpPath" "$scriptPath"
                cmd appops set '$pkg' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
                cmd appops set '$pkg' MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1
                dumpsys deviceidle whitelist +'$pkg' >/dev/null 2>&1
                echo "[UPD] install_ok=${'$'}install_ok"
                if [ "${'$'}install_ok" -eq 1 ]; then
                  am force-stop '$pkg' >/dev/null 2>&1
                  sleep 1
                fi
                am start -n '$pkg/.MainActivity' --activity-no-animation >/dev/null 2>&1
            """.trimIndent()

            val localSh = File(ctx.cacheDir, "relife_do_install.sh")
            localSh.writeText(swapScript)
            runCatching { localSh.setReadable(true, false) }
            RobloxInspector.execRoot("cat '${localSh.absolutePath}' > '$scriptPath' && chmod 755 '$scriptPath' && rm -f '$logPath'")
            localSh.delete()

            val detachCmd = "if command -v setsid >/dev/null 2>&1; then setsid /system/bin/sh '$scriptPath' </dev/null >/dev/null 2>&1 & else nohup /system/bin/sh '$scriptPath' </dev/null >/dev/null 2>&1 & fi"
            RobloxInspector.execRoot(detachCmd)
            onProgress(100, "Silent install running — ReLife will restart automatically!")
            return mapOf(
                "ok" to true,
                "installedViaRoot" to true,
                "message" to "Silent root install started — ReLife will restart automatically in a few seconds!"
            )
        }

        // Non-rooted fallback only
        onProgress(95, "No root detected — opening Android Installer...")
        val launched = ApkClonerEngine.launchPackageInstaller(ctx, apkFile)
        return mapOf(
            "ok" to launched,
            "installedViaRoot" to false,
            "message" to if (launched) "Root not granted — tap Update in Android installer." else "Could not open package installer."
        )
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
