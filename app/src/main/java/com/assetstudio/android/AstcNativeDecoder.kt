package com.assetstudio.android

import android.graphics.Bitmap
import com.assetstudio.unity.AstcTextureExporter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * ASTC LDR/HDR decoder backed by Arm astcenc through the Android NDK.
 * The native bridge returns BGRA bytes for Android ARGB_8888 bitmap storage.
 */
object AstcNativeDecoder {
    private const val ASTC_HEADER_SIZE = 16
    private const val MAX_PIXELS = 8L * 1024L * 1024L

    private val nativeAvailable: Boolean = runCatching {
        System.loadLibrary("assetstudio_astc")
        true
    }.getOrDefault(false)

    private external fun decodeNative(
        compressedBlocks: ByteArray,
        width: Int,
        height: Int,
        blockX: Int,
        blockY: Int,
        profile: Int
    ): ByteArray?

    fun isAvailable(): Boolean = nativeAvailable

    /**
     * Decode a Unity ASTC Texture2D mip level to PNG.
     * profile: 0 = linear LDR, 1 = sRGB LDR, 2 = HDR (preview is clamped to SDR).
     */
    fun decodeToPng(
        fields: Map<String, Any?>,
        payload: ByteArray,
        mipLevel: Int = 0
    ): ByteArray? {
        if (!nativeAvailable) return null
        val format = (fields["m_TextureFormat"] as? Number)?.toInt() ?: return null
        val block = AstcTextureExporter.blockSize(format) ?: return null
        val astcFile = AstcTextureExporter.createFromUnityTexture(fields, payload, mipLevel)
            ?: return null
        if (astcFile.size <= ASTC_HEADER_SIZE) return null

        val width = readU24Le(astcFile, 7)
        val height = readU24Le(astcFile, 10)
        val pixels = width.toLong() * height.toLong()
        if (width <= 0 || height <= 0 || pixels <= 0 || pixels > MAX_PIXELS) return null

        val profile = when (format) {
            in 54..59 -> 1
            in 66..71 -> 2
            else -> 0
        }
        val blocks = astcFile.copyOfRange(ASTC_HEADER_SIZE, astcFile.size)
        val bgra = decodeNative(blocks, width, height, block.x, block.y, profile) ?: return null
        if (bgra.size.toLong() != pixels * 4L) return null

        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(ByteBuffer.wrap(bgra))
            }
        }.getOrNull() ?: return null

        return try {
            ByteArrayOutputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun readU24Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16)
}
