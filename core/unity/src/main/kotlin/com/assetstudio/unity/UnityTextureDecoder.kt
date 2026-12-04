package com.assetstudio.unity

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * Decodes selected block-compressed Unity Texture2D payloads into a standalone PNG.
 * Supports DXT1 (10), DXT5 (12), ETC1 RGB (34), and the ETC1-compatible base modes of ETC2 RGB (45).
 */
object UnityTextureDecoder {
    private const val MAX_PIXELS = 16_000_000L

    fun decodeToPng(fields: Map<String, Any?>, payload: ByteArray): ByteArray? {
        val width = fields.intField("m_Width") ?: return null
        val height = fields.intField("m_Height") ?: return null
        val format = fields.intField("m_TextureFormat") ?: return null
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) return null
        val blockBytes = when (format) {
            10, 34, 45 -> 8  // DXT1 / BC1, ETC1 RGB, ETC2 RGB base modes
            12 -> 16     // DXT5 / BC3
            else -> return null
        }
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val required = blocksX.toLong() * blocksY * blockBytes
        if (required > payload.size || required > Int.MAX_VALUE) return null

        val rgba = ByteArray(width * height * 4)
        var offset = 0
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val colorsOffset = offset + if (format == 12) 8 else 0
                val colors = when (format) {
                    34, 45 -> runCatching { decodeEtc1Block(payload, offset) }.getOrNull() ?: return null
                    else -> decodeColorBlock(payload, colorsOffset, forceFourColors = format == 12)
                }
                val alphas = if (format == 12) decodeAlphaBlock(payload, offset) else null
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
                offset += blockBytes
            }
        }
        return encodePng(width, height, rgba)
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
