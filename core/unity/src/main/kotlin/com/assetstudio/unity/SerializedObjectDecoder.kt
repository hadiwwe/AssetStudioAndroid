package com.assetstudio.unity

import java.io.ByteArrayOutputStream

data class SerializedObjectPointer(val fileId: Int, val pathId: Long)

data class SerializedStreamedResource(val path: String, val offset: Long, val size: Long)

data class SerializedObjectFieldsPreview(val className: String, val fields: Map<String, Any?>, val byteSize: Int)

data class TextAssetPreview(
    val name: String,
    val text: String,
    val byteSize: Int
)

/** Small TypeTree-driven decoder for Unity TextAsset objects. */
object SerializedObjectDecoder {
    private const val MAX_TEXT_ASSET_BYTES = 16 * 1024 * 1024
    private const val MAX_ARRAY_ITEMS = 1_000_000
    private const val MAX_BINARY_FIELD_BYTES = 128 * 1024 * 1024
    private const val ALIGN_BYTES = 0x4000

    fun decodeTextAsset(
        input: java.io.InputStream,
        header: SerializedFileHeader,
        objectInfo: SerializedObjectInfo,
        typeInfo: SerializedTypeInfo
    ): TextAssetPreview? {
        require(typeInfo.classId == 49) { "Selected object is not a TextAsset" }
        require(typeInfo.typeTree.isNotEmpty()) { "TextAsset TypeTree is not available in this file" }
        require(objectInfo.byteSize in 1..MAX_TEXT_ASSET_BYTES.toLong()) {
            "TextAsset exceeds preview size limit"
        }

        val raw = ByteArrayOutputStream(objectInfo.byteSize.toInt())
        SerializedFileReader.copyObjectData(input, raw, header, objectInfo)
        val root = buildTree(typeInfo.typeTree).firstOrNull()
            ?: error("TextAsset TypeTree is empty")
        val cursor = ValueCursor(raw.toByteArray(), header.endian == "Little endian")
        val fields = parseStruct(root, cursor)
        val name = findField(fields, "m_Name") as? String ?: "TextAsset"
        val script = findField(fields, "m_Script") as? ByteArray
            ?: error("TextAsset script data was not found in the TypeTree")
        return TextAssetPreview(name, script.toString(Charsets.UTF_8), script.size)
    }

    fun decodeObjectFields(
        input: java.io.InputStream,
        header: SerializedFileHeader,
        objectInfo: SerializedObjectInfo,
        typeInfo: SerializedTypeInfo,
        maxBytes: Int = 128 * 1024 * 1024
    ): SerializedObjectFieldsPreview {
        require(typeInfo.typeTree.isNotEmpty()) { "TypeTree is not available for this object" }
        require(objectInfo.byteSize in 1..maxBytes.toLong()) { "Object exceeds the decode limit" }
        val raw = ByteArrayOutputStream(objectInfo.byteSize.toInt())
        SerializedFileReader.copyObjectData(input, raw, header, objectInfo)
        val root = buildTree(typeInfo.typeTree).firstOrNull()
            ?: error("Object TypeTree is empty")
        val cursor = ValueCursor(raw.toByteArray(), header.endian == "Little endian")
        val values = parseStruct(root, cursor)
        return SerializedObjectFieldsPreview(
            UnityClassNames.nameOf(objectInfo.classId ?: typeInfo.classId),
            values,
            raw.size()
        )
    }

    fun extractMediaPayload(
        input: java.io.InputStream,
        header: SerializedFileHeader,
        objectInfo: SerializedObjectInfo,
        typeInfo: SerializedTypeInfo
    ): Pair<String, ByteArray> {
        val preview = decodeObjectFields(input, header, objectInfo, typeInfo)
        val names = when (UnityAssetFeatureSupport.kindOf(objectInfo.classId ?: typeInfo.classId)) {
            UnityAssetKind.AUDIO -> listOf("m_AudioData", "m_AudioDataRaw", "audio data")
            else -> listOf("m_ImageData", "image data", "m_TextureData")
        }
        val namedPayload = names.firstNotNullOfOrNull { findField(preview.fields, it) as? ByteArray }
            ?.takeIf { it.isNotEmpty() }
        if (namedPayload == null && findStreamedResource(preview.fields) != null) {
            return "Unity streamed resource" to ByteArray(0)
        }
        val payload = namedPayload ?: findFirstByteArray(preview.fields)?.takeIf { it.isNotEmpty() }
            ?: error("No inline media payload or streamed-resource reference was found in the TypeTree data")
        val format = UnityAssetFeatureSupport.detectPayloadFormat(payload) ?: "Unity raw/compressed data"
        return format to payload
    }

    /**
     * Reads Texture2D/AudioClip StreamingInfo or StreamedResource metadata.
     * Unity may store the actual bytes in a companion .resS/.resource file.
     */
    fun findStreamedResource(fields: Map<String, Any?>): SerializedStreamedResource? {
        val value = findField(fields, "m_StreamData")
            ?: findField(fields, "m_Resource")
            ?: findField(fields, "m_ExternalResources")
            ?: return null
        val map = value as? Map<*, *> ?: return null
        val path = (map["path"] ?: map["m_Source"] ?: map["source"]) as? String
            ?: return null
        if (path.isBlank()) return null
        fun number(value: Any?): Long? = when (value) {
            is Long -> value.takeIf { it >= 0L }
            is Int -> value.toLong().takeIf { it >= 0L }
            is UInt -> value.toLong()
            is ULong -> value.takeIf { it <= Long.MAX_VALUE.toULong() }?.toLong()
            else -> null
        }
        val offset = number(map["offset"] ?: map["m_Offset"]) ?: return null
        val size = number(map["size"] ?: map["m_Size"]) ?: return null
        if (size <= 0L) return null
        return SerializedStreamedResource(path, offset, size)
    }

    fun findObjectPointer(fields: Map<String, Any?>, fieldName: String): SerializedObjectPointer? {
        val value = findField(fields, fieldName)
        val map = value as? Map<*, *> ?: return null
        val fileId = when (val raw = map["m_FileID"]) {
            is Int -> raw
            is Long -> raw.toInt()
            else -> return null
        }
        val pathId = when (val raw = map["m_PathID"]) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> return null
        }
        return SerializedObjectPointer(fileId, pathId)
    }

    private fun findFirstByteArray(value: Any?): ByteArray? {
        when (value) {
            is ByteArray -> if (value.isNotEmpty()) return value
            is Map<*, *> -> value.values.forEach { findFirstByteArray(it)?.let { found -> return found } }
            is List<*> -> value.forEach { findFirstByteArray(it)?.let { found -> return found } }
        }
        return null
    }

    private fun findField(value: Any?, fieldName: String): Any? {
        if (value is Map<*, *>) {
            if (value.containsKey(fieldName)) return value[fieldName]
            value.values.forEach { child ->
                val found = findField(child, fieldName)
                if (found != null) return found
            }
        } else if (value is List<*>) {
            value.forEach { child -> findField(child, fieldName)?.let { return it } }
        }
        return null
    }

    private class TreeNode(val info: SerializedTypeTreeNode) {
        val children = ArrayList<TreeNode>()
    }

    private fun buildTree(flat: List<SerializedTypeTreeNode>): List<TreeNode> {
        val roots = ArrayList<TreeNode>()
        val stack = ArrayList<TreeNode>()
        flat.forEach { info ->
            val node = TreeNode(info)
            while (stack.size > info.level) stack.removeAt(stack.lastIndex)
            if (info.level == 0) roots += node
            else {
                val parent = stack.getOrNull(info.level - 1)
                    ?: error("Invalid TypeTree level ${info.level}")
                parent.children += node
            }
            stack += node
        }
        return roots
    }

    private fun parseStruct(node: TreeNode, cursor: ValueCursor): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>()
        node.children.forEach { child ->
            values[child.info.fieldName] = parseValue(child, cursor)
        }
        alignIfNeeded(node.info, cursor)
        return values
    }

    private fun parseValue(node: TreeNode, cursor: ValueCursor): Any? {
        val type = node.info.typeName
        val value: Any? = when (type) {
            "string" -> {
                val length = cursor.i32()
                require(length in 0..MAX_TEXT_ASSET_BYTES) { "Invalid serialized string length" }
                cursor.bytes(length).toString(Charsets.UTF_8)
            }
            "TypelessData" -> {
                val length = cursor.i32()
                require(length in 0..MAX_BINARY_FIELD_BYTES) { "Invalid typeless data length" }
                cursor.bytes(length)
            }
            "Array" -> {
                val count = cursor.i32()
                require(count in 0..MAX_BINARY_FIELD_BYTES) { "Invalid serialized array length" }
                val dataNode = node.children.firstOrNull { it.info.fieldName == "data" }
                    ?: node.children.lastOrNull()
                    ?: error("Array TypeTree has no data node")
                val dataType = dataNode.info.typeName
                if (dataType in setOf("UInt8", "char", "unsigned char", "SInt8")) {
                    require(count <= MAX_BINARY_FIELD_BYTES) { "Binary array exceeds the safe decode limit" }
                    cursor.bytes(count)
                } else {
                    require(count <= MAX_ARRAY_ITEMS) { "Array is too large to decode safely" }
                    val values = ArrayList<Any?>(count)
                    repeat(count) { values += parseValue(dataNode, cursor) }
                    values
                }
            }
            "bool" -> cursor.u8() != 0
            "char", "UInt8", "unsigned char" -> cursor.u8()
            "SInt8" -> cursor.i8()
            "short", "SInt16" -> cursor.i16()
            "UInt16", "unsigned short" -> cursor.u16()
            "int", "SInt32" -> cursor.i32()
            "UInt32", "unsigned int" -> cursor.u32()
            "long long", "SInt64" -> cursor.i64()
            "UInt64", "unsigned long long" -> cursor.i64().toULong()
            "float" -> Float.fromBits(cursor.i32())
            "double" -> Double.fromBits(cursor.i64())
            else -> if (node.children.isNotEmpty()) {
                parseStruct(node, cursor)
            } else {
                val size = node.info.byteSize
                require(size >= 0) { "Unsupported variable-sized TypeTree node: $type" }
                cursor.skip(size)
                null
            }
        }
        alignIfNeeded(node.info, cursor)
        return value
    }

    private fun alignIfNeeded(info: SerializedTypeTreeNode, cursor: ValueCursor) {
        if (info.metaFlags and ALIGN_BYTES != 0) cursor.align4()
    }

    private class ValueCursor(private val data: ByteArray, private val littleEndian: Boolean) {
        private var position = 0
        private fun requireBytes(count: Int) {
            require(count >= 0 && position.toLong() + count <= data.size.toLong()) {
                "TextAsset data ended unexpectedly at byte $position"
            }
        }
        fun u8(): Int { requireBytes(1); return data[position++].toInt() and 0xff }
        fun i8(): Int { val v = u8(); return if (v >= 128) v - 256 else v }
        fun u16(): Int {
            val a = u8(); val b = u8()
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }
        fun i16(): Int { val v = u16(); return if (v >= 32768) v - 65536 else v }
        fun u32(): Long {
            val a = u8().toLong(); val b = u8().toLong()
            val c = u8().toLong(); val d = u8().toLong()
            return if (littleEndian) a or (b shl 8) or (c shl 16) or (d shl 24)
            else (a shl 24) or (b shl 16) or (c shl 8) or d
        }
        fun i32(): Int = u32().toInt()
        fun i64(): Long {
            val first = u32(); val second = u32()
            return if (littleEndian) (second shl 32) or first else (first shl 32) or second
        }
        fun bytes(count: Int): ByteArray {
            requireBytes(count)
            return data.copyOfRange(position, position + count).also { position += count }
        }
        fun skip(count: Int) { requireBytes(count); position += count }
        fun align4() { skip((4 - position % 4) % 4) }
    }
}
