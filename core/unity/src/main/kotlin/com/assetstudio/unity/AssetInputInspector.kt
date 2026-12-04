package com.assetstudio.unity

import java.io.BufferedInputStream
import java.io.InputStream

object AssetInputInspector {
    fun inspect(displayName:String,input:InputStream):UnityInspection = when {
        displayName.endsWith(".apk",true) -> ApkInspector.inspect(input).let { UnityInspection.Apk(it.sampleEntries,it.entryCount,it.unityCandidates) }
        displayName.endsWith(".bundle",true) || displayName.endsWith(".ab",true) || displayName.endsWith(".assetbundle",true) -> UnityInspection.UnityFs(UnityFsReader.read(BufferedInputStream(input)))
        else -> UnityInspection.Unknown("Unsupported input type or UnityFS signature not detected.")
    }
}
