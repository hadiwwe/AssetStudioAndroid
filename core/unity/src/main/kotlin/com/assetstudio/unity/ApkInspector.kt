package com.assetstudio.unity

import java.io.InputStream
import java.util.zip.ZipInputStream

data class ApkScanResult(val entryCount:Int,val sampleEntries:List<String>,val unityCandidates:List<String>)
object ApkInspector {
    private val hints=listOf("assets/bin/data/","assets/data/","globalgamemanagers","resources.assets",".assets",".bundle",".ab")
    fun inspect(input:InputStream,sampleLimit:Int=250):ApkScanResult {
        val samples=ArrayList<String>(); val candidates=ArrayList<String>(); var count=0
        ZipInputStream(input.buffered()).use { zip ->
            while(true) {
                val entry=zip.nextEntry ?: break; count++
                if(samples.size<sampleLimit) samples+=entry.name
                if(hints.any{entry.name.lowercase().contains(it)} && candidates.size<sampleLimit) candidates+=entry.name
                zip.closeEntry()
            }
        }
        return ApkScanResult(count,samples,candidates)
    }
}
