package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PackedVectorDecoderTest {
    @Test
    fun unpacksIntegersAcrossByteBoundaries() {
        // Three 3-bit values: 1, 2, 7 => 001 010 111 (least-significant bit first).
        val packed = byteArrayOf(0b11010001.toByte(), 0b00000011)
        assertEquals(listOf(1, 2, 7), PackedVectorDecoder.unpackInts(packed, 3, 3).toList())
    }

    @Test
    fun unpacksFloatsUsingStartAndRange() {
        // 2-bit values 0, 1, 2, 3.
        val values = PackedVectorDecoder.unpackFloats(
            byteArrayOf(0b11100100.toByte()), 4, 2, start = -1f, range = 2f
        )
        val expected = listOf(-1f, -1f + 2f / 3f, -1f + 4f / 3f, 1f)
        expected.zip(values.toList()).forEach { (want, actual) ->
            assertTrue(kotlin.math.abs(want - actual) < 0.00001f)
        }
    }

    @Test
    fun decodesIdentityQuaternion() {
        // flags=3 (omit W); X uses 9 bits, Y/Z use 10 bits, all at their zero midpoint.
        val bits = BitPacker()
        bits.write(3, 3)
        bits.write(256, 9)
        bits.write(512, 10)
        bits.write(512, 10)
        val q = PackedVectorDecoder.unpackQuaternions(bits.toByteArray(), 1).single()
        assertTrue(kotlin.math.abs(q[0]) < 0.01f)
        assertTrue(kotlin.math.abs(q[1]) < 0.01f)
        assertTrue(kotlin.math.abs(q[2]) < 0.01f)
        assertTrue(kotlin.math.abs(q[3] - 1f) < 0.01f)
    }

    @Test
    fun rejectsTruncatedAndOversizedVectors() {
        assertFailsWith<IllegalArgumentException> {
            PackedVectorDecoder.unpackInts(byteArrayOf(0), itemCount = 3, bitSize = 8)
        }
        assertFailsWith<IllegalArgumentException> {
            PackedVectorDecoder.unpackFloats(byteArrayOf(0), itemCount = 1, bitSize = 33, start = 0f, range = 1f)
        }
    }

    private class BitPacker {
        private val bits = ArrayList<Int>()
        fun write(value: Int, width: Int) {
            repeat(width) { bits += (value ushr it) and 1 }
        }
        fun toByteArray(): ByteArray {
            val out = ByteArray((bits.size + 7) / 8)
            bits.forEachIndexed { index, bit ->
                if (bit != 0) out[index / 8] = (out[index / 8].toInt() or (1 shl (index % 8))).toByte()
            }
            return out
        }
    }
}
