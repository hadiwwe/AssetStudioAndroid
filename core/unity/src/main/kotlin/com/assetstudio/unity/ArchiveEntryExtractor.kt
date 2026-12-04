package com.assetstudio.unity

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Streams a single named entry from APK/ZIP/OBB without extracting the archive to storage. */
object ArchiveEntryExtractor {
    private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    private const val MAX_ENTRIES = 100_000

    fun readEntry(input: InputStream, entryName: String): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        copyEntry(input, entryName, output)
        return output.toByteArray()
    }

    fun copyEntry(input: InputStream, entryName: String, output: OutputStream): Long {
        require(entryName.isNotBlank()) { "Archive entry name is empty" }
        ZipInputStream(input.buffered()).use { zip ->
            var scanned = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                scanned++
                require(scanned <= MAX_ENTRIES) { "Archive contains too many entries" }
                if (!entry.isDirectory && entry.name == entryName) {
                    var total = 0L
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        total += count
                        require(total <= MAX_ENTRY_BYTES) { "Archive entry exceeds export size limit" }
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                    return total
                }
                zip.closeEntry()
            }
        }
        error("Archive entry not found: $entryName")
    }
}
