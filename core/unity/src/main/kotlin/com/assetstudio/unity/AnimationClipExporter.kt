package com.assetstudio.unity

/**
 * Converts an AnimationClip TypeTree map into a stable, human-readable curve document.
 *
 * Unity has several serialized layouts for animation curves. This exporter intentionally
 * preserves each decoded curve record instead of assuming one Unity-version-specific
 * keyframe schema. It adds normalized metadata and separates the known curve families.
 */
object AnimationClipExporter {
    private const val MAX_CURVES_PER_FAMILY = 100_000

    private val curveFamilies = linkedMapOf(
        "position" to listOf("m_PositionCurves", "positionCurves"),
        "rotation" to listOf("m_RotationCurves", "rotationCurves"),
        "compressedRotation" to listOf("m_CompressedRotationCurves", "compressedRotationCurves"),
        "euler" to listOf("m_EulerCurves", "eulerCurves"),
        "scale" to listOf("m_ScaleCurves", "scaleCurves"),
        "float" to listOf("m_FloatCurves", "floatCurves"),
        "pointer" to listOf("m_PPtrCurves", "m_PointerCurves", "pointerCurves")
    )

    fun export(fields: Map<String, Any?>): String {
        val curves = LinkedHashMap<String, Any?>()
        var totalCurves = 0
        curveFamilies.forEach { (family, aliases) ->
            val records: List<*> = aliases.firstNotNullOfOrNull { findNamedValue(fields, it)?.asListOrNull() }
                ?: emptyList<Any?>()
            require(records.size <= MAX_CURVES_PER_FAMILY) { "Animation clip contains too many $family curves" }
            totalCurves += records.size
            curves[family] = records.mapIndexed { index, record -> normalizeCurve(record, index, family == "compressedRotation") }
        }

        val document = linkedMapOf<String, Any?>(
            "format" to "assetstudio-animation-curves-v1",
            "name" to (findNamedValue(fields, "m_Name") as? String).orEmpty(),
            "sampleRate" to findNamedValue(fields, "m_SampleRate"),
            "wrapMode" to findNamedValue(fields, "m_WrapMode"),
            "legacy" to findNamedValue(fields, "m_Legacy"),
            "curveCount" to totalCurves,
            "curves" to curves
        )
        val bindingRanges = decodeBindingRanges(findNamedValue(fields, "m_ClipBindingConstant"))
        if (bindingRanges.isNotEmpty()) document["bindings"] = bindingRanges.map { it.toJson() }
        findNamedValue(fields, "m_AnimationClipSettings")?.let { document["clipSettings"] = it }
        findNamedValue(fields, "m_Events")?.let { document["events"] = it }
        (findNamedValue(fields, "m_StreamedClip") as? Map<*, *>)?.let { streamed ->
            runCatching { AnimationClipStreamDecoder.decodeStreamed(streamed) }
                .onSuccess { decoded ->
                    val frames = decoded.frames.map { frame ->
                        mapOf(
                            "time" to frame.time,
                            "keys" to frame.keys.map { key ->
                                mapOf(
                                    "index" to key.index,
                                    "coefficients" to key.coefficients,
                                    "value" to key.value,
                                    "inSlope" to key.inSlope,
                                    "outSlope" to key.outSlope,
                                    "binding" to bindingRanges.firstOrNull {
                                        key.index in it.startIndex until it.endIndex
                                    }?.toJson()
                                )
                            }
                        )
                    }
                    document["streamedClip"] = mapOf(
                        "curveCount" to decoded.curveCount,
                        "frameCount" to decoded.frames.size,
                        "frames" to frames
                    )
                }
                .onFailure {
                    document["streamedClipDecodeError"] = it.message ?: "Unable to decode StreamedClip"
                }
        }
        (findNamedValue(fields, "m_DenseClip") as? Map<*, *>)?.let { dense ->
            runCatching { AnimationClipStreamDecoder.decodeDense(dense) }
                .onSuccess { decoded ->
                    val boundCurves = bindingRanges.map { binding ->
                        binding.toJson() + mapOf(
                            "frames" to decoded.frames.map { frame ->
                                frame.drop(binding.startIndex).take(binding.dimension)
                            }
                        )
                    }
                    document["denseClip"] = mapOf(
                        "frameCount" to decoded.frameCount,
                        "curveCount" to decoded.curveCount,
                        "sampleRate" to decoded.sampleRate,
                        "beginTime" to decoded.beginTime,
                        "frames" to decoded.frames,
                        "boundCurves" to boundCurves
                    )
                }
                .onFailure {
                    document["denseClipDecodeError"] = it.message ?: "Unable to decode DenseClip"
                }
        }
        findNamedValue(fields, "m_ConstantClip")?.let { constant ->
            runCatching { decodeConstantClip(constant, fields, bindingRanges) }
                .onSuccess { document["constantClip"] = it }
                .onFailure {
                    document["constantClipDecodeError"] = it.message ?: "Unable to decode ConstantClip"
                }
        }
        return UnityObjectJsonExporter.export(document, "AnimationClip")
    }

    private fun decodeConstantClip(
        value: Any?,
        fields: Map<String, Any?>,
        bindings: List<BindingRange>
    ): Map<String, Any?> {
        val constant = value as? Map<*, *> ?: error("ConstantClip is not a map")
        val data = when (val raw = constant["data"] ?: constant["m_Data"]) {
            is List<*> -> raw.map { (it as? Number)?.toFloat() ?: error("ConstantClip value is not numeric") }
            is FloatArray -> raw.toList()
            else -> error("ConstantClip data array is missing")
        }
        require(data.all { it.isFinite() }) { "ConstantClip contains non-finite values" }
        val streamed = findNamedValue(fields, "m_StreamedClip") as? Map<*, *>
        val dense = findNamedValue(fields, "m_DenseClip") as? Map<*, *>
        val acl = findNamedValue(fields, "m_ACLClip") as? Map<*, *>
        fun count(map: Map<*, *>?, vararg names: String): Long =
            names.firstNotNullOfOrNull { (map?.get(it) as? Number)?.toLong() } ?: 0L
        val streamCount = count(streamed, "curveCount", "m_CurveCount")
        val denseCount = count(dense, "m_CurveCount", "curveCount")
        val aclCount = count(acl, "m_CurveCount", "curveCount")
        val baseIndex = aclCount + streamCount + denseCount
        require(baseIndex <= Int.MAX_VALUE) { "ConstantClip binding offset is too large" }
        val frameCount = count(dense, "m_FrameCount", "frameCount")
        val sampleRate = ((dense?.get("m_SampleRate") ?: dense?.get("sampleRate")) as? Number)?.toFloat() ?: 0f
        val denseEnd = if (sampleRate > 0f) frameCount.toFloat() / sampleRate else 0f
        val streamedFrames = streamed?.let {
            runCatching { AnimationClipStreamDecoder.decodeStreamed(it).frames }.getOrNull()
        }.orEmpty()
        val streamedEnd = if (streamedFrames.size > 1) streamedFrames[streamedFrames.lastIndex - 1].time else 0f
        val duration = maxOf(denseEnd, streamedEnd)
        val curves = bindings.mapNotNull { binding ->
            val start = maxOf(binding.startIndex.toLong(), baseIndex)
            val end = minOf(binding.endIndex.toLong(), baseIndex + data.size)
            if (start >= end) return@mapNotNull null
            val offset = (start - baseIndex).toInt()
            val length = (end - start).toInt()
            val values = data.subList(offset, offset + length)
            mapOf(
                "binding" to binding.toJson(),
                "start" to mapOf("time" to 0f, "values" to values),
                "end" to mapOf("time" to duration, "values" to values)
            )
        }
        return mapOf(
            "dataCount" to data.size,
            "duration" to duration,
            "curves" to curves
        )
    }

    private fun normalizeCurve(value: Any?, index: Int, decodePacked: Boolean): Map<String, Any?> {
        val record = value as? Map<*, *> ?: return mapOf("index" to index, "value" to value)
        val result = LinkedHashMap<String, Any?>()
        result["index"] = index
        listOf("m_Path", "path", "attribute", "m_Attribute", "classID", "m_ClassID", "script", "m_Script")
            .forEach { key -> record[key]?.let { result[key] = it } }
        val curveData = record["curve"] ?: record["m_Curve"]
        if (curveData != null) {
            result["curve"] = curveData
            val keys = findNamedValue(curveData, "m_Curve") ?: findNamedValue(curveData, "curve")
            if (keys is List<*>) result["keyframeCount"] = keys.size
        }
        if (decodePacked) {
            result["decodedPacked"] = decodeCompressedCurve(record)
        }
        // Keep unknown version-specific fields: they can contain binding and tangent metadata.
        record.forEach { (key, fieldValue) ->
            val name = key?.toString() ?: return@forEach
            if (name !in result && name !in setOf("curve", "m_Curve")) result[name] = fieldValue
        }
        return result
    }

    private data class BindingRange(
        val startIndex: Int,
        val dimension: Int,
        val pathHash: Long?,
        val attribute: Long?,
        val typeId: Long?,
        val customType: Long?,
        val isPPtrCurve: Long?,
        val isIntCurve: Long?,
        val script: Any?
    ) {
        val endIndex: Int get() = startIndex + dimension
        fun toJson(): Map<String, Any?> = linkedMapOf(
            "startIndex" to startIndex, "dimension" to dimension, "pathHash" to pathHash,
            "attribute" to attribute, "typeID" to typeId, "customType" to customType,
            "isPPtrCurve" to isPPtrCurve, "isIntCurve" to isIntCurve, "script" to script
        )
    }

    private fun decodeBindingRanges(value: Any?): List<BindingRange> {
        val root = value as? Map<*, *> ?: return emptyList()
        val raw = root["genericBindings"] ?: root["m_GenericBindings"]
        val records = when (raw) {
            is List<*> -> raw
            is Map<*, *> -> (raw["data"] ?: raw["Array"]) as? List<*> ?: emptyList<Any?>()
            else -> emptyList()
        }
        var offset = 0
        return records.mapNotNull { item ->
            val binding = item as? Map<*, *> ?: return@mapNotNull null
            fun n(vararg names: String): Long? = names.firstNotNullOfOrNull { name ->
                (binding[name] as? Number)?.toLong()
            }
            val typeId = n("typeID", "typeId", "classID")
            val attribute = n("attribute")
            val dimension = if (typeId == 4L) {
                when (attribute) { 1L, 3L, 4L -> 3; 2L -> 4; else -> 1 }
            } else 1
            val result = BindingRange(
                startIndex = offset,
                dimension = dimension,
                pathHash = n("path"),
                attribute = attribute,
                typeId = typeId,
                customType = n("customType"),
                isPPtrCurve = n("isPPtrCurve"),
                isIntCurve = n("isIntCurve"),
                script = binding["script"]
            )
            offset += dimension
            result
        }
    }

    private fun decodeCompressedCurve(record: Map<*, *>): Map<String, Any?> {
        val decoded = LinkedHashMap<String, Any?>()
        fun packed(name: String): Map<*, *>? = record[name] as? Map<*, *>
        runCatching { packed("m_Times")?.let { decoded["quantizedTimes"] = PackedVectorDecoder.decodePackedIntVector(it).values.toList() } }
            .onFailure { decoded["timesDecodeError"] = it.message ?: "Unable to decode packed times" }
        runCatching { packed("m_Values")?.let { decoded["quaternions"] = PackedVectorDecoder.decodePackedQuaternionVector(it).values.map { quaternion -> quaternion.toList() } } }
            .onFailure { decoded["valuesDecodeError"] = it.message ?: "Unable to decode packed quaternions" }
        runCatching { packed("m_Slopes")?.let { decoded["slopes"] = PackedVectorDecoder.decodePackedFloatVector(it).values.toList() } }
            .onFailure { decoded["slopesDecodeError"] = it.message ?: "Unable to decode packed slopes" }
        return decoded
    }

    private fun findNamedValue(value: Any?, name: String): Any? {
        when (value) {
            is Map<*, *> -> {
                if (value.containsKey(name)) return value[name]
                value.values.forEach { child ->
                    val found = findNamedValue(child, name)
                    if (found != null) return found
                }
            }
            is List<*> -> value.forEach { child ->
                val found = findNamedValue(child, name)
                if (found != null) return found
            }
        }
        return null
    }

    private fun Any?.asListOrNull(): List<*>? = when (this) {
        is List<*> -> this
        is Map<*, *> -> (this["data"] as? List<*>) ?: (this["Array"] as? List<*>)
        else -> null
    }
}
