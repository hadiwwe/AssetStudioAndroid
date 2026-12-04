package com.assetstudio.unity

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SerializedFileReaderTest {
    @Test
    fun parsesModernLittleEndianObjectTableAndCopiesObjectBytes() {
        val metadata = ByteArrayOutputStream()
        metadata.write("2021.3.0f1".toByteArray(Charsets.UTF_8))
        metadata.write(0)
        metadata.writeIntLe(13) // target platform
        metadata.write(0) // TypeTree disabled
        metadata.writeIntLe(1) // type count
        metadata.writeIntLe(49) // TextAsset class ID
        metadata.write(0) // stripped
        metadata.writeShortLe(-1) // script type index
        metadata.write(ByteArray(16)) // type hash
        metadata.writeIntLe(1) // object count

        while ((20 + metadata.size()) % 4 != 0) metadata.write(0)
        metadata.writeLongLe(1234L) // path ID
        metadata.writeIntLe(0) // relative data offset
        metadata.writeIntLe(3) // object byte size
        metadata.writeIntLe(0) // type ID
        metadata.writeShortLe(-1) // script type index
        metadata.write(0) // stripped

        val dataOffset = 20 + metadata.size()
        val payload = byteArrayOf(10, 20, 30)
        val fileSize = dataOffset + payload.size
        val file = ByteArrayOutputStream()
        DataOutputStream(file).use { header ->
            header.writeInt(metadata.size())
            header.writeInt(fileSize)
            header.writeInt(17)
            header.writeInt(dataOffset)
            header.writeByte(0) // little endian metadata
            header.write(byteArrayOf(0, 0, 0))
            header.write(metadata.toByteArray())
            header.write(payload)
        }

        val parsed = SerializedFileReader.read(ByteArrayInputStream(file.toByteArray()))
        assertTrue(parsed.metadataParsed, parsed.warning ?: "metadata parse failed")
        assertEquals(1, parsed.objectCount)
        assertEquals(49, parsed.objects.single().classId)
        assertEquals(1234L, parsed.objects.single().pathId)

        val extracted = ByteArrayOutputStream()
        SerializedFileReader.copyObjectData(
            ByteArrayInputStream(file.toByteArray()),
            extracted,
            parsed,
            parsed.objects.single()
        )
        assertContentEquals(payload, extracted.toByteArray())
    }

    private fun ByteArrayOutputStream.writeShortLe(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }

    private fun ByteArrayOutputStream.writeIntLe(value: Int) {
        repeat(4) { write((value ushr (it * 8)) and 0xff) }
    }

    private fun ByteArrayOutputStream.writeLongLe(value: Long) {
        repeat(8) { write(((value ushr (it * 8)) and 0xff).toInt()) }
    }
}
