package com.assetstudio.unity

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ZipInspection(
    val entries: List<String>,
    val entryCount: Int,
    val unityCandidates: List<String>,
    val serializedFiles: List<String>,
    val bundles: List<String>
)

object ZipInspector {
    private const val MAX_ENTRIES = 100_000
    private const val MAX_ENTRY_BYTES = 128 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 512 * 1024 * 1024

    fun inspect(input: InputStream): ZipInspection {
        val names = ArrayList<String>()
        val unity = ArrayList<String>()
        val serialized = ArrayList<String>()
        val bundles = ArrayList<String>()
        var count = 0
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                count++
                require(count <= MAX_ENTRIES) { "ZIP contains too many entries" }
                if (!entry.isDirectory) {
                    val name = entry.name
                    names += name
                    val lower = name.lowercase()
                    if (lower.contains("unity") || lower.endsWith(".assets") || lower.endsWith(".resource") ||
                        lower.endsWith(".bundle") || lower.endsWith(".ab")) unity += name

                    val shouldInspect = lower.endsWith(".assets") || lower.endsWith(".asset") ||
                        lower.endsWith(".bundle") || lower.endsWith(".ab") || lower.endsWith(".assetbundle")
                    if (shouldInspect) {
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var entryBytes = 0
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            entryBytes += n
                            total += n
                            require(entryBytes <= MAX_ENTRY_BYTES && total <= MAX_TOTAL_BYTES) {
                                "ZIP expanded data exceeds safety limit"
                            }
                            out.write(buffer, 0, n)
                        }
                        val bytes = out.toByteArray()
                        when {
                            bytes.size >= 7 && bytes.copyOfRange(0, 7).toString(Charsets.US_ASCII) == "UnityFS" ->
                                bundles += name
                            bytes.size >= 16 && looksLikeSerializedFile(bytes) -> serialized += name
                        }
                    } else {
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= MAX_TOTAL_BYTES) { "ZIP expanded data exceeds safety limit" }
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return ZipInspection(names.take(5000), count, unity.distinct().take(2000),
            serialized.distinct().take(2000), bundles.distinct().take(2000))
    }

    private fun looksLikeSerializedFile(bytes: ByteArray): Boolean {
        return runCatching { SerializedFileReader.read(ByteArrayInputStream(bytes)).metadataParsed }.getOrDefault(false)
    }
}
