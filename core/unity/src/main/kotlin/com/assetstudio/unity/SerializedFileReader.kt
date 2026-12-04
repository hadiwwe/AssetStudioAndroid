package com.assetstudio.unity

import java.io.ByteArrayOutputStream
import java.io.InputStream

data class SerializedTypeInfo(
    val classId: Int,
    val scriptTypeIndex: Int,
    val typeHash: String,
    val typeTree: List<SerializedTypeTreeNode>,
    val isStripped: Boolean = false
)

data class SerializedTypeTreeNode(
    val level: Int,
    val typeName: String,
    val fieldName: String,
    val byteSize: Int,
    val index: Int,
    val metaFlags: Int
)

data class SerializedObjectInfo(
    val pathId: Long,
    /** Offset relative to the SerializedFile data section. */
    val byteStart: Long,
    val byteSize: Long,
    /** Zero-based index into SerializedFileHeader.types. */
    val typeId: Int,
    val classId: Int?,
    val scriptTypeIndex: Int? = null
)

data class SerializedExternalReference(
    val guid: String,
    val type: Int,
    val path: String
)

data class SerializedFileHeader(
    val metadataSize: Long,
    val fileSize: Long,
    val formatVersion: Long,
    val dataOffset: Long,
    val endian: String,
    val unityVersion: String?,
    val targetPlatform: Int?,
    val typeTreeEnabled: Boolean?,
    val headerSize: Int = 0,
    val types: List<SerializedTypeInfo> = emptyList(),
    val objects: List<SerializedObjectInfo> = emptyList(),
    val metadataParsed: Boolean = false,
    val warning: String? = null,
    val externalReferences: List<SerializedExternalReference> = emptyList()
) {
    val objectCount: Int get() = objects.size
}

/**
 * Reads the SerializedFile header and object table for format versions 19-22.
 * The parser deliberately stops after the object table: object payload bytes are not
 * loaded until the user exports an individual object.
 */
object SerializedFileReader {
    private const val MIN_METADATA_VERSION = 19L
    private const val MAX_METADATA_VERSION = 22L
    private const val MAX_METADATA_BYTES = 64 * 1024 * 1024
    private const val MAX_TYPES = 20_000
    private const val MAX_OBJECTS = 500_000
    private const val MAX_TREE_NODES = 500_000

    fun read(input: InputStream): SerializedFileHeader {
        val prefix = readAtMost(input, 48)
        require(prefix.size >= 16) { "SerializedFile is too small" }

        // Header integers can be stored in either byte order; detect it from the version field.
        val versionBigEndian = MetaCursor(prefix, littleEndian = false, start = 8).u32()
        val versionLittleEndian = MetaCursor(prefix, littleEndian = true, start = 8).u32()
        val headerLittleEndian = when {
            versionBigEndian in 5L..100L -> false
            versionLittleEndian in 5L..100L -> true
            else -> throw IllegalArgumentException("Invalid SerializedFile version field")
        }
        val version = if (headerLittleEndian) versionLittleEndian else versionBigEndian

        if (version < 9) {
            val legacy = MetaCursor(prefix, littleEndian = headerLittleEndian)
            val metadataSize = legacy.u32()
            val fileSize = legacy.u32()
            legacy.u32()
            val dataOffset = legacy.u32()
            return SerializedFileHeader(
                metadataSize, fileSize, version, dataOffset, "Unknown", null, null, null,
                16, warning = "SerializedFile versions before 9 store metadata at the end of the file."
            )
        }

        val headerSize: Int
        val endianMarker: Int
        val metadataSize: Long
        val fileSize: Long
        val dataOffset: Long

        if (version >= 22) {
            require(prefix.size >= 48) { "Truncated SerializedFile v22 header" }
            val modern = MetaCursor(prefix, littleEndian = headerLittleEndian, start = 16)
            metadataSize = modern.i64()
            fileSize = modern.i64()
            dataOffset = modern.i64()
            endianMarker = prefix[40].toInt() and 0xff
            headerSize = 48
        } else {
            require(prefix.size >= 20) { "Truncated SerializedFile legacy header" }
            val legacy = MetaCursor(prefix, littleEndian = headerLittleEndian)
            metadataSize = legacy.u32()
            fileSize = legacy.u32()
            legacy.u32() // version, already read
            dataOffset = legacy.u32()
            endianMarker = prefix[16].toInt() and 0xff
            headerSize = 20
        }

        require(endianMarker == 0 || endianMarker == 1) { "Invalid SerializedFile endian marker" }
        val endian = if (endianMarker == 0) "Little endian" else "Big endian"
        if (version !in MIN_METADATA_VERSION..MAX_METADATA_VERSION) {
            return SerializedFileHeader(
                metadataSize, fileSize, version, dataOffset, endian, null, null, null,
                headerSize, warning = "Object-table parsing currently supports SerializedFile versions 19 through 22."
            )
        }

        require(metadataSize in 1..MAX_METADATA_BYTES.toLong()) {
            "SerializedFile metadata size is outside the supported limit: $metadataSize"
        }
        require(fileSize >= headerSize.toLong() && dataOffset in headerSize.toLong()..fileSize) {
            "Invalid SerializedFile size or data offset"
        }
        require(headerSize.toLong() + metadataSize <= fileSize) {
            "SerializedFile metadata extends beyond the declared file size"
        }

        val needed = headerSize + metadataSize.toInt()
        val bytes = if (prefix.size >= needed) prefix.copyOf(needed)
            else prefix + readAtMost(input, needed - prefix.size)
        require(bytes.size >= needed) { "Truncated SerializedFile metadata" }

        val cursor = MetaCursor(bytes, littleEndian = endianMarker == 0, start = headerSize, limit = needed)
        var unityVersion: String? = null
        var platform: Int? = null
        var typeTreeEnabled: Boolean? = null

        return try {
            unityVersion = cursor.cString(64)
            require(unityVersion.isNotBlank()) { "SerializedFile Unity version is empty" }
            platform = cursor.i32()
            typeTreeEnabled = cursor.u8() != 0

            val typeCount = cursor.i32()
            require(typeCount in 0..MAX_TYPES) { "Invalid SerializedFile type count: $typeCount" }
            val types = ArrayList<SerializedTypeInfo>(typeCount)
            repeat(typeCount) {
                val classId = cursor.i32()
                val stripped = cursor.u8() != 0
                val scriptTypeIndex = cursor.i16()
                if (classId == -1 || classId == 114 || scriptTypeIndex >= 0) {
                    cursor.skip(16) // script ID hash
                }
                val typeHash = cursor.bytes(16).toHex()
                val nodes = if (typeTreeEnabled == true) readBlobTypeTree(cursor) else emptyList()

                if (version >= 21) {
                    val dependencyCount = cursor.i32()
                    require(dependencyCount in 0..MAX_TYPES) { "Invalid type dependency count" }
                    cursor.skip(dependencyCount * 4)
                }
                types += SerializedTypeInfo(classId, scriptTypeIndex, typeHash, nodes, stripped)
            }

            val objectCount = cursor.i32()
            require(objectCount in 0..MAX_OBJECTS) { "Invalid SerializedFile object count: $objectCount" }
            val objects = ArrayList<SerializedObjectInfo>(objectCount)
            repeat(objectCount) {
                cursor.align(4)
                val pathId = cursor.i64()
                val byteStart = if (version >= 22) cursor.i64() else cursor.u32()
                val byteSize = cursor.u32()
                val typeId = cursor.i32()
                require(byteStart >= 0 && byteSize >= 0 && byteStart <= fileSize) {
                    "Invalid object data range for path ID $pathId"
                }
                require(byteSize <= fileSize - dataOffset - byteStart) {
                    "Object data exceeds file bounds for path ID $pathId"
                }
                objects += SerializedObjectInfo(
                    pathId, byteStart, byteSize, typeId, types.getOrNull(typeId)?.classId
                )
            }

            // Script-type records precede external references in SerializedFile metadata.
            if (version >= 11) {
                val scriptTypeCount = cursor.i32()
                require(scriptTypeCount in 0..MAX_TYPES) { "Invalid script type count" }
                repeat(scriptTypeCount) {
                    cursor.i32()
                    if (version >= 17) cursor.i64() else cursor.i32().toLong()
                }
            }
            val externalCount = cursor.i32()
            require(externalCount in 0..MAX_TYPES) { "Invalid external reference count: $externalCount" }
            val externalReferences = ArrayList<SerializedExternalReference>(externalCount)
            repeat(externalCount) {
                cursor.cString(4096)
                val guid = cursor.bytes(16).toHex()
                val externalType = cursor.i32()
                val path = cursor.cString(16 * 1024)
                externalReferences += SerializedExternalReference(guid, externalType, path)
            }

            SerializedFileHeader(
                metadataSize, fileSize, version, dataOffset, endian, unityVersion, platform,
                typeTreeEnabled, headerSize, types, objects, true, null, externalReferences
            )
        } catch (error: Exception) {
            SerializedFileHeader(
                metadataSize, fileSize, version, dataOffset, endian, unityVersion, platform,
                typeTreeEnabled, headerSize, emptyList(), emptyList(), false,
                error.message ?: "Metadata parsing failed"
            )
        }
    }

    private fun readBlobTypeTree(cursor: MetaCursor): List<SerializedTypeTreeNode> {
        val count = cursor.i32()
        val stringSize = cursor.i32()
        require(count in 0..MAX_TREE_NODES && stringSize in 0..MAX_METADATA_BYTES) {
            "Invalid TypeTree dimensions"
        }
        data class RawNode(
            val level: Int, val typeOffset: Long, val nameOffset: Long,
            val byteSize: Int, val index: Int, val meta: Int
        )
        val raw = ArrayList<RawNode>(count)
        repeat(count) {
            cursor.u16() // node version
            val level = cursor.u8()
            cursor.u8() // type flags
            val typeOffset = cursor.u32()
            val nameOffset = cursor.u32()
            val byteSize = cursor.i32()
            val index = cursor.i32()
            val meta = cursor.i32()
            cursor.i64() // reference type hash; 8 bytes in format versions 19-22
            raw += RawNode(level, typeOffset, nameOffset, byteSize, index, meta)
        }
        val strings = cursor.bytes(stringSize)
        return raw.map { node ->
            SerializedTypeTreeNode(
                node.level,
                resolveTypeTreeString(node.typeOffset, strings),
                resolveTypeTreeString(node.nameOffset, strings),
                node.byteSize, node.index, node.meta
            )
        }
    }

    private fun resolveTypeTreeString(offset: Long, local: ByteArray): String {
        if (offset and 0x80000000L != 0L) {
            return COMMON_STRINGS[offset and 0x7fffffffL] ?: "common#${offset and 0x7fffffffL}"
        }
        val start = offset.toInt()
        if (start !in local.indices) return "?"
        var end = start
        while (end < local.size && local[end].toInt() != 0) end++
        return local.copyOfRange(start, end).toString(Charsets.UTF_8)
    }

    private val COMMON_STRINGS = mapOf(
        0L to "AABB", 5L to "AnimationClip", 15L to "AnimationCurve",
        31L to "Array", 37L to "Base", 42L to "BitField",
        51L to "bool", 56L to "char", 61L to "Color",
        67L to "Component", 77L to "data", 82L to "double",
        89L to "float", 95L to "GameObject", 106L to "Generic Mono",
        119L to "int", 123L to "list", 128L to "long long",
        138L to "m_ByteSize", 149L to "m_Curve", 157L to "m_EditorClassIdentifier",
        183L to "m_Enabled", 193L to "m_GameObject", 206L to "m_Name",
        213L to "m_ObjectHideFlags", 233L to "m_Script", 242L to "m_String",
        252L to "m_Type", 259L to "MonoBehaviour", 273L to "MonoScript",
        284L to "PPtr<Component>", 300L to "PPtr<GameObject>",
        317L to "PPtr<Material>", 333L to "PPtr<MonoBehaviour>",
        353L to "PPtr<Object>", 368L to "PPtr<Prefab>",
        382L to "PPtr<Sprite>", 396L to "PPtr<Texture>",
        410L to "Prefab", 417L to "Quaternion", 428L to "Rect",
        433L to " int", 438L to " short", 445L to "Size",
        450L to "SInt16", 458L to "SInt32", 466L to "SInt64",
        474L to "SInt8", 481L to "staticvector", 494L to "string",
        501L to "TextAsset", 511L to "Texture", 519L to "Transform",
        530L to "TypelessData", 543L to "UInt16", 551L to "UInt32",
        559L to "UInt64", 567L to "UInt8", 574L to "unsigned int",
        587L to "unsigned long long", 607L to "vector", 614L to "Vector2",
        623L to "Vector3", 632L to "Vector4"
    )

    /** Copies one object's raw serialized bytes directly to the destination stream. */
    fun copyObjectData(
        input: InputStream,
        output: java.io.OutputStream,
        header: SerializedFileHeader,
        objectInfo: SerializedObjectInfo
    ) {
        require(header.metadataParsed) { "SerializedFile metadata was not parsed successfully" }
        require(objectInfo.byteSize in 0..(512L * 1024 * 1024)) { "Object is too large to export safely" }
        var toSkip = header.dataOffset + objectInfo.byteStart
        require(toSkip >= 0) { "Invalid object offset" }
        while (toSkip > 0) {
            val skipped = input.skip(toSkip)
            if (skipped > 0) {
                toSkip -= skipped
            } else {
                if (input.read() < 0) error("Unexpected end of SerializedFile before object data")
                toSkip--
            }
        }
        var remaining = objectInfo.byteSize
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) error("Unexpected end of SerializedFile while exporting object")
            if (read == 0) continue
            output.write(buffer, 0, read)
            remaining -= read
        }
        output.flush()
    }

    private fun readAtMost(input: InputStream, maximum: Int): ByteArray {
        if (maximum <= 0) return ByteArray(0)
        val out = ByteArrayOutputStream(minOf(maximum, 8192))
        val buffer = ByteArray(8192)
        while (out.size() < maximum) {
            val n = input.read(buffer, 0, minOf(buffer.size, maximum - out.size()))
            if (n < 0) break
            if (n == 0) continue
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private class MetaCursor(
        private val data: ByteArray,
        private val littleEndian: Boolean,
        start: Int = 0,
        private val limit: Int = data.size
    ) {
        var position: Int = start
            private set

        private fun requireBytes(count: Int) {
            require(count >= 0 && position.toLong() + count <= limit.toLong()) {
                "Unexpected end of SerializedFile metadata at offset $position"
            }
        }
        fun u8(): Int { requireBytes(1); return data[position++].toInt() and 0xff }
        fun u16(): Int {
            val a = u8(); val b = u8()
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }
        fun i16(): Int {
            val value = u16()
            return if (value and 0x8000 != 0) value - 0x10000 else value
        }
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
        fun cString(maxLength: Int): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val value = u8()
                if (value == 0) break
                out.write(value)
                require(out.size() <= maxLength) { "SerializedFile string exceeds limit" }
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
        fun bytes(count: Int): ByteArray {
            requireBytes(count)
            return data.copyOfRange(position, position + count).also { position += count }
        }
        fun skip(count: Int) { requireBytes(count); position += count }
        fun align(alignment: Int) {
            val next = (position + alignment - 1) and (alignment - 1).inv()
            skip(next - position)
        }
    }
}
