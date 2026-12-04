package com.assetstudio.unity

/**
 * Shared classification and safe, format-aware export hints for Unity serialized objects.
 *
 * This deliberately does not pretend that compressed Unity texture/audio/mesh payloads
 * are already decoded. It exposes the TypeTree schema and identifies directly usable
 * container payloads so the UI can offer an honest export format.
 */
enum class UnityAssetKind(val label: String, val defaultExtension: String) {
    TEXTURE("Texture2D", "texture.bin"),
    SPRITE("Sprite", "sprite.bin"),
    AUDIO("AudioClip", "audio.bin"),
    MESH("Mesh", "mesh.bin"),
    MATERIAL("Material", "material.json"),
    SHADER("Shader", "shader.bin"),
    MONO_BEHAVIOUR("MonoBehaviour", "behaviour.json"),
    TEXT("TextAsset", "txt"),
    OTHER("Unity Object", "bin")
}

data class UnityAssetDetails(
    val kind: UnityAssetKind,
    val classId: Int?,
    val pathId: Long,
    val byteSize: Long,
    val typeTreeAvailable: Boolean,
    val fieldNames: List<String>,
    val schemaPreview: List<String>,
    val payloadFormat: String? = null,
    val suggestedExtension: String
)

object UnityAssetFeatureSupport {
    private const val MAX_SCHEMA_LINES = 160

    fun kindOf(classId: Int?): UnityAssetKind = when (classId) {
        28 -> UnityAssetKind.TEXTURE
        213 -> UnityAssetKind.SPRITE
        83 -> UnityAssetKind.AUDIO
        43 -> UnityAssetKind.MESH
        21 -> UnityAssetKind.MATERIAL
        48 -> UnityAssetKind.SHADER
        114 -> UnityAssetKind.MONO_BEHAVIOUR
        49 -> UnityAssetKind.TEXT
        else -> UnityAssetKind.OTHER
    }

    fun details(
        header: SerializedFileHeader,
        obj: SerializedObjectInfo,
        type: SerializedTypeInfo?,
        payloadPrefix: ByteArray? = null
    ): UnityAssetDetails {
        val kind = kindOf(obj.classId ?: type?.classId)
        val nodes = type?.typeTree.orEmpty()
        val schema = nodes.take(MAX_SCHEMA_LINES).map { node ->
            "${"  ".repeat(node.level.coerceIn(0, 24))}${node.typeName} ${node.fieldName}".trimEnd()
        }
        val fields = nodes.asSequence()
            .filter { it.level <= 2 && it.fieldName.isNotBlank() }
            .map { it.fieldName }
            .distinct()
            .take(100)
            .toList()
        val format = payloadPrefix?.let(::detectPayloadFormat)
        val ext = when (kind) {
            UnityAssetKind.TEXTURE, UnityAssetKind.SPRITE ->
                format?.takeIf { it in setOf("PNG", "JPEG", "WebP", "KTX", "DDS") }?.let {
                    when (it) { "JPEG" -> "jpg"; else -> it.lowercase() }
                } ?: "texture.bin"
            UnityAssetKind.AUDIO ->
                format?.takeIf { it in setOf("Ogg", "WAV", "MP3", "FLAC") }?.let { if (it == "Ogg") "ogg" else it.lowercase() }
                    ?: "audio.bin"
            UnityAssetKind.TEXT -> "txt"
            UnityAssetKind.MATERIAL, UnityAssetKind.MONO_BEHAVIOUR -> "json"
            else -> kind.defaultExtension
        }
        return UnityAssetDetails(
            kind, obj.classId ?: type?.classId, obj.pathId, obj.byteSize,
            nodes.isNotEmpty(), fields, schema, format, ext
        )
    }

    /** Detects common already-encoded media payloads; raw Unity GPU texture data is not guessed. */
    fun detectPayloadFormat(bytes: ByteArray): String? {
        fun starts(vararg values: Int): Boolean =
            bytes.size >= values.size && values.indices.all { (bytes[it].toInt() and 0xff) == values[it] }
        if (starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return "PNG"
        if (starts(0xff, 0xd8, 0xff)) return "JPEG"
        if (bytes.size >= 12 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP") return "WebP"
        if (bytes.size >= 4 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "OggS") return "Ogg"
        if (bytes.size >= 12 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WAVE") return "WAV"
        if (starts(0x49, 0x44, 0x33) || starts(0xff, 0xfb) || starts(0xff, 0xf3)) return "MP3"
        if (bytes.size >= 4 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "fLaC") return "FLAC"
        if (bytes.size >= 4 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "DDS ") return "DDS"
        if (bytes.size >= 12 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "«\u0001\u0000\u0000") return "KTX"
        return null
    }

    fun exportFileName(obj: SerializedObjectInfo, details: UnityAssetDetails): String =
        "asset_${obj.pathId}_${details.kind.name.lowercase()}.${details.suggestedExtension}"
}
