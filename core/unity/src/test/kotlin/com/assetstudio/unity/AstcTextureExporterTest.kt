package com.assetstudio.unity

import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AstcTextureExporterTest {
    @Test
    fun mapsUnityAstcTextureFormatsToBlockDimensions() {
        assertEquals(AstcTextureExporter.BlockSize(4, 4), AstcTextureExporter.blockSize(48))
        assertEquals(AstcTextureExporter.BlockSize(5, 5), AstcTextureExporter.blockSize(49))
        assertEquals(AstcTextureExporter.BlockSize(6, 6), AstcTextureExporter.blockSize(50))
        assertEquals(AstcTextureExporter.BlockSize(8, 8), AstcTextureExporter.blockSize(51))
        assertEquals(AstcTextureExporter.BlockSize(10, 10), AstcTextureExporter.blockSize(52))
        assertEquals(AstcTextureExporter.BlockSize(12, 12), AstcTextureExporter.blockSize(53))
        assertEquals(AstcTextureExporter.BlockSize(4, 4), AstcTextureExporter.blockSize(66))
        assertNull(AstcTextureExporter.blockSize(45))
    }

    @Test
    fun createsValidAstcContainerHeaderAndPreservesBlocks() {
        val blocks = ByteArray(16) { it.toByte() }
        val astc = assertNotNull(
            AstcTextureExporter.createAstcFile(
                width = 4,
                height = 4,
                blockSize = AstcTextureExporter.BlockSize(4, 4),
                compressedBlocks = blocks
            )
        )
        assertContentEquals(byteArrayOf(0x13, 0xAB.toByte(), 0xA1.toByte(), 0x5C), astc.copyOfRange(0, 4))
        assertContentEquals(byteArrayOf(4, 4, 1), astc.copyOfRange(4, 7))
        assertContentEquals(byteArrayOf(4, 0, 0, 4, 0, 0, 1, 0, 0), astc.copyOfRange(7, 16))
        assertContentEquals(blocks, astc.copyOfRange(16, astc.size))
    }

    @Test
    fun wrapsSelectedUnityMipLevelWithCorrectDimensionsAndOffset() {
        val payload = ByteArray(80) { (it and 0xff).toByte() }
        val astc = assertNotNull(
            AstcTextureExporter.createFromUnityTexture(
                mapOf(
                    "m_Width" to 8,
                    "m_Height" to 8,
                    "m_MipCount" to 2,
                    "m_TextureFormat" to 48
                ),
                payload,
                mipLevel = 1
            )
        )
        assertEquals(4, astc[7].toInt() and 0xff)
        assertEquals(4, astc[10].toInt() and 0xff)
        assertContentEquals(payload.copyOfRange(64, 80), astc.copyOfRange(16, 32))
    }

    @Test
    fun rejectsIncorrectAstcBlockPayloadLength() {
        assertNull(
            AstcTextureExporter.createAstcFile(
                width = 5,
                height = 5,
                blockSize = AstcTextureExporter.BlockSize(4, 4),
                compressedBlocks = ByteArray(16)
            )
        )
    }

    @Test
    fun exportsAllAstcMipLevelsIntoSeparateContainerFiles() {
        // 8x8, 4x4 blocks: mip sizes are 64, 16, 16, and 16 bytes.
        val payload = ByteArray(112) { (it and 0xff).toByte() }
        val zipBytes = assertNotNull(
            AstcTextureExporter.mipmapsToZip(
                mapOf(
                    "m_Width" to 8,
                    "m_Height" to 8,
                    "m_MipCount" to 4,
                    "m_TextureFormat" to 48
                ),
                payload
            )
        )
        val entries = ZipInputStream(zipBytes.inputStream()).use { zip ->
            buildList {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val bytes = zip.readBytes()
                    add(entry.name to bytes)
                }
            }
        }
        assertEquals(listOf("mip_0.astc", "mip_1.astc", "mip_2.astc", "mip_3.astc"), entries.map { it.first })
        assertEquals(8, entries[0].second[7].toInt() and 0xff)
        assertEquals(4, entries[1].second[7].toInt() and 0xff)
        assertEquals(2, entries[2].second[7].toInt() and 0xff)
        assertEquals(1, entries[3].second[7].toInt() and 0xff)
        assertTrue(entries.all { it.second.size >= 32 })
    }

    @Test
    fun rejectsTruncatedAstcMipPayload() {
        assertNull(
            AstcTextureExporter.mipmapsToZip(
                mapOf(
                    "m_Width" to 8,
                    "m_Height" to 8,
                    "m_MipCount" to 2,
                    "m_TextureFormat" to 48
                ),
                ByteArray(64)
            )
        )
    }
}
