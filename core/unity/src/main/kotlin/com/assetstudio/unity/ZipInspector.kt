package com.assetstudio.unity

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
    private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024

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
                    val isUnityCandidate = lower.contains("unity") ||
                        lower.endsWith(".assets") || lower.endsWith(".resource") ||
                        lower.endsWith(".bundle") || lower.endsWith(".ab")
                    if (isUnityCandidate) unity += name

                    val counted = CountingInputStream(zip)
                    if (lower.endsWith(".bundle") || lower.endsWith(".ab") ||
                        lower.endsWith(".assetbundle")) {
                        val signature = readAtMost(counted, 7)
                        if (signature.size == 7 &&
                            signature.toString(Charsets.US_ASCII) == "UnityFS") {
                            bundles += name
                        }
                    } else if (lower.endsWith(".assets") || lower.endsWith(".asset")) {
                        val parsed = runCatching {
                            SerializedFileReader.read(counted).metadataParsed
                        }.getOrDefault(false)
                        if (parsed) serialized += name
                    }

                    drain(counted)
                    require(counted.bytesRead <= MAX_ENTRY_BYTES) {
                        "ZIP entry exceeds expanded scan limit: $name"
                    }
                    total += counted.bytesRead
                    require(total <= MAX_TOTAL_BYTES) { "ZIP expanded data exceeds scan limit" }
                }
                zip.closeEntry()
            }
        }
        return ZipInspection(
            names.take(5000), count, unity.distinct().take(2000),
            serialized.distinct().take(2000), bundles.distinct().take(2000)
        )
    }

    private fun readAtMost(input: InputStream, maximum: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(maximum)
        val buffer = ByteArray(maximum)
        while (out.size() < maximum) {
            val read = input.read(buffer, 0, maximum - out.size())
            if (read < 0) break
            if (read > 0) out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun drain(input: InputStream) {
        val buffer = ByteArray(64 * 1024)
        while (input.read(buffer) >= 0) Unit
    }

    private class CountingInputStream(private val source: InputStream) : InputStream() {
        var bytesRead: Long = 0
            private set

        override fun read(): Int {
            val value = source.read()
            if (value >= 0) bytesRead++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(buffer, offset, length)
            if (count > 0) bytesRead += count
            return count
        }
    }
}
