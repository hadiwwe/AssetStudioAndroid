package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AnimationClipStreamDecoderTest {
    @Test
    fun decodesStreamedFramesAndReconstructsIncomingSlope() {
        val bytes = ByteBuffer.allocate(4 * 3 + 4 * (8 + 20) * 3).order(ByteOrder.LITTLE_ENDIAN)
        // Each frame has one curve key. Frame zero is the leading tangent sentinel,
        // frame two gets an incoming tangent from frame one, and final frame is sentinel.
        listOf(
            0f to listOf(1f, 0f, 0f, 0f),
            0.5f to listOf(1f, 0f, 2f, 1f),
            1f to listOf(1f, 0f, 2f, 2f),
        ).forEachIndexed { index, (time, coeff) ->
            bytes.putFloat(time)
            bytes.putInt(1)
            bytes.putInt(0)
            coeff.forEach(bytes::putFloat)
        }
        // Terminal sentinel frame with no keys.
        bytes.putFloat(1.5f)
        bytes.putInt(0)
        val raw = bytes.array()
        val words = raw.toList().chunked(4).map { chunk ->
            chunk.mapIndexed { i, b -> (b.toInt() and 0xff).toLong() shl (i * 8) }
                .fold(0L, Long::or)
        }
        val result = AnimationClipStreamDecoder.decodeStreamed(
            mapOf("data" to words, "curveCount" to 1L)
        )
        assertEquals(4, result.frames.size)
        assertEquals(1L, result.curveCount)
        assertEquals(2f, result.frames[2].keys.single().value)
        assertTrue(result.frames[2].keys.single().inSlope.isFinite())
    }

    @Test
    fun decodesDenseClipIntoFrames() {
        val result = AnimationClipStreamDecoder.decodeDense(
            mapOf(
                "m_FrameCount" to 2,
                "m_CurveCount" to 2L,
                "m_SampleRate" to 30f,
                "m_BeginTime" to 0f,
                "m_SampleArray" to listOf(1f, 2f, 3f, 4f)
            )
        )
        assertEquals(2, result.frames.size)
        assertEquals(listOf(1f, 2f), result.frames[0])
        assertEquals(listOf(3f, 4f), result.frames[1])
    }

    @Test
    fun rejectsTruncatedStreamedAndDenseData() {
        assertFailsWith<IllegalArgumentException> {
            AnimationClipStreamDecoder.decodeStreamed(mapOf("data" to listOf(0L), "curveCount" to 1L))
        }
        assertFailsWith<IllegalArgumentException> {
            AnimationClipStreamDecoder.decodeDense(
                mapOf("m_FrameCount" to 2, "m_CurveCount" to 2L, "m_SampleRate" to 30f, "m_SampleArray" to listOf(1f))
            )
        }
    }
}
