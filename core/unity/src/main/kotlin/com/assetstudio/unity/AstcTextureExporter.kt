package com.assetstudio.unity

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Wraps Unity's raw ASTC blocks in the Khronos .astc file container.
 *
 * This preserves compressed data losslessly in a standard ASTC container.
 */
object AstcTextureExporter {
    private const val MAX_MIP_LEVELS = 16
    private const val MAX_COMPRESSED_BYTES = 128L * 1024L * 1024L
    private const val ASTC_MAGIC = 0x5CA1AB13L

    data class BlockSize(val x: Int, val y: Int)

    fun blockSize(textureFormat: Int): BlockSize? = when (textureFormat) {
        48, 54, 66 -> BlockSize(4, 4)
        49, 55, 67 -> BlockSize(5, 5)
        50, 56, 68 -> BlockSize(6, 6)
        51, 57, 69 -> BlockSize(8, 8)
        52, 58, 70 -> BlockSize(10, 10)
        53, 59, 71 -> BlockSize(12, 12)
        else -> null
    }

    fun isAstcFormat(textureFormat: Int): Boolean = blockSize(textureFormat) != null
    fun isAstcTexture(fields: Map<String, Any?>): Boolean =
        fields.intField("m_TextureFormat")?.let(::isAstcFormat) == true

    fun formatLabel(textureFormat: Int): String? {
        val block = blockSize(textureFormat) ?: return null
        val profile = if (textureFormat in 66..71) "HDR" else "LDR"
        return "ASTC ${block.x}x${block.y} $profile"
    }

    /** Wrap the selected Unity mip payload in a standalone .astc container. */
    fun createFromUnityTexture(
        fields: Map<String, Any?>,
        payload: ByteArray,
        mipLevel: Int = 0
    ): ByteArray? {
        val width = fields.intField("m_Width") ?: return null
        val height = fields.intField("m_Height") ?: return null
        val format = fields.intField("m_TextureFormat") ?: return null
        val block = blockSize(format) ?: return null
        val mipCount = (fields.intField("m_MipCount") ?: 1).coerceIn(1, MAX_MIP_LEVELS)
        if (width <= 0 || height <= 0 || mipLevel !in 0 until mipCount) return null

        var offset = 0L
        var mipWidth = width
        var mipHeight = height
        repeat(mipLevel) {
            val blocksX = (mipWidth.toLong() + block.x - 1L) / block.x
            val blocksY = (mipHeight.toLong() + block.y - 1L) / block.y
            offset += blocksX * blocksY * 16L
            if (offset > payload.size) return null
            mipWidth = (mipWidth shr 1).coerceAtLeast(1)
            mipHeight = (mipHeight shr 1).coerceAtLeast(1)
        }
        val blocksX = (mipWidth.toLong() + block.x - 1L) / block.x
        val blocksY = (mipHeight.toLong() + block.y - 1L) / block.y
        val size = blocksX * blocksY * 16L
        if (size <= 0L || size > MAX_COMPRESSED_BYTES || offset + size > payload.size ||
            offset > Int.MAX_VALUE) return null
        val mipPayload = payload.copyOfRange(offset.toInt(), (offset + size).toInt())
        return createAstcFile(mipWidth, mipHeight, block, mipPayload)
    }

    /** Build a standard 2D ASTC file for one mip level. */
    fun createAstcFile(
        width: Int,
        height: Int,
        blockSize: BlockSize,
        compressedBlocks: ByteArray
    ): ByteArray? {
        if (width <= 0 || height <= 0 || width > 0xFFFFFF || height > 0xFFFFFF) return null
        if (blockSize.x !in setOf(4, 5, 6, 8, 10, 12) ||
            blockSize.y !in setOf(4, 5, 6, 8, 10, 12)) return null
        val blocksX = (width.toLong() + blockSize.x - 1L) / blockSize.x
        val blocksY = (height.toLong() + blockSize.y - 1L) / blockSize.y
        val expected = blocksX * blocksY * 16L
        if (expected != compressedBlocks.size.toLong() || expected > MAX_COMPRESSED_BYTES) return null

        val output = ByteArray(16 + compressedBlocks.size)
        putU32Le(output, 0, ASTC_MAGIC)
        output[4] = blockSize.x.toByte()
        output[5] = blockSize.y.toByte()
        output[6] = 1 // 2D depth
        putU24Le(output, 7, width)
        putU24Le(output, 10, height)
        putU24Le(output, 13, 1)
        compressedBlocks.copyInto(output, 16)
        return output
    }

    /**
     * Convert Unity's concatenated mip payload into a ZIP containing one valid
     * .astc container per mip. Unity stores the largest mip first.
     */
    fun mipmapsToZip(fields: Map<String, Any?>, payload: ByteArray): ByteArray? {
        val width = fields.intField("m_Width") ?: return null
        val height = fields.intField("m_Height") ?: return null
        val format = fields.intField("m_TextureFormat") ?: return null
        val block = blockSize(format) ?: return null
        val count = (fields.intField("m_MipCount") ?: 1).coerceIn(1, MAX_MIP_LEVELS)
        if (width <= 0 || height <= 0) return null

        val output = ByteArrayOutputStream()
        var offset = 0L
        var mipWidth = width
        var mipHeight = height
        ZipOutputStream(output).use { zip ->
            repeat(count) { level ->
                val blocksX = (mipWidth.toLong() + block.x - 1L) / block.x
                val blocksY = (mipHeight.toLong() + block.y - 1L) / block.y
                val levelSize = blocksX * blocksY * 16L
                if (levelSize <= 0L || levelSize > MAX_COMPRESSED_BYTES ||
                    offset + levelSize > payload.size || offset > Int.MAX_VALUE) return null

                val data = payload.copyOfRange(offset.toInt(), (offset + levelSize).toInt())
                val astc = createAstcFile(mipWidth, mipHeight, block, data) ?: return null
                zip.putNextEntry(ZipEntry("mip_$level.astc"))
                zip.write(astc)
                zip.closeEntry()
                if (output.size().toLong() > MAX_COMPRESSED_BYTES) return null

                offset += levelSize
                mipWidth = (mipWidth shr 1).coerceAtLeast(1)
                mipHeight = (mipHeight shr 1).coerceAtLeast(1)
            }
        }
        return output.toByteArray()
    }

    private fun Map<String, Any?>.intField(name: String): Int? {
        fun find(value: Any?): Int? = when (value) {
            is Map<*, *> -> {
                val direct = value[name]
                when (direct) {
                    is Int -> direct
                    is Long -> direct.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
                    is Short -> direct.toInt()
                    is Byte -> direct.toInt()
                    is UInt -> direct.takeIf { it <= Int.MAX_VALUE.toUInt() }?.toInt()
                    else -> value.values.firstNotNullOfOrNull(::find)
                }
            }
            is List<*> -> value.firstNotNullOfOrNull(::find)
            else -> null
        }
        return find(this)
    }

    private fun putU24Le(target: ByteArray, offset: Int, value: Int) {
        target[offset] = value.toByte()
        target[offset + 1] = (value ushr 8).toByte()
        target[offset + 2] = (value ushr 16).toByte()
    }

    private fun putU32Le(target: ByteArray, offset: Int, value: Long) {
        repeat(4) { target[offset + it] = (value ushr (it * 8)).toByte() }
    }
}
