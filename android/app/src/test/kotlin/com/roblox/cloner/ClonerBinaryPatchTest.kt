package com.roblox.cloner

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class ClonerBinaryPatchTest {
    @Test
    fun patchesRealRobloxDeltaManifestAndArsc() {
        val sampleApk = File("C:/Users/zymar/OneDrive/Documents/Rolbox Delta Global 2-2.747.1486.zip")
        if (!sampleApk.exists()) return // Skip gracefully in CI where sample zip isn't present

        ZipFile(sampleApk).use { zip ->
            val axml = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            val arsc = zip.getInputStream(zip.getEntry("resources.arsc")).readBytes()

            assertEquals("com.roblox.clienw", AxmlBinaryEditor.readManifestPackage(axml))

            val patchedAxml = AxmlBinaryEditor.patchManifest(
                axml,
                AxmlBinaryEditor.PatchConfig(
                    origPkg = "com.roblox.clienw",
                    newPkg = "com.roblox.clien1",
                    newLabel = "Roblox Delta Test 1",
                    slotNumber = 1,
                    floatingEnabled = true,
                    spoofIdentity = true,
                    keepAwake = true,
                    badgeColorArgb = 0xFF00F0FF.toInt(),
                    tileIndex = 0,
                    tileTotal = 4,
                    spoofedAndroidId = "deadbeef12345678"
                )
            )
            assertEquals("com.roblox.clien1", AxmlBinaryEditor.readManifestPackage(patchedAxml))
            assertTrue(patchedAxml.size > axml.size)

            val patchedArsc = ArscPackageEditor.patchPackageName(arsc, "com.roblox.clienw", "com.roblox.clien1")
            assertEquals(arsc.size, patchedArsc.size)
            val utf16Match = "com.roblox.clien1".toByteArray(Charsets.UTF_16LE)
            assertTrue(patchedArsc.toList().windowed(utf16Match.size).any { it == utf16Match.toList() })
        }
    }
}
