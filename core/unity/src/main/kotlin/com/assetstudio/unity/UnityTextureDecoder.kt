package com.assetstudio.unity

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * Decodes selected block-compressed Unity Texture2D payloads into a standalone PNG.
 * Supports DXT1 (10), DXT5 (12), ETC1 RGB (34), ETC2 RGB (45), ETC2 RGB8A1 (46), and ETC2 RGBA8 (47).
 */
object UnityTextureDecoder {
    private const val MAX_PIXELS = 16_000_000L
    private const val MAX_MIP_LEVELS = 16
    private const val MAX_TOTAL_MIP_PIXELS = 20_000_000L

    /**
     * Decodes one mip level. Unity stores compressed mip levels consecutively,
     * largest first. The requested level is selected by skipping the exact
     * block footprint of each preceding level.
     */
    fun decodeToPng(
        fields: Map<String, Any?>,
        payload: ByteArray,
        mipLevel: Int = 0
    ): ByteArray? {
        val baseWidth = fields.intField("m_Width") ?: return null
        val baseHeight = fields.intField("m_Height") ?: return null
        val format = fields.intField("m_TextureFormat") ?: return null
        val mipCount = fields.intField("m_MipCount")?.coerceIn(1, MAX_MIP_LEVELS) ?: 1
        if (mipLevel !in 0 until mipCount || baseWidth <= 0 || baseHeight <= 0) return null
        val blockBytes = when (format) {
            10, 34, 45, 46 -> 8  // DXT1 / BC1, ETC1 RGB, ETC2 RGB / RGB8A1
            12, 47 -> 16     // DXT5 / BC3
            else -> return null
        }
        var offset = 0L
        var width = baseWidth
        var height = baseHeight
        for (level in 0 until mipLevel) {
            val levelBlocksX = (width.toLong() + 3L) / 4L
            val levelBlocksY = (height.toLong() + 3L) / 4L
            offset += levelBlocksX * levelBlocksY * blockBytes
            if (offset > payload.size) return null
            width = (width shr 1).coerceAtLeast(1)
            height = (height shr 1).coerceAtLeast(1)
        }
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) return null
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val required = blocksX.toLong() * blocksY * blockBytes
        if (offset + required > payload.size || offset > Int.MAX_VALUE) return null

        val rgba = ByteArray(width * height * 4)
        var blockOffset = offset.toInt()
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val colorsOffset = blockOffset + if (format == 12 || format == 47) 8 else 0
                val colors = when (format) {
                    34 -> runCatching { decodeEtc1Block(payload, blockOffset) }.getOrNull() ?: return null
                    45 -> runCatching { decodeEtc2Block(payload, blockOffset) }.getOrNull() ?: return null
                    46 -> runCatching { decodeEtc2PunchthroughBlock(payload, blockOffset) }.getOrNull() ?: return null
                    47 -> runCatching { decodeEtc2Block(payload, colorsOffset) }.getOrNull() ?: return null
                    else -> decodeColorBlock(payload, colorsOffset, forceFourColors = format == 12)
                }
                val alphas = when (format) {
                    12 -> decodeAlphaBlock(payload, blockOffset)
                    47 -> runCatching { decodeEacAlphaBlock(payload, blockOffset) }.getOrNull() ?: return null
                    else -> null
                }
                for (py in 0 until 4) {
                    for (px in 0 until 4) {
                        val x = bx * 4 + px
                        val y = by * 4 + py
                        if (x >= width || y >= height) continue
                        val pixel = py * 4 + px
                        val target = (y * width + x) * 4
                        val color = colors[pixel]
                        rgba[target] = color[0].toByte()
                        rgba[target + 1] = color[1].toByte()
                        rgba[target + 2] = color[2].toByte()
                        rgba[target + 3] = (alphas?.get(pixel) ?: color[3]).toByte()
                    }
                }
                blockOffset += blockBytes
            }
        }
        return encodePng(width, height, rgba)
    }

    /** Number of mip levels advertised by the Texture2D TypeTree. */
    fun mipmapCount(fields: Map<String, Any?>): Int =
        (fields.intField("m_MipCount") ?: 1).coerceIn(1, MAX_MIP_LEVELS)

    /**
     * Decodes all stored mip levels into a ZIP containing one PNG per level.
     * This is intentionally limited to formats handled by the software decoder.
     */
    fun decodeMipmapsToZip(fields: Map<String, Any?>, payload: ByteArray): ByteArray? {
        val count = mipmapCount(fields)
        if (count <= 1) return null
        val width = fields.intField("m_Width") ?: return null
        val height = fields.intField("m_Height") ?: return null
        var w = width
        var h = height
        var totalPixels = 0L
        repeat(count) {
            totalPixels += w.toLong() * h
            if (totalPixels > MAX_TOTAL_MIP_PIXELS) return null
            w = (w shr 1).coerceAtLeast(1)
            h = (h shr 1).coerceAtLeast(1)
        }
        val output = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(output).use { zip ->
            repeat(count) { level ->
                val png = decodeToPng(fields, payload, level) ?: return null
                zip.putNextEntry(java.util.zip.ZipEntry("mip_$level.png"))
                zip.write(png)
                zip.closeEntry()
                if (output.size() > 128 * 1024 * 1024) return null
            }
        }
        return output.toByteArray()
    }

    /**
     * ETC1 stores a 4x4 RGB block as two big-endian 32-bit words.
     * The differential overflow modes belong to ETC2 and are intentionally not guessed here.
     */
    internal fun decodeEtc1Block(data: ByteArray, offset: Int): Array<IntArray> {
        require(offset >= 0 && offset + 8 <= data.size) { "Truncated ETC1 block" }
        val high = u32be(data, offset)
        val low = u32be(data, offset + 4)
        val differential = ((high ushr 1) and 1L) != 0L
        val flip = (high and 1L) != 0L

        val bases = Array(2) { IntArray(3) }
        if (differential) {
            val r1 = ((high ushr 27) and 31).toInt()
            val g1 = ((high ushr 19) and 31).toInt()
            val b1 = ((high ushr 11) and 31).toInt()
            val r2 = r1 + sign3(((high ushr 24) and 7).toInt())
            val g2 = g1 + sign3(((high ushr 16) and 7).toInt())
            val b2 = b1 + sign3(((high ushr 8) and 7).toInt())
            require(r2 in 0..31 && g2 in 0..31 && b2 in 0..31) {
                "ETC2 differential mode is not valid ETC1"
            }
            bases[0][0] = expand5(r1); bases[0][1] = expand5(g1); bases[0][2] = expand5(b1)
            bases[1][0] = expand5(r2); bases[1][1] = expand5(g2); bases[1][2] = expand5(b2)
        } else {
            val r1 = ((high ushr 28) and 15).toInt()
            val r2 = ((high ushr 24) and 15).toInt()
            val g1 = ((high ushr 20) and 15).toInt()
            val g2 = ((high ushr 16) and 15).toInt()
            val b1 = ((high ushr 12) and 15).toInt()
            val b2 = ((high ushr 8) and 15).toInt()
            bases[0][0] = r1 * 17; bases[0][1] = g1 * 17; bases[0][2] = b1 * 17
            bases[1][0] = r2 * 17; bases[1][1] = g2 * 17; bases[1][2] = b2 * 17
        }

        val tables = intArrayOf(
            2, 8, -2, -8,
            5, 17, -5, -17,
            9, 29, -9, -29,
            13, 42, -13, -42,
            18, 60, -18, -60,
            24, 80, -24, -80,
            33, 106, -33, -106,
            47, 183, -47, -183
        )
        val table0 = ((high ushr 5) and 7).toInt()
        val table1 = ((high ushr 2) and 7).toInt()
        return Array(16) { pixel ->
            val x = pixel % 4
            val y = pixel / 4
            val sub = if (flip) if (y < 2) 0 else 1 else if (x < 2) 0 else 1
            val bitIndex = x * 4 + y
            val msb = ((low ushr (bitIndex + 16)) and 1L).toInt()
            val lsb = ((low ushr bitIndex) and 1L).toInt()
            val selector = (msb shl 1) or lsb
            val modifier = tables[(if (sub == 0) table0 else table1) * 4 + selector]
            intArrayOf(
                (bases[sub][0] + modifier).coerceIn(0, 255),
                (bases[sub][1] + modifier).coerceIn(0, 255),
                (bases[sub][2] + modifier).coerceIn(0, 255),
                255
            )
        }
    }

    /**
     * ETC2 RGB decoder. Mode selection follows the ETC2 overflow rules:
     * red overflow = T, green overflow = H, blue overflow = planar.
     * Non-overflow differential and individual modes reuse ETC1 decoding.
     */
    internal fun decodeEtc2Block(data: ByteArray, offset: Int): Array<IntArray> {
        require(offset >= 0 && offset + 8 <= data.size) { "Truncated ETC2 block" }
        val b0 = u8(data, offset)
        val b1 = u8(data, offset + 1)
        val b2 = u8(data, offset + 2)
        val b3 = u8(data, offset + 3)
        val high = u32be(data, offset)
        val differential = ((high ushr 1) and 1L) != 0L
        if (!differential) return decodeEtc1Block(data, offset)

        val r = ((b0 ushr 3) and 31)
        val dr = sign3(b0 and 7)
        val g = ((b1 ushr 3) and 31)
        val dg = sign3(b1 and 7)
        val b = ((b2 ushr 3) and 31)
        val db = sign3(b2 and 7)
        return when {
            r + dr !in 0..31 -> decodeEtc2T(data, offset)
            g + dg !in 0..31 -> decodeEtc2H(data, offset)
            b + db !in 0..31 -> decodeEtc2Planar(data, offset)
            else -> decodeEtc1Block(data, offset)
        }
    }

    /**
     * ETC2 RGB8A1 (Unity TextureFormat 46). The differential bit is the opaque
     * bit: mode selection still behaves as differential even when it is clear.
     * In non-opaque blocks selector 2 is transparent in differential, T and H
     * modes; planar mode remains fully opaque.
     */
    internal fun decodeEtc2PunchthroughBlock(data: ByteArray, offset: Int): Array<IntArray> {
        require(offset >= 0 && offset + 8 <= data.size) { "Truncated ETC2 RGB8A1 block" }
        val high = u32be(data, offset)
        val opaque = ((high ushr 1) and 1L) != 0L
        val b0 = u8(data, offset)
        val b1 = u8(data, offset + 1)
        val b2 = u8(data, offset + 2)
        val r = (b0 ushr 3) and 31
        val g = (b1 ushr 3) and 31
        val b = (b2 ushr 3) and 31
        val dr = sign3(b0 and 7)
        val dg = sign3(b1 and 7)
        val db = sign3(b2 and 7)
        val mode = when {
            r + dr !in 0..31 -> 1 // T
            g + dg !in 0..31 -> 2 // H
            b + db !in 0..31 -> 3 // planar
            else -> 0 // differential
        }
        if (mode == 3) return decodeEtc2Planar(data, offset)
        if (mode == 0 && opaque) return decodeEtc1Block(data, offset)

        val pixels = when (mode) {
            1 -> decodeEtc2T(data, offset)
            2 -> decodeEtc2H(data, offset)
            else -> decodeEtc2DifferentialPunchthrough(data, offset, opaque)
        }
        if (!opaque) {
            for (pixel in 0 until 16) {
                val x = pixel % 4
                val y = pixel / 4
                val bitIndex = x * 4 + y
                val msbByte = u8(data, offset + if (bitIndex < 8) 5 else 4)
                val lsbByte = u8(data, offset + if (bitIndex < 8) 7 else 6)
                val bit = bitIndex and 7
                val selector = (((msbByte ushr bit) and 1) shl 1) or
                    ((lsbByte ushr bit) and 1)
                if (selector == 2) pixels[pixel] = intArrayOf(0, 0, 0, 0)
                else pixels[pixel][3] = 255
            }
        }
        return pixels
    }

    private fun decodeEtc2DifferentialPunchthrough(
        data: ByteArray,
        offset: Int,
        opaque: Boolean
    ): Array<IntArray> {
        val high = u32be(data, offset)
        val low = u32be(data, offset + 4)
        val r1 = ((high ushr 27) and 31).toInt()
        val g1 = ((high ushr 19) and 31).toInt()
        val b1 = ((high ushr 11) and 31).toInt()
        val r2 = r1 + sign3(((high ushr 24) and 7).toInt())
        val g2 = g1 + sign3(((high ushr 16) and 7).toInt())
        val b2 = b1 + sign3(((high ushr 8) and 7).toInt())
        require(r2 in 0..31 && g2 in 0..31 && b2 in 0..31) {
            "Invalid ETC2 RGB8A1 differential block"
        }
        val bases = arrayOf(
            intArrayOf(expand5(r1), expand5(g1), expand5(b1)),
            intArrayOf(expand5(r2), expand5(g2), expand5(b2))
        )
        // RGB8A1 uses the punch-through modifier mapping in both opaque
        // and non-opaque differential blocks; it does not use ETC1's four
        // signed modifier table. Selector 2 is transparent only when !opaque.
        val punchthroughModifiers = intArrayOf(8, 17, 29, 42, 60, 80, 106, 183)
        val table0 = ((high ushr 5) and 7).toInt()
        val table1 = ((high ushr 2) and 7).toInt()
        val flip = (high and 1L) != 0L
        return Array(16) { pixel ->
            val x = pixel % 4
            val y = pixel / 4
            val sub = if (flip) if (y < 2) 0 else 1 else if (x < 2) 0 else 1
            val bitIndex = x * 4 + y
            val selector = ((((low ushr (bitIndex + 16)) and 1L) shl 1) or
                ((low ushr bitIndex) and 1L)).toInt()
            val modifier = when (selector) {
                1 -> punchthroughModifiers[if (sub == 0) table0 else table1]
                3 -> -punchthroughModifiers[if (sub == 0) table0 else table1]
                else -> 0
            }
            intArrayOf(
                (bases[sub][0] + modifier).coerceIn(0, 255),
                (bases[sub][1] + modifier).coerceIn(0, 255),
                (bases[sub][2] + modifier).coerceIn(0, 255),
                255
            )
        }
    }

    private fun decodeEtc2T(data: ByteArray, offset: Int): Array<IntArray> {
        val b0 = u8(data, offset)
        val b1 = u8(data, offset + 1)
        val b2 = u8(data, offset + 2)
        val b3 = u8(data, offset + 3)
        val c1 = intArrayOf(
            (((b0 ushr 3) and 3) shl 2) or (b0 and 3),
            b1 ushr 4,
            b1 and 15
        )
        val c2 = intArrayOf(b2 ushr 4, b2 and 15, b3 ushr 4)
        for (i in 0..2) { c1[i] = c1[i] * 17; c2[i] = c2[i] * 17 }
        val distance = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)[(((b3 ushr 2) and 3) shl 1) or (b3 and 1)]
        val palette = arrayOf(
            c1,
            IntArray(3) { (c2[it] + distance).coerceIn(0, 255) },
            c2,
            IntArray(3) { (c2[it] - distance).coerceIn(0, 255) }
        )
        return etc2IndexedPixels(data, offset, palette)
    }

    private fun decodeEtc2H(data: ByteArray, offset: Int): Array<IntArray> {
        val b0 = u8(data, offset)
        val b1 = u8(data, offset + 1)
        val b2 = u8(data, offset + 2)
        val b3 = u8(data, offset + 3)
        val c1 = intArrayOf(
            (b0 ushr 3) and 15,
            (((b0 and 7) shl 1) or ((b1 ushr 4) and 1)),
            (((b1 ushr 3) and 1) shl 3) or ((b1 and 3) shl 1) or (b2 ushr 7)
        )
        val c2 = intArrayOf(
            (b2 ushr 3) and 15,
            (((b2 and 7) shl 1) or (b3 ushr 7)),
            (b3 ushr 3) and 15
        )
        for (i in 0..2) { c1[i] = c1[i] * 17; c2[i] = c2[i] * 17 }
        val packed1 = (c1[0] shl 16) or (c1[1] shl 8) or c1[2]
        val packed2 = (c2[0] shl 16) or (c2[1] shl 8) or c2[2]
        val distanceIndex = (((b3 ushr 2) and 1) shl 2) or
            ((b3 and 1) shl 1) or (if (packed1 >= packed2) 1 else 0)
        val distance = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)[distanceIndex]
        val palette = arrayOf(
            IntArray(3) { (c1[it] + distance).coerceIn(0, 255) },
            IntArray(3) { (c1[it] - distance).coerceIn(0, 255) },
            IntArray(3) { (c2[it] + distance).coerceIn(0, 255) },
            IntArray(3) { (c2[it] - distance).coerceIn(0, 255) }
        )
        return etc2IndexedPixels(data, offset, palette)
    }

    private fun decodeEtc2Planar(data: ByteArray, offset: Int): Array<IntArray> {
        val b0 = u8(data, offset)
        val b1 = u8(data, offset + 1)
        val b2 = u8(data, offset + 2)
        val b3 = u8(data, offset + 3)
        val b4 = u8(data, offset + 4)
        val b5 = u8(data, offset + 5)
        val b6 = u8(data, offset + 6)
        val b7 = u8(data, offset + 7)
        val origin = intArrayOf(
            expand6((b0 ushr 1) and 63),
            expand7(((b0 and 1) shl 6) or ((b1 ushr 1) and 63)),
            expand6(((b1 and 1) shl 5) or (((b2 ushr 3) and 3) shl 3) or
                ((b2 and 3) shl 1) or (b3 ushr 7))
        )
        val horizontal = intArrayOf(
            expand6((((b3 ushr 2) and 31) shl 1) or (b3 and 1)),
            expand7((b4 ushr 1) and 127),
            expand6(((b4 and 1) shl 5) or ((b5 ushr 3) and 31))
        )
        val vertical = intArrayOf(
            expand6(((b5 and 7) shl 3) or (b6 ushr 5)),
            expand7(((b6 and 31) shl 2) or (b7 ushr 6)),
            expand6(b7 and 63)
        )
        return Array(16) { pixel ->
            val x = pixel % 4
            val y = pixel / 4
            IntArray(4) { channel ->
                if (channel == 3) 255
                else ((x * (horizontal[channel] - origin[channel]) +
                    y * (vertical[channel] - origin[channel]) +
                    4 * origin[channel] + 2) shr 2).coerceIn(0, 255)
            }
        }
    }

    private fun etc2IndexedPixels(
        data: ByteArray,
        offset: Int,
        palette: Array<IntArray>
    ): Array<IntArray> {
        val msb0 = u8(data, offset + 5)
        val msb1 = u8(data, offset + 4)
        val lsb0 = u8(data, offset + 7)
        val lsb1 = u8(data, offset + 6)
        return Array(16) { pixel ->
            val x = pixel % 4
            val y = pixel / 4
            val bitIndex = x * 4 + y
            val byteIndex = if (bitIndex < 8) 0 else 1
            val bit = bitIndex and 7
            val msb = ((if (byteIndex == 0) msb0 else msb1) ushr bit) and 1
            val lsb = ((if (byteIndex == 0) lsb0 else lsb1) ushr bit) and 1
            val color = palette[(msb shl 1) or lsb]
            intArrayOf(color[0], color[1], color[2], 255)
        }
    }

    private fun expand6(value: Int): Int = (value shl 2) or (value ushr 4)
    private fun expand7(value: Int): Int = (value shl 1) or (value ushr 6)

    private fun sign3(value: Int): Int = if ((value and 4) != 0) value - 8 else value
    private fun expand5(value: Int): Int = (value shl 3) or (value ushr 2)
    private fun u32be(data: ByteArray, offset: Int): Long =
        (u8(data, offset).toLong() shl 24) or (u8(data, offset + 1).toLong() shl 16) or
            (u8(data, offset + 2).toLong() shl 8) or u8(data, offset + 3).toLong()

    private fun decodeColorBlock(data: ByteArray, offset: Int, forceFourColors: Boolean): Array<IntArray> {
        val c0 = u16(data, offset)
        val c1 = u16(data, offset + 2)
        val palette = Array(4) { IntArray(4) }
        rgb565(c0).copyInto(palette[0])
        rgb565(c1).copyInto(palette[1])
        if (c0 > c1 || forceFourColors) {
            for (channel in 0..2) {
                palette[2][channel] = (2 * palette[0][channel] + palette[1][channel]) / 3
                palette[3][channel] = (palette[0][channel] + 2 * palette[1][channel]) / 3
            }
            palette[2][3] = 255
            palette[3][3] = 255
        } else {
            for (channel in 0..2) palette[2][channel] = (palette[0][channel] + palette[1][channel]) / 2
            palette[2][3] = 255
            palette[3][0] = 0; palette[3][1] = 0; palette[3][2] = 0; palette[3][3] = 0
        }
        palette[0][3] = 255
        palette[1][3] = 255
        val indices = u32(data, offset + 4)
        return Array(16) { pixel ->
            val index = ((indices ushr (pixel * 2)) and 3L).toInt()
            palette[index].copyOf()
        }
    }

    /**
     * Decodes the 8-bit alpha block used by ETC2 RGBA8 (TextureFormat 47).
     * Selector order is x * 4 + y, with the first selector in bits 47..45.
     * Unlike EAC R11, a zero multiplier produces the unmodified base alpha.
     */
    internal fun decodeEacAlphaBlock(data: ByteArray, offset: Int): IntArray {
        require(offset >= 0 && offset + 8 <= data.size) { "Truncated EAC alpha block" }
        val base = u8(data, offset)
        val tableMultiplier = u8(data, offset + 1)
        val tableIndex = tableMultiplier and 0x0f
        val multiplier = tableMultiplier ushr 4
        val table = EAC_MODIFIERS[tableIndex]
        var selectors = 0L
        for (i in 0 until 6) {
            selectors = (selectors shl 8) or u8(data, offset + 2 + i).toLong()
        }
        return IntArray(16) { pixel ->
            val x = pixel % 4
            val y = pixel / 4
            val selectorIndex = x * 4 + y
            val shift = 45 - selectorIndex * 3
            val selector = ((selectors ushr shift) and 7L).toInt()
            (base + table[selector] * multiplier).coerceIn(0, 255)
        }
    }

    private val EAC_MODIFIERS = arrayOf(
        intArrayOf(-3, -6, -9, -15, 2, 5, 8, 14),
        intArrayOf(-3, -7, -10, -13, 2, 6, 9, 12),
        intArrayOf(-2, -5, -8, -13, 1, 4, 7, 12),
        intArrayOf(-2, -4, -6, -13, 1, 3, 5, 12),
        intArrayOf(-3, -6, -8, -12, 2, 5, 7, 11),
        intArrayOf(-3, -7, -9, -11, 2, 6, 8, 10),
        intArrayOf(-4, -7, -8, -11, 3, 6, 7, 10),
        intArrayOf(-3, -5, -8, -11, 2, 4, 7, 10),
        intArrayOf(-2, -6, -8, -10, 1, 5, 7, 9),
        intArrayOf(-2, -5, -8, -10, 1, 4, 7, 9),
        intArrayOf(-2, -4, -8, -10, 1, 3, 7, 9),
        intArrayOf(-2, -5, -7, -10, 1, 4, 6, 9),
        intArrayOf(-3, -4, -7, -10, 2, 3, 6, 9),
        intArrayOf(-1, -2, -3, -10, 0, 1, 2, 9),
        intArrayOf(-4, -6, -8, -9, 3, 5, 7, 8),
        intArrayOf(-3, -5, -7, -9, 2, 4, 6, 8)
    )

    private fun decodeAlphaBlock(data: ByteArray, offset: Int): IntArray {
        val a0 = u8(data, offset)
        val a1 = u8(data, offset + 1)
        val table = IntArray(8)
        table[0] = a0
        table[1] = a1
        if (a0 > a1) {
            for (i in 1..6) table[i + 1] = ((7 - i) * a0 + i * a1) / 7
        } else {
            for (i in 1..4) table[i + 1] = ((5 - i) * a0 + i * a1) / 5
            table[6] = 0
            table[7] = 255
        }
        var bits = 0L
        for (i in 0 until 6) bits = bits or (u8(data, offset + 2 + i).toLong() shl (8 * i))
        return IntArray(16) { pixel -> table[((bits ushr (pixel * 3)) and 7L).toInt()] }
    }

    private fun rgb565(value: Int): IntArray {
        val r = (value ushr 11) and 31
        val g = (value ushr 5) and 63
        val b = value and 31
        return intArrayOf((r * 255 + 15) / 31, (g * 255 + 31) / 63, (b * 255 + 15) / 31, 255)
    }

    private fun encodePng(width: Int, height: Int, rgba: ByteArray): ByteArray {
        // Feed scanlines directly to the deflater. Building a second full-size raw
        // image buffer can nearly double peak memory on large mobile textures.
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { deflater ->
            val rowBytes = width * 4
            for (y in 0 until height) {
                deflater.write(0) // PNG filter: None
                deflater.write(rgba, y * rowBytes, rowBytes)
            }
        }
        val png = ByteArrayOutputStream()
        png.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream(13)
        ihdr.write(intBytes(width)); ihdr.write(intBytes(height))
        ihdr.write(byteArrayOf(8, 6, 0, 0, 0))
        writeChunk(png, "IHDR", ihdr.toByteArray())
        writeChunk(png, "IDAT", compressed.toByteArray())
        writeChunk(png, "IEND", ByteArray(0))
        return png.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        out.write(intBytes(data.size))
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(intBytes(crc.value.toInt()))
    }

    private fun intBytes(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte()
    )

    private fun u8(data: ByteArray, offset: Int) = data[offset].toInt() and 0xff
    private fun u16(data: ByteArray, offset: Int): Int = u8(data, offset) or (u8(data, offset + 1) shl 8)
    private fun u32(data: ByteArray, offset: Int): Long =
        u8(data, offset).toLong() or (u8(data, offset + 1).toLong() shl 8) or
            (u8(data, offset + 2).toLong() shl 16) or (u8(data, offset + 3).toLong() shl 24)

    private fun Map<String, Any?>.intField(name: String): Int? {
        fun find(value: Any?): Int? = when (value) {
            is Map<*, *> -> {
                val direct = value[name]
                when (direct) {
                    is Int -> direct
                    is Long -> direct.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
                    else -> value.values.firstNotNullOfOrNull(::find)
                }
            }
            is List<*> -> value.firstNotNullOfOrNull(::find)
            else -> null
        }
        return find(this)
    }
}
