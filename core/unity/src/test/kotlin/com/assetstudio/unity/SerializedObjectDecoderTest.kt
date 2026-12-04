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

    private fun ByteArrayOutputStream.writeIntLe(value: Int) {
        repeat(4) { write((value ushr (it * 8)) and 0xff) }
    }
}
