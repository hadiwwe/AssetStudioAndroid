package com.assetstudio.unity

import java.io.InputStream
import java.util.zip.ZipInputStream

data class ApkScanResult(
    val entryCount: Int,
    val sampleEntries: List<String>,
    val unityCandidates: List<String>,
    val entries: List<String> = sampleEntries
)

object ApkInspector {
    private const val MAX_ENTRIES = 100_000
    private const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024

    private val hints = listOf(
        "assets/bin/data/", "assets/data/", "globalgamemanagers",
        "resources.assets", ".assets", ".bundle", ".ab"
    )

    fun inspect(
        input: InputStream,
        sampleLimit: Int = 250,
        entryLimit: Int = 5_000,
        candidateLimit: Int = 2_000
    ): ApkScanResult {
        val samples = ArrayList<String>()
        val entries = ArrayList<String>()
        val candidates = ArrayList<String>()
        var count = 0
        var totalBytes = 0L

        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                count++
                require(count <= MAX_ENTRIES) { "APK contains too many entries" }
                if (!entry.isDirectory) {
                    val name = entry.name
                    if (samples.size < sampleLimit) samples += name
                    if (entries.size < entryLimit) entries += name
                    if (hints.any { name.lowercase().contains(it) } && candidates.size < candidateLimit) {
                        candidates += name
                    }

                    var entryBytes = 0L
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        entryBytes += read
                        totalBytes += read
                        require(entryBytes <= MAX_ENTRY_BYTES && totalBytes <= MAX_TOTAL_BYTES) {
                            "APK expanded data exceeds scan safety limits"
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return ApkScanResult(count, samples, candidates, entries)
    }
}
