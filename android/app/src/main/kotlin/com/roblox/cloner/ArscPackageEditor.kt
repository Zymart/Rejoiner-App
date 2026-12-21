package com.roblox.cloner

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Updates `ResTable_package.name` inside Android's `resources.arsc` (`0x0200` package chunk)
 * so Android resolves compiled resource tables seamlessly under the cloned package name.
 */
object ArscPackageEditor {
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200

    fun patchPackageName(arscBytes: ByteArray, origPkg: String, newPkg: String): ByteArray {
        if (origPkg == newPkg || newPkg.length > 127 || arscBytes.size < 24) return arscBytes
        val copy = arscBytes.copyOf()
        val bb = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)

        val tableType = bb.short.toInt() and 0xFFFF
        val tableHeaderSize = bb.short.toInt() and 0xFFFF
        val tableSize = bb.int
        if (tableType != RES_TABLE_TYPE || tableHeaderSize < 12) return arscBytes

        var pos = tableHeaderSize
        while (pos + 8 <= copy.size && pos < tableSize) {
            bb.position(pos)
            val chunkType = bb.short.toInt() and 0xFFFF
            val headerSize = bb.short.toInt() and 0xFFFF
            val chunkSize = bb.int
            if (chunkSize <= 0) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE && headerSize >= 268 && pos + 268 <= copy.size) {
                // ResTable_package: [8B header] [4B id] [256B name UTF-16LE (128 chars)]
                val nameOffset = pos + 12
                val curName = readFixedUtf16Name(copy, nameOffset)
                if (curName == origPkg || curName.startsWith("com.roblox.")) {
                    writeFixedUtf16Name(copy, nameOffset, newPkg)
                }
            }
            if (chunkType == RES_STRING_POOL_TYPE || chunkType == RES_TABLE_PACKAGE_TYPE) {
                pos += chunkSize
            } else {
                pos += chunkSize
            }
        }
        return copy
    }

    private fun readFixedUtf16Name(buf: ByteArray, offset: Int): String {
        val sb = StringBuilder()
        for (i in 0 until 128) {
            val idx = offset + i * 2
            val ch = ((buf[idx + 1].toInt() and 0xFF) shl 8) or (buf[idx].toInt() and 0xFF)
            if (ch == 0) break
            sb.append(ch.toChar())
        }
        return sb.toString()
    }

    private fun writeFixedUtf16Name(buf: ByteArray, offset: Int, value: String) {
        val maxChars = minOf(value.length, 127)
        for (i in 0 until 128) {
            val idx = offset + i * 2
            val ch = if (i < maxChars) value[i].code else 0
            buf[idx] = (ch and 0xFF).toByte()
            buf[idx + 1] = ((ch shr 8) and 0xFF).toByte()
        }
    }
}
