package com.assetstudio.unity

import java.io.BufferedInputStream
import java.io.InputStream

object AssetInputInspector {
    fun inspect(displayName: String, input: InputStream): UnityInspection = when {
        displayName.endsWith(".apk", true) ->
            ApkInspector.inspect(input).let { UnityInspection.Apk(it.sampleEntries, it.entryCount, it.unityCandidates) }
        displayName.endsWith(".zip", true) || displayName.endsWith(".obb", true) ->
            UnityInspection.Zip(ZipInspector.inspect(input))
        displayName.endsWith(".bundle", true) || displayName.endsWith(".ab", true) ||
            displayName.endsWith(".assetbundle", true) ->
            UnityInspection.UnityFs(UnityFsReader.read(BufferedInputStream(input)))
        displayName.endsWith(".assets", true) || displayName.endsWith(".asset", true) ->
            UnityInspection.Serialized(SerializedFileReader.read(input))
        else -> {
            val buffered = input.buffered()
            buffered.mark(16)
            val signature = ByteArray(7)
            val count = buffered.read(signature)
            buffered.reset()
            if (count == 7 && signature.toString(Charsets.US_ASCII) == "UnityFS") {
                UnityInspection.UnityFs(UnityFsReader.read(buffered))
            } else {
                val serialized = runCatching { SerializedFileReader.read(buffered) }.getOrNull()
                if (serialized?.metadataParsed == true) UnityInspection.Serialized(serialized)
                else UnityInspection.Unknown("فرمت پشتیبانی‌نشده یا امضای Unity شناسایی نشد.")
            }
        }
    }
}
