package com.assetstudio.unity

import java.io.ByteArrayInputStream
import java.io.InputStream

data class SerializedFileHeader(
    val metadataSize: Long,
    val fileSize: Long,
    val formatVersion: Long,
    val dataOffset: Long,
    val endian: String,
    val unityVersion: String?,
    val targetPlatform: Int?,
    val typeTreeEnabled: Boolean?
)

/**
 * Reads the stable SerializedFile header and the leading metadata fields.
 * Full type-tree/object decoding is deliberately a separate next layer.
 */
object SerializedFileReader {
    private const val MAX_HEADER_BYTES = 1024 * 1024

    fun read(input: InputStream): SerializedFileHeader {
        val bytes = input.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_HEADER_BYTES) { "SerializedFile header exceeds safety limit" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        require(bytes.size >= 16) { "SerializedFile is too small" }
        val first = BinaryCursor(bytes)
        val metadataSize = first.u32be()
        val legacyFileSize = first.u32be()
        val version = first.u32be()
        val legacyDataOffset = first.u32be()
        require(version in 5L..100L) { "Unsupported SerializedFile version: $version" }

        var fileSize = legacyFileSize
        var dataOffset = legacyDataOffset
        var headerEnd = 16
        if (version >= 22) {
            require(bytes.size >= 48) { "Truncated SerializedFile v22 header" }
            fileSize = first.i64be()
            dataOffset = first.i64be()
            first.i64be() // unknown/reserved
            headerEnd = 48
        }

        val endian = if (version >= 9) {
            require(bytes.size > headerEnd) { "Missing SerializedFile endian marker" }
            val marker = bytes[headerEnd].toInt() and 0xff
            if (marker == 0) "Little endian" else "Big endian"
        } else "Big endian"

        require(fileSize >= headerEnd && dataOffset in headerEnd.toLong()..fileSize) {
            "Invalid SerializedFile size or data offset"
        }

        var unityVersion: String? = null
        var platform: Int? = null
        var typeTree: Boolean? = null
        val metadataStart = if (version >= 9) headerEnd + 4 else headerEnd
        if (metadataStart < bytes.size && endian == "Big endian") {
            runCatching {
                val meta = BinaryCursor(bytes, metadataStart, minOf(bytes.size, MAX_HEADER_BYTES))
                if (version >= 7) unityVersion = meta.cString(256)
                if (version >= 8) platform = meta.i32be()
                if (version >= 13) typeTree = meta.u8() != 0
            }
        }
        return SerializedFileHeader(metadataSize, fileSize, version, dataOffset, endian, unityVersion, platform, typeTree)
    }
}
