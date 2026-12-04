package com.assetstudio.unity

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class SerializedObjectDecoderTest {
    @Test
    fun decodesTextAssetNameAndScriptUsingTypeTree() {
        val payload = ByteArrayOutputStream()
        payload.writeIntLe(4)
        payload.write("Demo".toByteArray(Charsets.UTF_8))
        payload.writeIntLe(5)
        payload.write("Hello".toByteArray(Charsets.UTF_8))
        while (payload.size() % 4 != 0) payload.write(0)

        val prefix = ByteArray(20)
        val fileBytes = prefix + payload.toByteArray()
        val header = SerializedFileHeader(
            metadataSize = 1,
            fileSize = fileBytes.size.toLong(),
            formatVersion = 19,
            dataOffset = 20,
            endian = "Little endian",
            unityVersion = "2019.4.0f1",
            targetPlatform = 13,
            typeTreeEnabled = true,
            headerSize = 20,
            metadataParsed = true
        )
        val tree = listOf(
            SerializedTypeTreeNode(0, "TextAsset", "Base", -1, 0, 0),
            SerializedTypeTreeNode(1, "string", "m_Name", -1, 0, 0x4000),
            SerializedTypeTreeNode(1, "TypelessData", "m_Script", -1, 1, 0x4000)
        )
        val type = SerializedTypeInfo(49, -1, "", tree)
        val obj = SerializedObjectInfo(100L, 0L, payload.size().toLong(), 0, 49)

        val preview = SerializedObjectDecoder.decodeTextAsset(
            ByteArrayInputStream(fileBytes), header, obj, type
        )

        assertEquals("Demo", preview?.name)
        assertEquals("Hello", preview?.text)
    }

    @Test
    fun extractsEncodedTexturePayloadFromTypeTreeTypelessData() {
        val image = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val payload = ByteArrayOutputStream()
        payload.writeIntLe(4)
        payload.write("Demo".toByteArray(Charsets.UTF_8))
        while (payload.size() % 4 != 0) payload.write(0)
        payload.writeIntLe(image.size)
        payload.write(image)
        val fileBytes = ByteArray(20) + payload.toByteArray()
        val header = SerializedFileHeader(
            metadataSize = 1, fileSize = fileBytes.size.toLong(), formatVersion = 19,
            dataOffset = 20, endian = "Little endian", unityVersion = "2021.3.0f1",
            targetPlatform = 13, typeTreeEnabled = true, headerSize = 20, metadataParsed = true
        )
        val tree = listOf(
            SerializedTypeTreeNode(0, "Texture2D", "Base", -1, 0, 0),
            SerializedTypeTreeNode(1, "string", "m_Name", -1, 0, 0x4000),
            SerializedTypeTreeNode(1, "TypelessData", "m_ImageData", -1, 1, 0x4000)
        )
        val type = SerializedTypeInfo(28, -1, "", tree)
        val obj = SerializedObjectInfo(100L, 0L, payload.size().toLong(), 0, 28)
        val (format, extracted) = SerializedObjectDecoder.extractMediaPayload(
            ByteArrayInputStream(fileBytes), header, obj, type
        )
        assertEquals("PNG", format)
        assertEquals(image.toList(), extracted.toList())
    }
    @Test
    fun extractsTexturePayloadFromByteArrayTypeTree() {
        val image = byteArrayOf(1, 2, 3, 4, 5)
        val payload = ByteArrayOutputStream()
        payload.writeIntLe(image.size)
        payload.write(image)
        val fileBytes = ByteArray(20) + payload.toByteArray()
        val header = SerializedFileHeader(
            metadataSize = 1, fileSize = fileBytes.size.toLong(), formatVersion = 19,
            dataOffset = 20, endian = "Little endian", unityVersion = "2021.3.0f1",
            targetPlatform = 13, typeTreeEnabled = true, headerSize = 20, metadataParsed = true
        )
        val tree = listOf(
            SerializedTypeTreeNode(0, "Texture2D", "Base", -1, 0, 0),
            SerializedTypeTreeNode(1, "Array", "m_ImageData", -1, 0, 0),
            SerializedTypeTreeNode(2, "int", "size", 4, 0, 0),
            SerializedTypeTreeNode(2, "UInt8", "data", 1, 1, 0)
        )
        val type = SerializedTypeInfo(28, -1, "", tree)
        val obj = SerializedObjectInfo(101L, 0L, payload.size().toLong(), 0, 28)
        val (_, extracted) = SerializedObjectDecoder.extractMediaPayload(
            ByteArrayInputStream(fileBytes), header, obj, type
        )
        assertEquals(image.toList(), extracted.toList())
    }
    @Test
    fun findsTexturePointerInsideSpriteRenderData() {
        val fields = mapOf(
            "m_RD" to mapOf(
                "texture" to mapOf("m_FileID" to 0, "m_PathID" to 987654321L)
            )
        )
        val pointer = SerializedObjectDecoder.findObjectPointer(fields, "texture")
        assertEquals(SerializedObjectPointer(0, 987654321L), pointer)
    }

    @Test
    fun findsTextureStreamDataPathOffsetAndSize() {
        val fields = mapOf(
            "m_StreamData" to mapOf(
                "offset" to 4096L,
                "size" to 8192L,
                "path" to "archive:/CAB-example/CAB-example.resS"
            )
        )
        assertEquals(
            SerializedStreamedResource(
                "archive:/CAB-example/CAB-example.resS",
                4096L,
                8192L
            ),
            SerializedObjectDecoder.findStreamedResource(fields)
        )
    }

    @Test
    fun rejectsInvalidStreamedResourceRanges() {
        assertEquals(
            null,
            SerializedObjectDecoder.findStreamedResource(
                mapOf("m_StreamData" to mapOf("offset" to -1L, "size" to 8L, "path" to "texture.resS"))
            )
        )
        assertEquals(
            null,
            SerializedObjectDecoder.findStreamedResource(
                mapOf("m_StreamData" to mapOf("offset" to 0L, "size" to 0L, "path" to "texture.resS"))
            )
        )
    }

    @Test
    fun reportsExternalTextureResourceWhenInlineImageDataIsEmpty() {
        val payload = ByteArrayOutputStream()
        payload.writeIntLe(0) // empty m_ImageData
        payload.writeLongLe(128L)
        payload.writeLongLe(4L)
        val path = "sharedassets0.assets.resS".toByteArray(Charsets.UTF_8)
        payload.writeIntLe(path.size)
        payload.write(path)
        val fileBytes = ByteArray(20) + payload.toByteArray()
        val header = SerializedFileHeader(
            metadataSize = 1, fileSize = fileBytes.size.toLong(), formatVersion = 19,
            dataOffset = 20, endian = "Little endian", unityVersion = "2021.3.0f1",
            targetPlatform = 13, typeTreeEnabled = true, headerSize = 20, metadataParsed = true
        )
        val tree = listOf(
            SerializedTypeTreeNode(0, "Texture2D", "Base", -1, 0, 0),
            SerializedTypeTreeNode(1, "TypelessData", "m_ImageData", -1, 0, 0),
            SerializedTypeTreeNode(1, "StreamingInfo", "m_StreamData", -1, 0, 0),
            SerializedTypeTreeNode(2, "UInt64", "offset", 8, 0, 0),
            SerializedTypeTreeNode(2, "UInt64", "size", 8, 0, 0),
            SerializedTypeTreeNode(2, "string", "path", -1, 0, 0)
        )
        val type = SerializedTypeInfo(28, -1, "", tree)
        val obj = SerializedObjectInfo(102L, 0L, payload.size().toLong(), 0, 28)

        val (format, bytes) = SerializedObjectDecoder.extractMediaPayload(
            ByteArrayInputStream(fileBytes), header, obj, type
        )

        assertEquals("Unity streamed resource", format)
        assertEquals(0, bytes.size)
        assertEquals(
            SerializedStreamedResource("sharedassets0.assets.resS", 128L, 4L),
            SerializedObjectDecoder.findStreamedResource(
                SerializedObjectDecoder.decodeObjectFields(
                    ByteArrayInputStream(fileBytes), header, obj, type
                ).fields
            )
        )
    }

    private fun ByteArrayOutputStream.writeIntLe(value: Int) {
        repeat(4) { write((value ushr (it * 8)) and 0xff) }
    }

    private fun ByteArrayOutputStream.writeLongLe(value: Long) {
        repeat(8) { write(((value ushr (it * 8)) and 0xff).toInt()) }
    }
}
