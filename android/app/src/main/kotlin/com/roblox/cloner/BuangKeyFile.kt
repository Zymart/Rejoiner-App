package com.roblox.cloner

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.DateFormat
import java.util.Date

/** User-selected Buang file only. No scanning other apps for keys. */
internal object BuangKeyFile {
    const val NAME = "10611639_key.json"
    private const val LIMIT = 16384
    private fun store(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "buang-import.json"))

    fun clear(ctx: Context) = store(ctx).delete()

    // These are format and freshness checks. Only Buang can authorize the key.
    private fun expiry(bytes: ByteArray): Long {
        val obj = JSONObject(bytes.toString(Charsets.UTF_8))
        require(obj.opt("success") == true && (obj.opt("key") as? String)?.isNotBlank() == true)
        val issued = obj.getLong("time")
        val expires = obj.getLong("expire")
        require(issued > 0 && expires > issued && expires <= Long.MAX_VALUE / 1000)
        return expires * 1000
    }

    fun importFile(ctx: Context, uri: Uri): String? {
        if (uri.scheme != "content") return "Choose your Buang JSON file."
        val bytes = runCatching {
            val out = ByteArrayOutputStream()
            requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(2048)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(out.size() + count <= LIMIT)
                    out.write(buffer, 0, count)
                }
            }
            out.toByteArray()
        }.getOrNull() ?: return "Could not read that file. Choose $NAME."
        val expires = runCatching { expiry(bytes) }.getOrNull()
            ?: return "Choose an original $NAME file saved by Buang."
        if (expires <= System.currentTimeMillis()) return "That file has expired. Get a new Buang key."
        val file = store(ctx)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        return null
    }

    fun active(ctx: Context): Pair<File, String>? {
        val file = store(ctx)
        val expires = runCatching { expiry(file.readFully()) }.getOrNull() ?: return null
        if (expires <= System.currentTimeMillis()) {
            file.delete()
            return null
        }
        return file.baseFile to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(expires))
    }

    @Suppress("DEPRECATION")
    fun isReLifeClone(ctx: Context, pkg: String): Boolean = runCatching {
        val cert = ctx.assets.open("cloner_cert.der").use { it.readBytes() }
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            pm.hasSigningCertificate(pkg, cert, PackageManager.CERT_INPUT_RAW_X509)
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
                ?.any { it.toByteArray().contentEquals(cert) } == true
        }
    }.getOrDefault(false)
}
