package com.assetstudio.unity

/**
 * Converts a supported Unity Mesh TypeTree value map into a Wavefront OBJ.
 *
 * Supports interleaved VertexData streams, Float32/Float16 and common normalized
 * integer vertex formats, plus triangle submeshes with 16- or 32-bit indices.
 * Unsupported layouts fail explicitly instead of producing a misleading mesh.
 */
object MeshObjExporter {
    private const val MAX_OBJ_CHARS = 64 * 1024 * 1024
    private data class Channel(
        val attribute: Int,
        val stream: Int,
        val offset: Int,
        val format: Int,
        val dimension: Int
    ) {
        val elementBytes: Int get() = when (format) {
            0, 10, 11 -> 4
            1, 4, 5, 8, 9 -> 2
            2, 3, 6, 7 -> 1
            else -> error("Unsupported Unity vertex format: $format")
        }
    }

    private data class SubMesh(
        val firstByte: Int,
        val indexCount: Int,
        val topology: Int,
        val baseVertex: Int
    )

    fun export(fields: Map<String, Any?>, littleEndian: Boolean = true): String {
        val vertexData = fields.mapValue("m_VertexData")
            ?: error("Mesh has no m_VertexData field")
        val vertexCount = vertexData.intValue("m_VertexCount")
            ?: fields.intValue("m_VertexCount")
            ?: error("Mesh vertex count is missing")
        require(vertexCount in 1..250_000) { "Unsupported vertex count: $vertexCount" }

        val rawVertexData = vertexData.byteArrayValue("m_DataSize")
            ?: vertexData.byteArrayValue("data")
            ?: error("Mesh vertex buffer is missing")
        val channels = vertexData.listValue("m_Channels").mapIndexedNotNull { index, item ->
            val map = item as? Map<*, *> ?: return@mapIndexedNotNull null
            val dimension = map.intValue("dimension") ?: return@mapIndexedNotNull null
            if (dimension <= 0) return@mapIndexedNotNull null
            Channel(
                attribute = index,
                stream = map.intValue("stream") ?: 0,
                offset = map.intValue("offset") ?: 0,
                format = map.intValue("format") ?: 0,
                dimension = dimension.coerceAtMost(4)
            )
        }
        require(channels.isNotEmpty()) { "Mesh vertex channels are unavailable" }
        val position = channels.firstOrNull { it.attribute == 0 }
            ?: error("Mesh does not contain a Position channel")
        require(position.dimension >= 3) { "Position channel has fewer than 3 components" }
        val normal = channels.firstOrNull { it.attribute == 1 && it.dimension >= 3 }
        val uv = channels.firstOrNull { it.attribute == 4 && it.dimension >= 2 }

        val derivedStrides = channels.groupBy { it.stream }.mapValues { (_, list) ->
            list.maxOf { it.offset + it.elementBytes * it.dimension }
        }
        val streamDescriptors = vertexData.listValue("m_Streams")
        val streamStrides = derivedStrides.mapValues { (stream, derived) ->
            (streamDescriptors.getOrNull(stream) as? Map<*, *>)?.intValue("stride")
                ?.takeIf { it > 0 } ?: derived
        }
        val streamBases = HashMap<Int, Int>()
        var base = 0L
        streamStrides.toSortedMap().forEach { (stream, stride) ->
            require(stride > 0) { "Invalid vertex stream stride" }
            val descriptorOffset = (streamDescriptors.getOrNull(stream) as? Map<*, *>)?.intValue("offset")
            val streamBase = descriptorOffset?.takeIf { it >= 0 }?.toLong() ?: base
            require(streamBase <= Int.MAX_VALUE) { "Vertex buffer layout is too large" }
            streamBases[stream] = streamBase.toInt()
            base = maxOf(base, streamBase + stride.toLong() * vertexCount)
        }
        require(base <= rawVertexData.size.toLong()) {
            "Vertex buffer is truncated: need $base bytes, found ${rawVertexData.size}"
        }

        val positions = ArrayList<FloatArray>(vertexCount)
        val normals = if (normal != null) ArrayList<FloatArray>(vertexCount) else null
        val uvs = if (uv != null) ArrayList<FloatArray>(vertexCount) else null
        repeat(vertexCount) { vertex ->
            positions += readChannel(rawVertexData, position, vertex, vertexCount, streamStrides, streamBases, littleEndian)
            if (normal != null) normals!! += readChannel(rawVertexData, normal, vertex, vertexCount, streamStrides, streamBases, littleEndian)
            if (uv != null) uvs!! += readChannel(rawVertexData, uv, vertex, vertexCount, streamStrides, streamBases, littleEndian)
        }

        val indexBuffer = fields.byteArrayValue("m_IndexBuffer")
            ?: error("Mesh index buffer is missing")
        val indexFormat = fields.intValue("m_IndexFormat") ?: 0
        val indexBytes = when (indexFormat) {
            0 -> 2
            1 -> 4
            else -> error("Unsupported Unity index format: $indexFormat")
        }
        require(indexBuffer.size % indexBytes == 0) { "Index buffer size is not aligned" }
        val subMeshes = fields.listValue("m_SubMeshes").mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            val count = map.intValue("indexCount") ?: return@mapNotNull null
            SubMesh(
                firstByte = map.intValue("firstByte")
                    ?: ((map.intValue("indexStart") ?: 0) * indexBytes),
                indexCount = count,
                topology = map.intValue("topology") ?: 0,
                baseVertex = map.intValue("baseVertex") ?: 0
            )
        }.ifEmpty {
            listOf(SubMesh(0, indexBuffer.size / indexBytes, 0, 0))
        }

        val out = StringBuilder(minOf(vertexCount * 24, 2 * 1024 * 1024))
        out.append("# Exported by AssetStudioAndroid\n")
        out.append("# vertices: ").append(vertexCount).append('\n')
        positions.forEach { p ->
            out.append("v ").append(p[0].objNumber()).append(' ')
                .append(p[1].objNumber()).append(' ').append(p[2].objNumber()).append('\n')
        }
        uvs?.forEach { t ->
            out.append("vt ").append(t[0].objNumber()).append(' ')
                .append(t[1].objNumber()).append('\n')
        }
        normals?.forEach { n ->
            out.append("vn ").append(n[0].objNumber()).append(' ')
                .append(n[1].objNumber()).append(' ').append(n[2].objNumber()).append('\n')
        }

        var faceCount = 0
        subMeshes.forEachIndexed { subIndex, sub ->
            require(sub.topology == 0) {
                "Submesh topology ${sub.topology} is not triangles; OBJ export currently supports triangle meshes"
            }
            require(sub.indexCount >= 0 && sub.indexCount % 3 == 0) { "Invalid triangle index count" }
            require(sub.firstByte >= 0 && sub.firstByte.toLong() + sub.indexCount.toLong() * indexBytes <= indexBuffer.size) {
                "Submesh index range is outside the index buffer"
            }
            if (sub.indexCount > 0) out.append("g submesh_").append(subIndex).append('\n')
            var i = 0
            while (i < sub.indexCount) {
                val a = readIndex(indexBuffer, sub.firstByte + i * indexBytes, indexBytes, littleEndian) + sub.baseVertex
                val b = readIndex(indexBuffer, sub.firstByte + (i + 1) * indexBytes, indexBytes, littleEndian) + sub.baseVertex
                val c = readIndex(indexBuffer, sub.firstByte + (i + 2) * indexBytes, indexBytes, littleEndian) + sub.baseVertex
                require(a in 0 until vertexCount && b in 0 until vertexCount && c in 0 until vertexCount) {
                    "Mesh contains an index outside the vertex range"
                }
                out.append("f ")
                appendFaceVertex(out, a, uv != null, normal != null)
                out.append(' ')
                appendFaceVertex(out, b, uv != null, normal != null)
                out.append(' ')
                appendFaceVertex(out, c, uv != null, normal != null)
                out.append('\n')
                faceCount++
                require(faceCount <= 500_000) { "Mesh has too many faces for safe OBJ export" }
                if (faceCount % 4096 == 0) {
                    require(out.length <= MAX_OBJ_CHARS) { "OBJ output exceeds the safe size limit" }
                }
                i += 3
            }
        }
        require(faceCount > 0) { "Mesh contains no triangle faces" }
        require(out.length <= MAX_OBJ_CHARS) { "OBJ output exceeds the safe size limit" }
        return out.toString()
    }

    private fun appendFaceVertex(out: StringBuilder, zeroIndex: Int, hasUv: Boolean, hasNormal: Boolean) {
        val index = zeroIndex + 1
        out.append(index)
        if (hasUv || hasNormal) {
            out.append('/')
            if (hasUv) out.append(index)
            if (hasNormal) out.append('/').append(index)
        }
    }

    private fun readChannel(
        data: ByteArray,
        channel: Channel,
        vertex: Int,
        vertexCount: Int,
        strides: Map<Int, Int>,
        bases: Map<Int, Int>,
        littleEndian: Boolean
    ): FloatArray {
        val stride = strides[channel.stream] ?: error("Missing vertex stream ${channel.stream}")
        val start = (bases[channel.stream] ?: 0).toLong() +
            vertex.toLong() * stride + channel.offset
        val end = start + channel.elementBytes.toLong() * channel.dimension
        require(start >= 0 && end <= data.size.toLong()) { "Vertex channel exceeds the data buffer" }
        return FloatArray(channel.dimension) { component ->
            val offset = start.toInt() + component * channel.elementBytes
            decodeComponent(data, offset, channel.format, littleEndian)
        }
    }

    private fun decodeComponent(data: ByteArray, offset: Int, format: Int, littleEndian: Boolean): Float {
        fun u8(at: Int) = data[at].toInt() and 0xff
        fun u16(at: Int): Int {
            val a = u8(at); val b = u8(at + 1)
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }
        fun u32(at: Int): Long {
            val a = u8(at).toLong(); val b = u8(at + 1).toLong()
            val c = u8(at + 2).toLong(); val d = u8(at + 3).toLong()
            return if (littleEndian) a or (b shl 8) or (c shl 16) or (d shl 24)
            else (a shl 24) or (b shl 16) or (c shl 8) or d
        }
        return when (format) {
            0 -> Float.fromBits(u32(offset).toInt())
            1 -> halfToFloat(u16(offset))
            2 -> u8(offset) / 255f
            3 -> (data[offset].toInt() / 127f).coerceAtLeast(-1f)
            4 -> u16(offset) / 65535f
            5 -> ((if (u16(offset) >= 32768) u16(offset) - 65536 else u16(offset)) / 32767f).coerceAtLeast(-1f)
            6 -> u8(offset).toFloat()
            7 -> data[offset].toFloat()
            8 -> u16(offset).toFloat()
            9 -> (if (u16(offset) >= 32768) u16(offset) - 65536 else u16(offset)).toFloat()
            10 -> u32(offset).toFloat()
            11 -> u32(offset).toInt().toFloat()
            else -> error("Unsupported vertex format: $format")
        }
    }

    private fun halfToFloat(bits: Int): Float {
        val sign = (bits and 0x8000) shl 16
        var exponent = (bits ushr 10) and 0x1f
        var mantissa = bits and 0x3ff
        val result = when (exponent) {
            0 -> if (mantissa == 0) sign else {
                exponent = 1
                while ((mantissa and 0x400) == 0) { mantissa = mantissa shl 1; exponent-- }
                mantissa = mantissa and 0x3ff
                sign or ((exponent + 112) shl 23) or (mantissa shl 13)
            }
            31 -> sign or 0x7f800000 or (mantissa shl 13)
            else -> sign or ((exponent + 112) shl 23) or (mantissa shl 13)
        }
        return Float.fromBits(result)
    }

    private fun readIndex(data: ByteArray, offset: Int, size: Int, littleEndian: Boolean): Int {
        fun u8(i: Int) = data[i].toInt() and 0xff
        return if (size == 2) {
            val a = u8(offset); val b = u8(offset + 1)
            if (littleEndian) a or (b shl 8) else (a shl 8) or b
        } else {
            val a = u8(offset).toLong(); val b = u8(offset + 1).toLong()
            val c = u8(offset + 2).toLong(); val d = u8(offset + 3).toLong()
            (if (littleEndian) a or (b shl 8) or (c shl 16) or (d shl 24)
            else (a shl 24) or (b shl 16) or (c shl 8) or d).toInt()
        }
    }

    private fun Float.objNumber(): String = if (isFinite()) toString() else "0"

    private fun Map<*, *>.mapValue(key: String): Map<*, *>? = this[key] as? Map<*, *>
    private fun Map<*, *>.listValue(key: String): List<*> = entries.firstOrNull { it.key == key }?.value as? List<*> ?: emptyList<Any?>()
    private fun Map<*, *>.byteArrayValue(key: String): ByteArray? = this[key] as? ByteArray
    private fun Map<*, *>.intValue(key: String): Int? = when (val value = this[key]) {
        is Int -> value
        is Long -> value.toInt()
        is Short -> value.toInt()
        is Byte -> value.toInt()
        else -> null
    }
}
