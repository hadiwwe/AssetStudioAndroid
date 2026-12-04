package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class UnityTextureDecoderTest {
    @Test
    fun decodesSolidRedDxt1BlockToPng() {
        val fields = mapOf(
            "m_Width" to 4,
            "m_Height" to 4,
            "m_TextureFormat" to 10
        )
        val dxt1RedBlock = byteArrayOf(
            0x00, 0xF8.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00
        )

        val png = assertNotNull(UnityTextureDecoder.decodeToPng(fields, dxt1RedBlock))

        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
        assertEquals(4, readInt(png, 16))
        assertEquals(4, readInt(png, 20))
    }

    @Test
    fun decodesDxt5BlockUsingOpaqueAlphaAndFourColorMode() {
        val fields = mapOf(
            "m_Width" to 4,
            "m_Height" to 4,
            "m_TextureFormat" to 12
        )
        val dxt5Block = byteArrayOf(
            0xFF.toByte(), 0x00,
            0, 0, 0, 0, 0, 0,
            0x00, 0x00, 0xF8.toByte(), 0x00,
            0, 0, 0, 0
        )

        val png = assertNotNull(UnityTextureDecoder.decodeToPng(fields, dxt5Block))

        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
    }

    @Test
    fun decodesEtc1IndividualModeBlock() {
        // Zeroed ETC1 block: two black sub-blocks, table 0 and selector 0 (+2).
        val pixels = UnityTextureDecoder.decodeEtc1Block(ByteArray(8), 0)

        assertEquals(16, pixels.size)
        assertEquals(listOf(2, 2, 2, 255), pixels[0].toList())
        assertEquals(listOf(2, 2, 2, 255), pixels[15].toList())
    }

    @Test
    fun convertsEtc1TexturePayloadToPng() {
        val png = assertNotNull(
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 34),
                ByteArray(8)
            )
        )
        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
        assertEquals(4, readInt(png, 16))
        assertEquals(4, readInt(png, 20))
    }

    @Test
    fun rejectsEtc2DifferentialOverflowInsteadOfTreatingItAsEtc1() {
        // Red base is 31 and positive delta is +1, an ETC2 overflow mode, not ETC1.
        val high = (31L shl 27) or (1L shl 24) or (1L shl 1)
        val block = byteArrayOf(
            (high ushr 24).toByte(), (high ushr 16).toByte(),
            (high ushr 8).toByte(), high.toByte(), 0, 0, 0, 0
        )
        assertEquals(
            null,
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 34),
                block
            )
        )
    }

    @Test
    fun decodesEtc2RgbBaseModeToPng() {
        // Non-overflow ETC2 RGB blocks share ETC1 individual/differential modes.
        val png = assertNotNull(
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 45),
                ByteArray(8)
            )
        )
        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
        assertEquals(4, readInt(png, 16))
        assertEquals(4, readInt(png, 20))
    }

    @Test
    fun decodesEtc2TMode() {
        val block = byteArrayOf(0xF9.toByte(), 0, 0, 2, 0, 0, 0, 0)
        val pixels = UnityTextureDecoder.decodeEtc2Block(block, 0)
        assertEquals(16, pixels.size)
        assertEquals(listOf(221, 0, 0, 255), pixels[0].toList())
    }

    @Test
    fun decodesEtc2HMode() {
        val block = byteArrayOf(0, 0xF9.toByte(), 0, 2, 0, 0, 0, 0)
        val pixels = UnityTextureDecoder.decodeEtc2Block(block, 0)
        assertEquals(16, pixels.size)
        assertEquals(255, pixels[0][3])
    }

    @Test
    fun decodesEtc2PlanarMode() {
        val block = byteArrayOf(0, 0, 0xF9.toByte(), 2, 0, 0, 0, 0)
        val pixels = UnityTextureDecoder.decodeEtc2Block(block, 0)
        assertEquals(16, pixels.size)
        assertEquals(255, pixels[0][3])
        assertEquals(255, pixels[15][3])
    }

    @Test
    fun convertsEtc2SpecialModesToPng() {
        val fields = mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 45)
        val blocks = listOf(
            byteArrayOf(0xF9.toByte(), 0, 0, 2, 0, 0, 0, 0), // T
            byteArrayOf(0, 0xF9.toByte(), 0, 2, 0, 0, 0, 0), // H
            byteArrayOf(0, 0, 0xF9.toByte(), 2, 0, 0, 0, 0)  // Planar
        )
        for (block in blocks) {
            val png = assertNotNull(UnityTextureDecoder.decodeToPng(fields, block))
            assertContentEquals(
                byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
                png.copyOfRange(0, 8)
            )
            assertEquals(4, readInt(png, 16))
            assertEquals(4, readInt(png, 20))
        }
    }

    @Test
    fun decodesEtc2Rgba8AlphaBlockWithEacModifiers() {
        // Base alpha 128, multiplier 2, table 0, selector 0 => 128 + (-3 * 2).
        val block = byteArrayOf(128.toByte(), 0x20, 0, 0, 0, 0, 0, 0)
        val alpha = UnityTextureDecoder.decodeEacAlphaBlock(block, 0)
        assertEquals(16, alpha.size)
        assertEquals(122, alpha[0])
        assertEquals(122, alpha[15])
    }

    @Test
    fun zeroEtc2Rgba8AlphaMultiplierKeepsBaseValue() {
        // With multiplier zero, RGBA8 alpha is the base codeword unchanged.
        val block = byteArrayOf(173.toByte(), 0x0f, 0, 0, 0, 0, 0, 0)
        val alpha = UnityTextureDecoder.decodeEacAlphaBlock(block, 0)
        assertEquals(List(16) { 173 }, alpha.toList())
    }

    @Test
    fun decodesEtc2Rgb8A1DifferentialTransparentSelector() {
        // Non-opaque differential block: selector 2 is transparent.
        val block = ByteArray(8)
        block[5] = 1 // MSB for texel (0, 0), selecting index 2.
        val pixels = UnityTextureDecoder.decodeEtc2PunchthroughBlock(block, 0)
        assertEquals(listOf(0, 0, 0, 0), pixels[0].toList())
        assertEquals(listOf(0, 0, 0, 255), pixels[1].toList())
    }

    @Test
    fun decodesEtc2Rgb8A1OpaqueDifferentialBlock() {
        val block = ByteArray(8)
        block[3] = 2 // Opaque bit; differential mode with selector zero.
        val pixels = UnityTextureDecoder.decodeEtc2PunchthroughBlock(block, 0)
        assertEquals(listOf(0, 0, 0, 255), pixels[0].toList())

        // Opaque RGB8A1 selector 01 uses the large positive modifier (+8
        // for table zero), not the standard ETC1 selector-zero modifier.
        val positiveSelector = ByteArray(8)
        positiveSelector[3] = 2 // opaque bit
        positiveSelector[7] = 1 // LSB for texel (0, 0): selector 01
        val positivePixels = UnityTextureDecoder.decodeEtc2PunchthroughBlock(positiveSelector, 0)
        assertEquals(listOf(8, 8, 8, 255), positivePixels[0].toList())
    }

    @Test
    fun appliesPunchthroughAlphaToEtc2TModeButNotPlanarMode() {
        val tBlock = byteArrayOf(0xF9.toByte(), 0, 0, 0, 0, 1, 0, 0)
        val tPixels = UnityTextureDecoder.decodeEtc2PunchthroughBlock(tBlock, 0)
        assertEquals(0, tPixels[0][3])
        assertEquals(255, tPixels[1][3])

        val planarBlock = byteArrayOf(0, 0, 0xF9.toByte(), 0, 0, 0, 0, 0)
        val planarPixels = UnityTextureDecoder.decodeEtc2PunchthroughBlock(planarBlock, 0)
        assertEquals(255, planarPixels[0][3])
        assertEquals(255, planarPixels[15][3])
    }

    @Test
    fun convertsEtc2Rgb8A1TexturePayloadToPng() {
        val payload = ByteArray(8)
        payload[5] = 1
        val png = assertNotNull(
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 46),
                payload
            )
        )
        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
        assertEquals(4, readInt(png, 16))
        assertEquals(4, readInt(png, 20))
    }

    @Test
    fun convertsEtc2Rgba8TexturePayloadToPng() {
        val payload = ByteArray(16)
        payload[0] = 128.toByte()
        payload[1] = 0x20
        val png = assertNotNull(
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 47),
                payload
            )
        )
        assertContentEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.copyOfRange(0, 8)
        )
        assertEquals(4, readInt(png, 16))
        assertEquals(4, readInt(png, 20))
    }

    @Test
    fun decodesRequestedMipLevelFromFollowingCompressedPayloadOffset() {
        // 8x8 ETC1: mip 0 = four 4x4 blocks (32 bytes), then 4x4, 2x2, 1x1.
        val payload = ByteArray(56)
        val fields = mapOf(
            "m_Width" to 8,
            "m_Height" to 8,
            "m_MipCount" to 4,
            "m_TextureFormat" to 34
        )
        val mip1 = assertNotNull(UnityTextureDecoder.decodeToPng(fields, payload, mipLevel = 1))
        val mip2 = assertNotNull(UnityTextureDecoder.decodeToPng(fields, payload, mipLevel = 2))
        val mip3 = assertNotNull(UnityTextureDecoder.decodeToPng(fields, payload, mipLevel = 3))
        assertEquals(4, readInt(mip1, 16))
        assertEquals(4, readInt(mip1, 20))
        assertEquals(2, readInt(mip2, 16))
        assertEquals(2, readInt(mip2, 20))
        assertEquals(1, readInt(mip3, 16))
        assertEquals(1, readInt(mip3, 20))
    }

    @Test
    fun rejectsMipLevelOutsideAdvertisedMipCount() {
        val fields = mapOf(
            "m_Width" to 4,
            "m_Height" to 4,
            "m_MipCount" to 1,
            "m_TextureFormat" to 34
        )
        assertEquals(null, UnityTextureDecoder.decodeToPng(fields, ByteArray(16), mipLevel = 1))
    }

    @Test
    fun exportsAllMipLevelsAsPngFilesInZip() {
        val fields = mapOf(
            "m_Width" to 8,
            "m_Height" to 8,
            "m_MipCount" to 4,
            "m_TextureFormat" to 34
        )
        val archive = assertNotNull(UnityTextureDecoder.decodeMipmapsToZip(fields, ByteArray(56)))
        val names = java.util.zip.ZipInputStream(archive.inputStream()).use { zip ->
            buildList {
                while (true) add(zip.nextEntry?.name ?: break)
            }
        }
        assertEquals(listOf("mip_0.png", "mip_1.png", "mip_2.png", "mip_3.png"), names)
    }

    @Test
    fun rejectsTexturesAboveMobilePixelLimitBeforeAllocating() {
        assertEquals(
            null,
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4096, "m_Height" to 4096, "m_TextureFormat" to 34),
                ByteArray(8)
            )
        )
    }

    @Test
    fun rejectsUnsupportedFormatsAndTruncatedBlocks() {
        assertEquals(
            null,
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 48),
                ByteArray(16)
            )
        )
        assertEquals(
            null,
            UnityTextureDecoder.decodeToPng(
                mapOf("m_Width" to 4, "m_Height" to 4, "m_TextureFormat" to 10),
                ByteArray(7)
            )
        )
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)
}
