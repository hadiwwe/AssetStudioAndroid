package com.assetstudio.unity

/**
 * Writes decoded Unity TypeTree values as readable JSON.
 * Binary fields are represented by their size instead of expanding large blobs.
 */
object UnityObjectJsonExporter {
    private const val MAX_OUTPUT_CHARS = 16 * 1024 * 1024
    private const val MAX_COLLECTION_ITEMS = 100_000

    fun export(fields: Map<String, Any?>, className: String): String {
        val out = StringBuilder()
        out.append("{\n  \"class\": ")
        appendString(out, className)
        out.append(",\n  \"fields\": ")
        appendValue(out, fields, 1)
        out.append("\n}\n")
        require(out.length <= MAX_OUTPUT_CHARS) { "JSON output exceeds the safe size limit" }
        return out.toString()
    }

    private fun appendValue(out: StringBuilder, value: Any?, depth: Int) {
        require(depth <= 64) { "Object nesting is too deep to export" }
        when (value) {
            null -> out.append("null")
            is String -> appendString(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Byte, is Short, is Int, is Long -> out.append(value.toString())
            is ULong -> out.append('"').append(value.toString()).append('"')
            is Float -> if (value.isFinite()) out.append(value) else out.append("null")
            is Double -> if (value.isFinite()) out.append(value) else out.append("null")
            is ByteArray -> {
                out.append("{\"\$binary\": true, \"length\": ").append(value.size).append('}')
            }
            is Map<*, *> -> {
                require(value.size <= MAX_COLLECTION_ITEMS) { "Object has too many fields to export" }
                out.append('{')
                val entries = value.entries
                entries.forEachIndexed { index, entry ->
                    if (index > 0) out.append(',')
                    out.append('\n').append("  ".repeat(depth + 1))
                    appendString(out, entry.key?.toString() ?: "null")
                    out.append(": ")
                    appendValue(out, entry.value, depth + 1)
                    require(out.length <= MAX_OUTPUT_CHARS) { "JSON output exceeds the safe size limit" }
                }
                if (entries.isNotEmpty()) out.append('\n').append("  ".repeat(depth))
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                val iterator = value.iterator()
                var count = 0
                while (iterator.hasNext() && count < MAX_COLLECTION_ITEMS) {
                    if (count > 0) out.append(',')
                    out.append('\n').append("  ".repeat(depth + 1))
                    appendValue(out, iterator.next(), depth + 1)
                    count++
                    require(out.length <= MAX_OUTPUT_CHARS) { "JSON output exceeds the safe size limit" }
                }
                if (iterator.hasNext()) error("Array has too many elements to export")
                if (count > 0) out.append('\n').append("  ".repeat(depth))
                out.append(']')
            }
            else -> appendString(out, value.toString())
        }
    }

    private fun appendString(out: StringBuilder, value: String) {
        out.append('"')
        value.forEachIndexed { index, ch ->
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
            }
            if (index % 4096 == 0) require(out.length <= MAX_OUTPUT_CHARS) { "JSON output exceeds the safe size limit" }
        }
        out.append('"')
        require(out.length <= MAX_OUTPUT_CHARS) { "JSON output exceeds the safe size limit" }
    }
}
