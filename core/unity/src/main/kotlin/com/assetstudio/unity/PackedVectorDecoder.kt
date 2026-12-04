package com.assetstudio.unity

/**
 * Safe Kotlin port of AssetStudio's packed-vector decoding routines.
 *
 * Algorithm adapted from Razviar/assetstudio (MIT):
 * https://github.com/Razviar/assetstudio
 * Original copyright notices are retained in the upstream repository's LICENSE.
 */
object PackedVectorDecoder {
    private const val MAX_ITEMS = 2_000_000

    data class PackedInts(val values: IntArray, val bitSize: Int)
    data class PackedFloats(val values: FloatArray, val bitSize: Int, val start: Float, val range: Float)
    data class PackedQuaternions(val values: List<FloatArray>)

    fun unpackInts(data: ByteArray, itemCount: Int, bitSize: Int): IntArray {
        validate(data, itemCount, bitSize)
        if (itemCount == 0) return IntArray(0)
        if (bitSize == 0) return IntArray(itemCount)
        val reader = BitReader(data)
        return IntArray(itemCount) { reader.readBits(bitSize).toInt() }
    }

    fun unpackFloats(
        data: ByteArray,
        itemCount: Int,
        bitSize: Int,
        start: Float,
        range: Float
    ): FloatArray {
        validate(data, itemCount, bitSize)
        require(start.isFinite() && range.isFinite()) { "Packed float range is not finite" }
        if (itemCount == 0) return FloatArray(0)
        if (bitSize == 0 || range == 0f) return FloatArray(itemCount) { start }
        val maxValue = if (bitSize == 32) 0xFFFF_FFFFL else (1L shl bitSize) - 1L
        val reader = BitReader(data)
        return FloatArray(itemCount) {
            (start.toDouble() + reader.readBits(bitSize).toDouble() * range.toDouble() / maxValue.toDouble()).toFloat()
        }
    }

    /** Decodes Unity's smallest-three packed quaternion representation (3 flag bits + 9/10-bit components). */
    fun unpackQuaternions(data: ByteArray, itemCount: Int): List<FloatArray> {
        require(itemCount in 0..MAX_ITEMS) { "Invalid packed quaternion item count" }
        if (itemCount == 0) return emptyList()
        val reader = BitReader(data)
        return List(itemCount) {
            val flags = reader.readBits(3).toInt()
            val omitted = flags and 3
            val result = FloatArray(4)
            var sum = 0.0
            for (component in 0..3) {
                if (component == omitted) continue
                val width = if (component == ((omitted + 1) % 4)) 9 else 10
                val maxValue = (1 shl width) - 1
                val componentValue = reader.readBits(width).toDouble() / (0.5 * maxValue.toDouble()) - 1.0
                result[component] = componentValue.toFloat()
                sum += componentValue * componentValue
            }
            require(sum <= 1.0001) { "Invalid packed quaternion: component magnitude exceeds one" }
            result[omitted] = kotlin.math.sqrt((1.0 - sum).coerceAtLeast(0.0)).toFloat() *
                if ((flags and 4) != 0) -1f else 1f
            result
        }
    }

    fun decodePackedIntVector(fields: Map<*, *>): PackedInts {
        val count = fields.uintCount("m_NumItems")
        val data = fields.byteData("m_Data")
        val bits = fields.intField("m_BitSize")
        return PackedInts(unpackInts(data, count, bits), bits)
    }

    fun decodePackedFloatVector(fields: Map<*, *>): PackedFloats {
        val count = fields.uintCount("m_NumItems")
        val data = fields.byteData("m_Data")
        val bits = fields.intField("m_BitSize")
        val start = fields.floatField("m_Start")
        val range = fields.floatField("m_Range")
        return PackedFloats(unpackFloats(data, count, bits, start, range), bits, start, range)
    }

    fun decodePackedQuaternionVector(fields: Map<*, *>): PackedQuaternions {
        return PackedQuaternions(unpackQuaternions(fields.byteData("m_Data"), fields.uintCount("m_NumItems")))
    }

    private fun validate(data: ByteArray, itemCount: Int, bitSize: Int) {
        require(itemCount in 0..MAX_ITEMS) { "Invalid packed vector item count" }
        require(bitSize in 0..32) { "Invalid packed vector bit size" }
        val requiredBits = itemCount.toLong() * bitSize.toLong()
        require(requiredBits <= data.size.toLong() * 8L) { "Packed vector data is truncated" }
    }

    private class BitReader(private val data: ByteArray) {
        private var bitPosition = 0L

        fun readBits(count: Int): Long {
            require(count in 0..32) { "Unsupported packed bit width" }
            if (count == 0) return 0L
            require(bitPosition + count <= data.size.toLong() * 8L) { "Packed vector data is truncated" }
            var result = 0L
            var written = 0
            var remaining = count
            while (remaining > 0) {
                val byteIndex = (bitPosition ushr 3).toInt()
                val bitOffset = (bitPosition and 7L).toInt()
                val take = minOf(remaining, 8 - bitOffset)
                val mask = (1 shl take) - 1
                val chunk = ((data[byteIndex].toInt() and 0xff) ushr bitOffset) and mask
                result = result or (chunk.toLong() shl written)
                bitPosition += take
                written += take
                remaining -= take
            }
            return result
        }
    }

    private fun Map<*, *>.intField(name: String): Int =
        (this[name] as? Number)?.toInt() ?: error("Packed vector field $name is missing or invalid")

    private fun Map<*, *>.uintCount(name: String): Int {
        val raw = (this[name] as? Number)?.toLong() ?: error("Packed vector field $name is missing or invalid")
        require(raw in 0..MAX_ITEMS.toLong()) { "Packed vector item count is out of range" }
        return raw.toInt()
    }

    private fun Map<*, *>.floatField(name: String): Float =
        (this[name] as? Number)?.toFloat() ?: error("Packed vector field $name is missing or invalid")

    private fun Map<*, *>.byteData(name: String): ByteArray =
        this[name] as? ByteArray ?: error("Packed vector field $name is missing or invalid")
}
