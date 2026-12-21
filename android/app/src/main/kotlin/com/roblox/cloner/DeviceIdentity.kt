package com.roblox.cloner

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/**
 * Multi-layer hardware identity + AndroidKeyStore attestation for strictly 1-HWID enforcement.
 * Combines immutable SoC/storage/CPU/DRM signals with a hardware-backed non-exportable ECDSA keypair
 * so Xposed / Magisk HWID changers mutating ANDROID_ID or Build props cannot bypass or clone the lock.
 */
object DeviceIdentity {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "delta_cloner_strict_hwid_v1"
    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    private val KNOWN_SPOOF_KEYWORDS = listOf(
        "hwid",
        "deviceidchanger",
        "androididchanger",
        "idchanger",
        "xprivacylua",
        "devicefaker",
        "fakeid",
        "imei.changer",
        "androidfaker"
    )

    data class AttestationPayload(
        val hardwareHash: String,
        val widevineId: String,
        val androidId: String,
        val keystorePubKey: String,
        val signature: String,
        val deviceLabel: String,
        val tamperFlags: List<String>
    )

    fun buildSignedAttestation(
        ctx: Context,
        key: String,
        nonce: String,
        timestamp: Long
    ): AttestationPayload {
        val hwHash = computeHardwareHash()
        val drmId = readWidevineUniqueIdHash()
        val androidId = readAndroidId(ctx)
        val (pubB64, privKey) = getOrCreateKeystorePair()

        val canonical = "$key|$nonce|$timestamp|$hwHash|$drmId|$androidId"
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privKey)
            update(canonical.toByteArray(Charsets.UTF_8))
        }.sign()
        val sigB64 = Base64.encodeToString(sig, Base64.NO_WRAP)

        val label = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})".trim()
        val tamper = detectSpoofIndicators(ctx)

        return AttestationPayload(
            hardwareHash = hwHash,
            widevineId = drmId,
            androidId = androidId,
            keystorePubKey = pubB64,
            signature = sigB64,
            deviceLabel = label.take(80),
            tamperFlags = tamper
        )
    }

    fun getShortPreview(ctx: Context): String {
        val h = computeHardwareHash()
        return if (h.length >= 16) "${h.take(8)}...${h.takeLast(6)}" else h
    }

    private fun getOrCreateKeystorePair(): Pair<String, PrivateKey> {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        val cert = ks.getCertificate(KEY_ALIAS)
        val priv = ks.getKey(KEY_ALIAS, null) as PrivateKey
        val pubB64 = Base64.encodeToString(cert.publicKey.encoded, Base64.NO_WRAP)
        return pubB64 to priv
    }

    private fun readWidevineUniqueIdHash(): String {
        var drm: MediaDrm? = null
        return try {
            drm = MediaDrm(WIDEVINE_UUID)
            val raw = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (raw.isNotEmpty()) sha256Hex(raw) else ""
        } catch (_: Throwable) {
            ""
        } finally {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    drm?.close()
                } else {
                    @Suppress("DEPRECATION")
                    drm?.release()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun readAndroidId(ctx: Context): String {
        return runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        }.getOrDefault("")
    }

    private fun computeHardwareHash(): String {
        val sb = StringBuilder()
        sb.append("board=").append(Build.BOARD).append('|')
        sb.append("hw=").append(Build.HARDWARE).append('|')
        sb.append("fp=").append(Build.FINGERPRINT).append('|')
        sb.append("abis=").append(Build.SUPPORTED_ABIS.joinToString(",")).append('|')
        sb.append("cores=").append(Runtime.getRuntime().availableProcessors()).append('|')
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            sb.append("soc=").append(Build.SOC_MODEL).append('|')
        }
        runCatching {
            val st = StatFs(Environment.getRootDirectory().path)
            sb.append("rootBytes=").append(st.totalBytes).append('|')
        }

        val cpuInfo = readFileSafe("/proc/cpuinfo")
        if (cpuInfo.isNotBlank()) {
            val interesting = cpuInfo.lines()
                .filter { line ->
                    val low = line.lowercase()
                    low.startsWith("hardware") ||
                        low.startsWith("revision") ||
                        low.startsWith("serial") ||
                        low.startsWith("cpu architecture") ||
                        low.startsWith("processor")
                }
                .take(12)
                .joinToString(";")
            sb.append("cpu=").append(interesting).append('|')
        }

        listOf(
            "/sys/class/dmi/id/product_uuid",
            "/sys/block/mmcblk0/device/cid",
            "/sys/block/mmcblk0/device/serial",
            "/sys/block/sda/device/model",
            "/proc/sys/kernel/random/boot_id"
        ).take(4).forEach { path ->
            val v = readFileSafe(path).trim()
            if (v.isNotEmpty()) sb.append(path).append('=').append(v).append('|')
        }

        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun detectSpoofIndicators(ctx: Context): List<String> {
        val flags = mutableListOf<String>()
        runCatching {
            val installed = ctx.packageManager.getInstalledPackages(0)
            for (pkg in installed) {
                val pName = pkg.packageName.lowercase()
                if (KNOWN_SPOOF_KEYWORDS.any { pName.contains(it) }) {
                    flags.add("hwid_changer_app")
                    break
                }
            }
        }
        runCatching {
            val maps = File("/proc/self/maps").takeIf { it.canRead() }?.readText().orEmpty().lowercase()
            if (maps.contains("liblsposed") || maps.contains("libxposed") || maps.contains("edxposed")) {
                flags.add("id_hook_detected")
            }
        }
        return flags.distinct()
    }

    private fun readFileSafe(path: String): String {
        return runCatching {
            val f = File(path)
            if (f.exists() && f.canRead()) f.readText() else ""
        }.getOrDefault("")
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
