package com.roblox.cloner

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.android.apksig.ApkSigner
import java.io.*
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Full on-device APK cloner & signer dedicated to Roblox / Delta APKs:
 * 1. Resolves source APK (installed `com.roblox.*` package incl. split `.so` libs, file path, or content:// URI)
 * 2. Patches binary `AndroidManifest.xml` (package, label, authorities, permissions, metadata, BootstrapProvider)
 * 3. Patches `resources.arsc` package table name
 * 4. Renders corner slot badge + optional hue shift onto launcher icons
 * 5. Injects `assets/clone_runtime.dex` as next `classesN.dex`
 * 6. Writes uncompressed 4KB-page-aligned `.so` native libraries & 4B-aligned `resources.arsc`
 * 7. Signs final APK with persistent PKCS12 RSA-2048 keystore via Google `apksig` (v1 + v2 + v3)
 * 8. Installs silently via Root `su` (with auto-granted OVERLAY & permissions) or Android Installer intent.
 */
object ApkClonerEngine {

    data class CloneRequest(
        val sourceType: String, // "installed" | "file" | "uri"
        val sourceValue: String,
        val targetPkg: String,
        val cloneLabel: String,
        val slotNumber: Int,
        val floatingEnabled: Boolean,
        val spoofIdentity: Boolean,
        val deltaSource: Boolean,
        val updateExisting: Boolean,
        val keepAwake: Boolean,
        val badgeColorArgb: Int,
        val hueShiftDeg: Float,
        val tileIndex: Int,
        val tileTotal: Int,
        val spoofedAndroidId: String,
        val autoInstall: Boolean,
        val grantOverlayAfterInstall: Boolean,
        val headlessMode: Boolean = false,
        val stripUnusedAbis: Boolean = false,
        val slimAssets: Boolean = false
    )

    // Genuine 1x1 transparent PNG (67 bytes) for safe skybox/terrain texture slimming.
    private val DUMMY_PNG_1X1 = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte()
    )

    // Genuine minimal 1x1 black JPEG (160 bytes) for safe skybox/terrain .jpg slimming.
    private val DUMMY_JPG_1X1 = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46,
        0x49, 0x46, 0x00, 0x01, 0x01, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00,
        0xFF.toByte(), 0xDB.toByte(), 0x00, 0x43, 0x00,
        0x03, 0x02, 0x02, 0x02, 0x02, 0x02, 0x03, 0x02, 0x02, 0x02, 0x03, 0x03, 0x03, 0x03, 0x04, 0x06,
        0x04, 0x04, 0x04, 0x04, 0x04, 0x08, 0x06, 0x06, 0x05, 0x06, 0x09, 0x08, 0x0A, 0x0A, 0x09, 0x08,
        0x09, 0x09, 0x0A, 0x0C, 0x0F, 0x0C, 0x0A, 0x0B, 0x0E, 0x0B, 0x09, 0x09, 0x0D, 0x11, 0x0D, 0x0E,
        0x0F, 0x10, 0x10, 0x11, 0x10, 0x0A, 0x0C, 0x12, 0x13, 0x12, 0x10, 0x13, 0x0F, 0x10, 0x10, 0x10,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x14, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x09,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x14, 0x10, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0xD2.toByte(), 0xCF.toByte(), 0x20,
        0xFF.toByte(), 0xD9.toByte()
    )

    // Genuine 44-byte silent PCM WAV header (0 samples) for safe audio slimming.
    private val DUMMY_WAV_SILENT = byteArrayOf(
        0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00,
        0x57, 0x41, 0x56, 0x45, 0x66, 0x6D, 0x74, 0x20,
        0x10, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00,
        0x40, 0x1F, 0x00, 0x00, 0x80.toByte(), 0x3E, 0x00, 0x00,
        0x02, 0x00, 0x10, 0x00, 0x64, 0x61, 0x74, 0x61,
        0x00, 0x00, 0x00, 0x00
    )

    private fun extractAbiFromLibEntry(name: String): String? {
        if (!name.startsWith("lib/")) return null
        val rest = name.substring(4)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        return rest.substring(0, slash)
    }

    /**
     * Hard protection guard for Lite Cloning: NEVER touch Delta runtime files, Delta UI/icons,
     * Android `res/` drawables/icons, Roblox UI sprites, cursors, fonts, shaders, scripts, or rigs.
     */
    private fun isProtectedDeltaOrUiAsset(lower: String): Boolean {
        if (!lower.startsWith("assets/")) return true
        if (lower.contains("delta") || lower.contains("gloop") ||
            lower.contains("executor") || lower.contains("imgui") ||
            lower.contains("luau") || lower.contains("icon") ||
            lower.contains("logo") || lower.contains("/ui/") ||
            lower.contains("/cursors/") || lower.contains("/loading/") ||
            lower.contains("/fonts/") || lower.contains("/shaders/") ||
            lower.contains("/scripts/") || lower.contains("/avatar/")
        ) {
            return true
        }
        return false
    }

    /**
     * Returns a tiny valid dummy replacement for heavy non-UI Roblox world textures & WAV sounds
     * (skyboxes, terrain, water normals, particles, PBR materials, bundled sounds).
     * Strictly preserves ALL Delta assets, Delta icons, launcher icons, UI sprites, fonts,
     * shaders, scripts, and avatar rigs so nothing ever breaks or loses Delta UI.
     */
    private fun slimDummyForAsset(name: String): ByteArray? {
        val lower = name.lowercase()
        if (isProtectedDeltaOrUiAsset(lower)) return null
        val isHeavyTextureDir = lower.startsWith("assets/content/sky/") ||
            lower.startsWith("assets/content/textures/sky/") ||
            lower.startsWith("assets/content/textures/cubemap/") ||
            lower.startsWith("assets/content/textures/terrain/") ||
            lower.startsWith("assets/content/textures/water/") ||
            lower.startsWith("assets/content/textures/particles/") ||
            lower.startsWith("assets/content/textures/materials/") ||
            lower.startsWith("assets/extracontent/textures/materials/")
        if (isHeavyTextureDir) {
            return when {
                lower.endsWith(".png") -> DUMMY_PNG_1X1
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> DUMMY_JPG_1X1
                else -> null
            }
        }
        val isHeavySoundDir = lower.startsWith("assets/content/sounds/") ||
            lower.startsWith("assets/extracontent/sounds/")
        if (isHeavySoundDir && lower.endsWith(".wav")) {
            return DUMMY_WAV_SILENT
        }
        return null
    }

    data class CloneResult(
        val ok: Boolean,
        val outputApkPath: String,
        val targetPkg: String,
        val cloneLabel: String,
        val installedViaRoot: Boolean,
        val launchedSystemInstaller: Boolean,
        val message: String
    )

    private class CountingOutputStream(private val delegate: OutputStream) : FilterOutputStream(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }
    }

    /**
     * Frees temporary/downloaded source APKs and leftover staging APKs after a successful clone or
     * update batch. When `deleteStagedOutputs` is false (e.g. Android System Installer UI is still
     * open reading the signed APK), `filesDir/cloned_apks/` and the source APK are preserved so
     * PackageInstaller never fails with a parse error!
     */
    fun cleanupTempAndSourceApks(
        ctx: Context,
        sourcePath: String?,
        deleteStagedOutputs: Boolean = true
    ): Boolean {
        var deletedAny = false
        runCatching {
            val workDir = File(ctx.cacheDir, "cloner_work")
            if (workDir.exists()) {
                workDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".apk", ignoreCase = true)) {
                        if (f.delete()) deletedAny = true
                    }
                }
            }
            if (!deleteStagedOutputs) return@runCatching
            val outDir = File(ctx.filesDir, "cloned_apks")
            if (outDir.exists()) {
                outDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".apk", ignoreCase = true)) {
                        if (f.delete()) deletedAny = true
                    }
                }
            }
            // Keep the user's downloaded source Delta APK intact so it never disappears from the Cloner tab!
        }
        return deletedAny
    }

    fun cloneApk(
        ctx: Context,
        req: CloneRequest,
        onProgress: (stage: String, percent: Int, detail: String) -> Unit
    ): CloneResult {
        val workDir = File(ctx.cacheDir, "cloner_work").apply { mkdirs() }
        val outDir = File(ctx.filesDir, "cloned_apks").apply { mkdirs() }
        val outApkFile = File(outDir, "${req.targetPkg}.apk")
        val unsignedFile = File(workDir, "${req.targetPkg}_unsigned.apk")
        var copiedSourceFile: File? = null

        return try {
            onProgress("source", 5, "Resolving source Roblox APK...")
            val (baseApk, extraSplitApks, origPkg) = resolveSourceApks(ctx, req, workDir) { tmp ->
                copiedSourceFile = tmp
            }

            if (!baseApk.exists() || baseApk.length() < 1024L) {
                throw IllegalStateException("Source APK missing or unreadable.")
            }
            // Re-check after resolving a document URI. A picker name or cached row can be stale.
            val parsed = ctx.packageManager.getPackageArchiveInfo(baseApk.absolutePath, 0)
            val deltaSource = RobloxEdition.hasDeltaMarker(baseApk) ||
                extraSplitApks.any { RobloxEdition.hasDeltaMarker(it) }
            require(origPkg == parsed?.packageName &&
                RobloxEdition.matchesSource(origPkg, deltaSource, req.deltaSource)) {
                "This APK does not match the selected Roblox edition."
            }
            val existing = try {
                ctx.packageManager.getApplicationInfo(req.targetPkg, PackageManager.GET_META_DATA)
            } catch (_: PackageManager.NameNotFoundException) { null }
            require(RobloxEdition.canWriteSlot(existing != null, req.updateExisting,
                existing?.metaData?.getInt("com.robloxcloner.slot_number") == req.slotNumber,
                existing?.let { RobloxInspector.hasDeltaMarker(it) } ?: false, deltaSource)) {
                "This slot changed or belongs to another edition. Refresh your clones."
            }

            val runtimeDexBytes = ctx.assets.open("clone_runtime.dex").use { it.readBytes() }
            if (runtimeDexBytes.isEmpty()) {
                throw IllegalStateException("clone_runtime.dex asset missing from APK.")
            }

            onProgress("inspect", 12, "Inspecting $origPkg (${baseApk.length() / (1024 * 1024)} MB)...")

            val axmlCfg = AxmlBinaryEditor.PatchConfig(
                origPkg = origPkg,
                newPkg = req.targetPkg,
                newLabel = req.cloneLabel,
                slotNumber = req.slotNumber,
                floatingEnabled = false,
                spoofIdentity = req.spoofIdentity,
                keepAwake = req.keepAwake,
                badgeColorArgb = req.badgeColorArgb,
                tileIndex = req.tileIndex,
                tileTotal = req.tileTotal,
                spoofedAndroidId = req.spoofedAndroidId,
                headlessMode = req.headlessMode
            )

            unsignedFile.delete()
            outApkFile.delete()

            val seenEntryNames = HashSet<String>()
            var highestDexIndex = 1
            var strippedAbiCount = 0
            var slimmedAssetCount = 0

            ZipFile(baseApk).use { zip ->
                val entries = zip.entries().toList()
                val availableAbis = LinkedHashSet<String>()
                val abiLibNames = mutableMapOf<String, MutableSet<String>>()
                fun recordLibEntry(entryName: String) {
                    val abi = extractAbiFromLibEntry(entryName) ?: return
                    availableAbis.add(abi)
                    val soName = entryName.substringAfterLast('/').lowercase()
                    if (soName.endsWith(".so")) {
                        abiLibNames.getOrPut(abi) { mutableSetOf() }.add(soName)
                    }
                }
                // Find highest existing classesN.dex and inspect available native ABIs
                for (e in entries) {
                    val m = Regex("""^classes(\d*)\.dex$""").matchEntire(e.name)
                    if (m != null) {
                        val n = m.groupValues[1].toIntOrNull() ?: 1
                        if (n > highestDexIndex) highestDexIndex = n
                    }
                    recordLibEntry(e.name)
                }
                for (splitFile in extraSplitApks) {
                    if (!splitFile.exists()) continue
                    runCatching {
                        ZipFile(splitFile).use { sz ->
                            for (se in sz.entries()) {
                                recordLibEntry(se.name)
                            }
                        }
                    }
                }
                // Keep only the primary matching device ABI (e.g. arm64-v8a on Seaphone) when multiple ABIs exist,
                // ONLY if the kept ABI contains all native libraries present in other ABIs (never strips Delta libs!).
                val keepAbi: String? = if (req.stripUnusedAbis && availableAbis.size > 1) {
                    val candidate = Build.SUPPORTED_ABIS.firstOrNull { it in availableAbis }
                    if (candidate != null) {
                        val candidateLibs = abiLibNames[candidate].orEmpty()
                        val allOtherLibsCovered = abiLibNames.entries
                            .filter { it.key != candidate }
                            .all { (_, libs) -> libs.all { it in candidateLibs } }
                        if (allOtherLibsCovered) candidate else null
                    } else null
                } else {
                    null
                }

                val countingOut = CountingOutputStream(BufferedOutputStream(FileOutputStream(unsignedFile), 65536))
                ZipOutputStream(countingOut).use { zos ->
                    zos.setLevel(Deflater.BEST_SPEED)
                    val total = entries.size.coerceAtLeast(1)
                    var processed = 0
                    val copyBuf = ByteArray(65536)

                    for (entry in entries) {
                        processed++
                        val name = entry.name
                        if (entry.isDirectory) continue
                        if (name.startsWith("META-INF/")) continue // Strip old signatures cleanly
                        if (keepAbi != null) {
                            val entryAbi = extractAbiFromLibEntry(name)
                            if (entryAbi != null && entryAbi != keepAbi) {
                                strippedAbiCount++
                                continue
                            }
                        }
                        if (!seenEntryNames.add(name)) continue

                        if (processed % 60 == 0 || name == "AndroidManifest.xml" || name == "resources.arsc") {
                            val pct = 15 + ((processed * 52) / total).coerceIn(0, 52)
                            onProgress("patch", pct, "Patching $name")
                        }

                        val slimDummy = if (req.slimAssets) slimDummyForAsset(name) else null
                        when {
                            name == "AndroidManifest.xml" -> {
                                val origAxml = zip.getInputStream(entry).use { it.readBytes() }
                                val patchedAxml = AxmlBinaryEditor.patchManifest(origAxml, axmlCfg)
                                writeDeflatedEntry(zos, name, patchedAxml)
                            }
                            name == "resources.arsc" -> {
                                val origArsc = zip.getInputStream(entry).use { it.readBytes() }
                                val patchedArsc = ArscPackageEditor.patchPackageName(origArsc, origPkg, req.targetPkg)
                                writeAlignedStoredEntry(zos, countingOut, name, patchedArsc, align = 4)
                            }
                            IconBadgeRenderer.isLauncherIconEntry(name) -> {
                                val origIcon = zip.getInputStream(entry).use { it.readBytes() }
                                val badgedIcon = runCatching {
                                    IconBadgeRenderer.badgeIconBytes(
                                        origIcon, name, req.slotNumber, req.badgeColorArgb, req.hueShiftDeg
                                    )
                                }.getOrDefault(origIcon)
                                if (entry.method == ZipEntry.STORED) {
                                    writeAlignedStoredEntry(zos, countingOut, name, badgedIcon, align = 4)
                                } else {
                                    writeDeflatedEntry(zos, name, badgedIcon)
                                }
                            }
                            slimDummy != null -> {
                                slimmedAssetCount++
                                if (entry.method == ZipEntry.STORED) {
                                    writeAlignedStoredEntry(zos, countingOut, name, slimDummy, align = 4)
                                } else {
                                    writeDeflatedEntry(zos, name, slimDummy)
                                }
                            }
                            name.startsWith("lib/") && name.endsWith(".so") -> {
                                // Native libs MUST be STORED & 4096-byte page aligned for Android 11+ (streamed in 64KB chunks, zero 112MB RAM alloc!)
                                streamAlignedStoredEntry(zip, entry, zos, countingOut, name, align = 4096, buf = copyBuf)
                            }
                            entry.method == ZipEntry.STORED -> {
                                streamAlignedStoredEntry(zip, entry, zos, countingOut, name, align = 4, buf = copyBuf)
                            }
                            else -> {
                                streamDeflatedEntry(zip, entry, zos, name, buf = copyBuf)
                            }
                        }
                    }

                    // Merge native `.so` & extra assets if source was split-APK installed Roblox
                    for (splitFile in extraSplitApks) {
                        if (!splitFile.exists()) continue
                        ZipFile(splitFile).use { sz ->
                            for (se in sz.entries()) {
                                val sName = se.name
                                if (se.isDirectory || sName.startsWith("META-INF/")) continue
                                if (sName == "AndroidManifest.xml" || sName == "resources.arsc") continue
                                if (keepAbi != null) {
                                    val entryAbi = extractAbiFromLibEntry(sName)
                                    if (entryAbi != null && entryAbi != keepAbi) {
                                        strippedAbiCount++
                                        continue
                                    }
                                }
                                if (!seenEntryNames.add(sName)) continue
                                val slimDummy = if (req.slimAssets) slimDummyForAsset(sName) else null
                                if (slimDummy != null) {
                                    slimmedAssetCount++
                                    if (se.method == ZipEntry.STORED) {
                                        writeAlignedStoredEntry(zos, countingOut, sName, slimDummy, align = 4)
                                    } else {
                                        writeDeflatedEntry(zos, sName, slimDummy)
                                    }
                                } else if (sName.startsWith("lib/") && sName.endsWith(".so")) {
                                    streamAlignedStoredEntry(sz, se, zos, countingOut, sName, align = 4096, buf = copyBuf)
                                } else if (sName.startsWith("assets/") || sName.startsWith("res/")) {
                                    if (se.method == ZipEntry.STORED) {
                                        streamAlignedStoredEntry(sz, se, zos, countingOut, sName, align = 4, buf = copyBuf)
                                    } else {
                                        streamDeflatedEntry(sz, se, zos, sName, buf = copyBuf)
                                    }
                                }
                            }
                        }
                    }

                    // Inject Clone Runtime DEX as next classesN.dex!
                    val nextDexIndex = highestDexIndex + 1
                    val injectedDexName = "classes$nextDexIndex.dex"
                    onProgress("dex", 72, "Injecting $injectedDexName (Floating Window + Hooks)...")
                    writeDeflatedEntry(zos, injectedDexName, runtimeDexBytes)
                }
            }

            onProgress("sign", 82, "Signing cloned APK with v1/v2/v3 APK Signature...")
            signApkWithBundledKeystore(ctx, unsignedFile, outApkFile)
            unsignedFile.delete()
            copiedSourceFile?.delete()

            if (!outApkFile.exists() || outApkFile.length() < 1024L) {
                throw IllegalStateException("Signed APK output failed.")
            }

            // Pre-configure Floating Window bounds if root is available or before install
            var installedViaRoot = false
            var launchedInstaller = false
            var rootInstallError = ""
            if (req.autoInstall) {
                onProgress("install", 92, "Installing ${req.cloneLabel} (${req.targetPkg}) via root terminal...")
                if (RobloxInspector.isRootAvailable(forceRecheck = true)) {
                    runCatching { outApkFile.setReadable(true, false) }
                    val apkSize = outApkFile.length()
                    val tmpStage = "/data/local/tmp/relife_clone_${req.slotNumber}.apk"
                    val installOut = RobloxInspector.execRoot(
                        "settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1; " +
                            "settings put global package_verifier_enable 0 >/dev/null 2>&1; " +
                            "cmd appops set '${ctx.packageName}' REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1; " +
                            "rm -f '$tmpStage'; " +
                            "cat '${outApkFile.absolutePath}' > '$tmpStage' 2>/dev/null || cp -f '${outApkFile.absolutePath}' '$tmpStage' 2>/dev/null; " +
                            "chmod 644 '$tmpStage' 2>/dev/null; " +
                            "chcon u:object_r:shell_data_file:s0 '$tmpStage' 2>/dev/null; " +
                            "sync; " +
                            "sz=\$(stat -c %s '$tmpStage' 2>/dev/null || echo 0); " +
                            "if [ ! -s '$tmpStage' ]; then echo 'STAGE_FAIL'; " +
                            "elif [ \"\$sz\" != \"$apkSize\" ]; then echo \"STAGE_TRUNCATED:\$sz/$apkSize (low storage?)\"; else " +
                            "out=\$(pm install -r -g '$tmpStage' 2>&1); " +
                            "case \"\$out\" in *Success*) echo \"\$out\";; *) " +
                            "out2=\$(pm install -r '$tmpStage' 2>&1); " +
                            "case \"\$out2\" in *Success*) echo \"\$out2\";; *) " +
                            "out3=\$(cmd package install -r -S $apkSize < '$tmpStage' 2>&1); " +
                            "case \"\$out3\" in *Success*) echo \"\$out3\";; *) " +
                            "out4=\$(pm install -r -d -t '$tmpStage' 2>&1); echo \"\$out | \$out2 | \$out3 | \$out4\";; esac;; esac;; esac; fi; " +
                            "rm -f '$tmpStage'",
                        timeoutSec = 180L
                    )
                    installedViaRoot = installOut.contains("Success", ignoreCase = true)
                    if (installedViaRoot) {
                        if (req.grantOverlayAfterInstall) {
                            RobloxInspector.execRoot(
                                "appops set '${req.targetPkg}' SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; " +
                                    "pm grant '${req.targetPkg}' android.permission.SYSTEM_ALERT_WINDOW >/dev/null 2>&1; " +
                                    "dumpsys deviceidle whitelist +'${req.targetPkg}' >/dev/null 2>&1"
                            )
                        }
                        // Floating mode permanently removed — never write floating window bounds into new clones.
                        // Never pre-create /data/data/<pkg>/files as root before Roblox initializes on first launch!
                        // Give PackageManager a brief moment to settle before a back-to-back clone install
                        outApkFile.delete()
                        Thread.sleep(1500L)
                    } else {
                        // Root device: NEVER pop up Android's unknown-sources dialog! Surface exact terminal output.
                        rootInstallError = installOut.ifBlank { "Root pm install timed out or returned empty output" }
                    }
                } else {
                    launchedInstaller = launchPackageInstaller(ctx, outApkFile)
                }
            }

            if (req.autoInstall && !installedViaRoot && !launchedInstaller && rootInstallError.isNotEmpty()) {
                return CloneResult(
                    ok = false,
                    outputApkPath = outApkFile.absolutePath,
                    targetPkg = req.targetPkg,
                    cloneLabel = req.cloneLabel,
                    installedViaRoot = false,
                    launchedSystemInstaller = false,
                    message = "Silent root install failed: $rootInstallError"
                )
            }

            val slimNote = buildString {
                if (strippedAbiCount > 0) append(" • Stripped $strippedAbiCount extra ABI lib(s)")
                if (slimmedAssetCount > 0) append(" • Slimmed $slimmedAssetCount heavy asset(s)")
            }
            onProgress("done", 100, if (installedViaRoot) "Clone installed silently!$slimNote" else "Signed APK ready!$slimNote")
            CloneResult(
                ok = true,
                outputApkPath = outApkFile.absolutePath,
                targetPkg = req.targetPkg,
                cloneLabel = req.cloneLabel,
                installedViaRoot = installedViaRoot,
                launchedSystemInstaller = launchedInstaller,
                message = when {
                    installedViaRoot -> "Cloned, signed & installed ${req.cloneLabel} (${req.targetPkg}) silently!$slimNote"
                    launchedInstaller -> "Cloned & signed! Confirm Android's install prompt for ${req.cloneLabel}.$slimNote"
                    else -> "Built & signed APK at ${outApkFile.absolutePath}$slimNote"
                }
            )
        } catch (t: Throwable) {
            unsignedFile.delete()
            copiedSourceFile?.delete()
            onProgress("error", 0, t.message ?: "Clone failed")
            CloneResult(
                ok = false,
                outputApkPath = "",
                targetPkg = req.targetPkg,
                cloneLabel = req.cloneLabel,
                installedViaRoot = false,
                launchedSystemInstaller = false,
                message = t.message ?: t.javaClass.simpleName
            )
        }
    }

    // ReLife always packages its own runtime as the last, separate classesN.dex.
    // Replace only that entry. Never re-clone a clone or rewrite its user configuration.
    internal fun buildLiveUpdate(source: File, pkg: String, runtime: ByteArray, unsigned: File) {
        ZipFile(source).use { zip ->
            val entries = zip.entries().toList()
            val dex = entries.filter { it.name.matches(Regex("""classes\d+\.dex""")) }
                .maxByOrNull { it.name.removePrefix("classes").removeSuffix(".dex").toInt() }
            require(dex != null && dex.size in 1L..2_097_152L) { "No separate ReLife runtime. Use Cloner." }
            val old = zip.getInputStream(dex).use { it.readBytes().toString(Charsets.ISO_8859_1) }
            val prefix = "Lcom/robloxcloner/runtime/"
            require(old.startsWith("dex\n") &&
                (prefix + "CloneBootstrapProvider;") in old && (prefix + "FloatingWindowController;") in old) {
                "Unexpected clone runtime. Use Cloner."
            }
            require(runtime.toString(Charsets.ISO_8859_1).contains(prefix + "LiveSessionService;"))
            val manifest = zip.getEntry("AndroidManifest.xml") ?: error("Missing manifest")
            val patched = AxmlBinaryEditor.upgradeLiveManifest(zip.getInputStream(manifest).use { it.readBytes() }, pkg)
            val stream = CountingOutputStream(BufferedOutputStream(FileOutputStream(unsigned), 65536))
            ZipOutputStream(stream).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                val buffer = ByteArray(65536)
                for (entry in entries) {
                    val name = entry.name
                    when {
                        entry.isDirectory || name.startsWith("META-INF/") -> continue
                        name == manifest.name -> writeDeflatedEntry(out, name, patched)
                        name == dex.name -> writeDeflatedEntry(out, name, runtime)
                        entry.method == ZipEntry.STORED -> streamAlignedStoredEntry(zip, entry, out, stream,
                            name, if (name.endsWith(".so")) 16384 else 4, buffer)
                        else -> streamDeflatedEntry(zip, entry, out, name, buffer)
                    }
                }
            }
        }
    }

    /** Returns false when Android needs the user's installer confirmation. Never uninstall. */
    @Suppress("DEPRECATION")
    fun upgradeLiveClone(ctx: Context, pkg: String, allowed: () -> Boolean): Boolean {
        val pm = ctx.packageManager
        val source = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
        val cert = ctx.assets.open("cloner_cert.der").use { it.readBytes() }
        check(Build.VERSION.SDK_INT >= 28 && allowed() && LiveDashboard.enabled() &&
            (source.metaData?.getInt("com.robloxcloner.slot_number") ?: 0) in 1..LicenseManager.getMaxClonesAllowed() &&
            pm.hasSigningCertificate(pkg, cert, PackageManager.CERT_INPUT_RAW_X509)) { "Unverified clone" }
        val base = File(source.sourceDir)
        check(ctx.cacheDir.usableSpace > base.length() * 3) { "Free up storage and retry." }
        val dir = File(ctx.cacheDir, "live_updates").apply { mkdirs() }
        val unsigned = File(dir, "unsigned.apk")
        val signed = File(dir, "update.apk")
        var pending = false
        try {
            val runtime = ctx.assets.open("clone_runtime.dex").use { it.readBytes() }
            buildLiveUpdate(base, pkg, runtime, unsigned)
            signApkWithBundledKeystore(ctx, unsigned, signed)
            check(pm.getPackageArchiveInfo(signed.absolutePath, 0)?.packageName == pkg &&
                pm.getApplicationInfo(pkg, 0).sourceDir == source.sourceDir && allowed() &&
                LiveDashboard.enabled()) { "Clone changed. Retry." }
            if (!RobloxInspector.isRootAvailable()) {
                pending = launchPackageInstaller(ctx, signed)
                check(pending) { "Android installer unavailable." }
                return false
            }
            val output = RobloxInspector.execRoot(
                "pm install -r -S ${signed.length()} < '${signed.absolutePath}' 2>&1", timeoutSec = 180L)
            check(output.lineSequence().any { it.trim() == "Success" }) {
                Regex("INSTALL_[A-Z_]+").find(output)?.value ?: "Android did not confirm the update."
            }
            // Strip only leftover floating-window bounds keys; never touch Roblox login cookies or app data.
            val prefFile = "/data/data/$pkg/shared_prefs/${pkg}_preferences.xml"
            RobloxInspector.execRoot(
                "if [ -f '$prefFile' ]; then " +
                    "grep -vE 'name=\"(app_cloner_(current|original)_window|free_form_window)_(left|top|right|bottom)\"|name=\"app_cloner_window_screen_(w|h)\"|name=\"relife_tile_(index|count)\"' '$prefFile' > '$prefFile.tmp' 2>/dev/null && " +
                    "mv '$prefFile.tmp' '$prefFile' 2>/dev/null || rm -f '$prefFile.tmp'; fi",
                timeoutSec = 10L
            )
            return true
        } finally {
            unsigned.delete()
            if (!pending) signed.delete()
        }
    }

    private fun resolveSourceApks(
        ctx: Context,
        req: CloneRequest,
        workDir: File,
        onTempSource: (File) -> Unit
    ): Triple<File, List<File>, String> {
        return when (req.sourceType) {
            "installed" -> {
                val ai = ctx.packageManager.getApplicationInfo(req.sourceValue, 0)
                val base = File(ai.sourceDir)
                val splits = ai.splitSourceDirs?.map { File(it) } ?: emptyList()
                val readOrig = AxmlHelper.readPackageNameFromApk(base) ?: req.sourceValue
                Triple(base, splits, readOrig)
            }
            "uri" -> {
                val uri = Uri.parse(req.sourceValue)
                val tmp = File(workDir, "picked_${System.nanoTime()}.apk")
                ctx.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(tmp).use { out -> inp.copyTo(out) }
                } ?: throw IllegalStateException("Cannot open picked URI")
                onTempSource(tmp)
                val readOrig = AxmlHelper.readPackageNameFromApk(tmp) ?: "com.roblox.client"
                Triple(tmp, emptyList(), readOrig)
            }
            else -> {
                var f = File(req.sourceValue)
                if ((!f.exists() || !f.canRead()) && RobloxInspector.isRootAvailable()) {
                    // Scoped-storage / Seaphone fallback: copy unreadable external APK into workDir via root
                    val safeSrc = req.sourceValue.replace("'", "'\\''")
                    val staged = File(workDir, "src_${System.nanoTime()}.apk")
                    val safeDst = staged.absolutePath.replace("'", "'\\''")
                    val uid = android.os.Process.myUid()
                    RobloxInspector.execRoot(
                        "rm -f '$safeDst'; " +
                            "(cat '$safeSrc' > '$safeDst' 2>/dev/null || cp -f '$safeSrc' '$safeDst' 2>/dev/null) && " +
                            "chown $uid:$uid '$safeDst' 2>/dev/null; chmod 644 '$safeDst' 2>/dev/null",
                        timeoutSec = 60L
                    )
                    if (staged.exists() && staged.length() > 1024L && staged.canRead()) {
                        onTempSource(staged)
                        f = staged
                    }
                }
                if (!f.exists()) throw IllegalStateException("File not found: ${req.sourceValue}")
                if (!f.canRead()) throw IllegalStateException("Permission denied reading: ${req.sourceValue}")
                val readOrig = AxmlHelper.readPackageNameFromApk(f) ?: "com.roblox.client"
                Triple(f, emptyList(), readOrig)
            }
        }
    }

    private fun writeDeflatedEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val ze = ZipEntry(name).apply {
            method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(ze)
        zos.write(data)
        zos.closeEntry()
    }

    private fun streamDeflatedEntry(
        zip: ZipFile,
        srcEntry: ZipEntry,
        zos: ZipOutputStream,
        name: String,
        buf: ByteArray
    ) {
        val ze = ZipEntry(name).apply {
            method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(ze)
        zip.getInputStream(srcEntry).use { inp ->
            while (true) {
                val r = inp.read(buf)
                if (r <= 0) break
                zos.write(buf, 0, r)
            }
        }
        zos.closeEntry()
    }

    private fun streamAlignedStoredEntry(
        zip: ZipFile,
        srcEntry: ZipEntry,
        zos: ZipOutputStream,
        countingOut: CountingOutputStream,
        name: String,
        align: Int,
        buf: ByteArray
    ) {
        var knownSize = srcEntry.size
        var knownCrc = srcEntry.crc
        if (knownSize < 0L || knownCrc < 0L) {
            val crc32 = CRC32()
            var sz = 0L
            zip.getInputStream(srcEntry).use { inp ->
                while (true) {
                    val r = inp.read(buf)
                    if (r <= 0) break
                    crc32.update(buf, 0, r)
                    sz += r
                }
            }
            knownSize = sz
            knownCrc = crc32.value
        }

        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val headerBase = countingOut.bytesWritten + 30L + nameBytes.size
        val rem = (headerBase % align).toInt()
        val padLen = if (rem == 0) 0 else (align - rem)

        val ze = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = knownSize
            compressedSize = knownSize
            crc = knownCrc
            if (padLen > 0) {
                extra = ByteArray(padLen)
            }
        }
        zos.putNextEntry(ze)
        zip.getInputStream(srcEntry).use { inp ->
            while (true) {
                val r = inp.read(buf)
                if (r <= 0) break
                zos.write(buf, 0, r)
            }
        }
        zos.closeEntry()
    }

    private fun writeAlignedStoredEntry(
        zos: ZipOutputStream,
        countingOut: CountingOutputStream,
        name: String,
        data: ByteArray,
        align: Int
    ) {
        val crc = CRC32().apply { update(data) }.value
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        // Local file header before extra = 30 bytes + nameLen
        val headerBase = countingOut.bytesWritten + 30L + nameBytes.size
        val rem = (headerBase % align).toInt()
        val padLen = if (rem == 0) 0 else (align - rem)

        val ze = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            this.crc = crc
            if (padLen > 0) {
                extra = ByteArray(padLen)
            }
        }
        zos.putNextEntry(ze)
        zos.write(data)
        zos.closeEntry()
    }

    private fun signApkWithBundledKeystore(ctx: Context, unsignedApk: File, outApk: File) {
        val keyBytes = ctx.assets.open("cloner_key.pk8").use { it.readBytes() }
        val certBytes = ctx.assets.open("cloner_cert.der").use { it.readBytes() }

        val privKey: PrivateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate

        val signerConfig = ApkSigner.SignerConfig.Builder("RobloxCloner", privKey, listOf(cert)).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(outApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(24)
            .build()
            .sign()
    }

    fun launchPackageInstaller(ctx: Context, apkFile: File): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun queryDisplayNameFromUri(ctx: Context, uri: Uri): String? {
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private object AxmlHelper {
        fun readPackageNameFromApk(apk: File): String? {
            return runCatching {
                ZipFile(apk).use { z ->
                    val e = z.getEntry("AndroidManifest.xml") ?: return null
                    val bytes = z.getInputStream(e).use { it.readBytes() }
                    AxmlBinaryEditor.readManifestPackage(bytes)
                }
            }.getOrNull()
        }
    }
}
