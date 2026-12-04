package com.assetstudio.unity

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes the raw StreamedClip and DenseClip payloads exposed by Unity TypeTrees.
 *
 * The binary frame layout and tangent reconstruction follow AssetStudio's
 * AnimationClip.StreamedClip.ReadData / AnimationClipConverter.ProcessStreams
 * implementation (MIT); see THIRD_PARTY_NOTICES.md.
 */
object AnimationClipStreamDecoder {
    private const val MAX_WORDS = 16_000_000
    private const val MAX_FRAMES = 1_000_000
    private const val MAX_KEYS_PER_FRAME = 100_000
    private const val MAX_DENSE_VALUES = 16_000_000

    data class StreamKey(
        val index: Int,
        val coefficients: List<Float>,
        val value: Float,
        val outSlope: Float,
        var inSlope: Float = 0f
    )

    data class StreamFrame(val time: Float, val keys: List<StreamKey>)

    data class StreamedResult(
        val curveCount: Long?,
        val frames: List<StreamFrame>
    )

    data class DenseResult(
        val frameCount: Int,
        val curveCount: Long,
        val sampleRate: Float,
        val beginTime: Float,
        val samples: List<Float>,
        val frames: List<List<Float>>
    )

    fun decodeStreamed(fields: Map<*, *>): StreamedResult {
        val rawData = fields["data"] ?: fields["m_Data"]
            ?: error("StreamedClip data is missing")
        val bytes = toWordBytes(rawData)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val frames = ArrayList<StreamFrame>()
        while (buffer.hasRemaining()) {
            require(frames.size < MAX_FRAMES) { "StreamedClip contains too many frames" }
            require(buffer.remaining() >= 8) { "Truncated StreamedClip frame header" }
            val time = buffer.float
            require(time.isFinite()) { "StreamedClip frame time is not finite" }
            val keyCount = buffer.int
            require(keyCount in 0..MAX_KEYS_PER_FRAME) { "Invalid StreamedClip key count" }
            require(keyCount.toLong() * 20L <= buffer.remaining().toLong()) {
                "Truncated StreamedClip key data"
            }
            val keys = ArrayList<StreamKey>(keyCount)
            repeat(keyCount) {
                val index = buffer.int
                val c0 = buffer.float
                val c1 = buffer.float
                val c2 = buffer.float
                val c3 = buffer.float
                require(c0.isFinite() && c1.isFinite() && c2.isFinite() && c3.isFinite()) {
                    "StreamedClip key contains a non-finite coefficient"
                }
                keys += StreamKey(index, listOf(c0, c1, c2, c3), c3, c2)
            }
            frames += StreamFrame(time, keys)
        }
        reconstructIncomingSlopes(frames)
        val count = number(fields["curveCount"] ?: fields["m_CurveCount"])?.toLong()
        return StreamedResult(count, frames)
    }

    fun decodeDense(fields: Map<*, *>): DenseResult {
        val frameCount = number(fields["m_FrameCount"] ?: fields["frameCount"])?.toInt()
            ?: error("DenseClip frame count is missing")
        val curveCount = number(fields["m_CurveCount"] ?: fields["curveCount"])?.toLong()
            ?: error("DenseClip curve count is missing")
        val sampleRate = number(fields["m_SampleRate"] ?: fields["sampleRate"])?.toFloat()
            ?: error("DenseClip sample rate is missing")
        val beginTime = number(fields["m_BeginTime"] ?: fields["beginTime"])?.toFloat() ?: 0f
        val rawSamples = fields["m_SampleArray"] ?: fields["sampleArray"]
        val samples = when (rawSamples) {
            is List<*> -> rawSamples.map {
                (number(it)?.toFloat() ?: error("DenseClip sample is not numeric")).also {
                    value -> require(value.isFinite()) { "DenseClip sample is not finite" }
                }
            }
            is FloatArray -> rawSamples.toList()
            else -> error("DenseClip sample array is missing or invalid")
        }
        require(frameCount in 0..MAX_FRAMES) { "Invalid DenseClip frame count" }
        require(curveCount in 0..MAX_DENSE_VALUES.toLong()) { "Invalid DenseClip curve count" }
        require(sampleRate.isFinite() && sampleRate > 0f) { "Invalid DenseClip sample rate" }
        require(beginTime.isFinite()) { "Invalid DenseClip begin time" }
        val expected = frameCount.toLong() * curveCount
        require(expected <= MAX_DENSE_VALUES.toLong()) { "DenseClip sample matrix is too large" }
        require(samples.size.toLong() >= expected) { "DenseClip sample array is truncated" }
        val frames = List(frameCount) { frame ->
            val start = frame.toLong() * curveCount
            samples.subList(start.toInt(), (start + curveCount).toInt())
        }
        return DenseResult(frameCount, curveCount, sampleRate, beginTime, samples, frames)
    }

    private fun reconstructIncomingSlopes(frames: List<StreamFrame>) {
        // AssetStudio uses the first and last frames as tangent sentinels.
        for (frameIndex in 2 until (frames.size - 1)) {
            val frame = frames[frameIndex]
            frame.keys.forEach { key ->
                var previous: StreamKey? = null
                var previousTime = 0f
                for (candidateIndex in frameIndex - 1 downTo 0) {
                    val candidateFrame = frames[candidateIndex]
                    val match = candidateFrame.keys.firstOrNull { it.index == key.index }
                    if (match != null) {
                        previous = match
                        previousTime = candidateFrame.time
                        break
                    }
                }
                if (previous != null) {
                    key.inSlope = calculateNextInSlope(frame.time - previousTime, previous, key)
                }
            }
        }
    }

    private fun calculateNextInSlope(dxValue: Float, left: StreamKey, right: StreamKey): Float {
        val c = left.coefficients
        if (c[0] == 0f && c[1] == 0f && c[2] == 0f) return Float.POSITIVE_INFINITY
        val dx = maxOf(dxValue, 0.0001f)
        val dy = right.value - left.value
        val length = 1f / (dx * dx)
        val d1 = left.outSlope * dx
        val d2 = dy + dy + dy - d1 - d1 - c[1] / length
        return d2 / dx
    }

    private fun toWordBytes(value: Any?): ByteArray {
        if (value is ByteArray) return value
        val words = value as? List<*> ?: error("StreamedClip data must be a UInt32 array")
        require(words.size <= MAX_WORDS) { "StreamedClip data is too large" }
        val buffer = ByteBuffer.allocate(words.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        words.forEach { item ->
            val word = number(item)?.toLong() ?: error("StreamedClip word is not an integer")
            require(word in Int.MIN_VALUE.toLong()..0xFFFF_FFFFL) { "StreamedClip word is out of range" }
            buffer.putInt(word.toInt())
        }
        return buffer.array()
    }

    private fun number(value: Any?): Number? = value as? Number
}
