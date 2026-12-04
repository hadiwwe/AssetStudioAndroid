package com.assetstudio.unity

enum class FileKind { APK, ASSET_BUNDLE, UNITY_ASSETS, RESOURCE, OBB, ZIP, FOLDER, UNKNOWN }

fun classifyAsset(name: String): FileKind {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") -> FileKind.APK
        lower.endsWith(".obb") -> FileKind.OBB
        lower.endsWith(".assets") -> FileKind.UNITY_ASSETS
        lower.endsWith(".resource") -> FileKind.RESOURCE
        lower.endsWith(".bundle") || lower.endsWith(".ab") -> FileKind.ASSET_BUNDLE
        lower.endsWith(".zip") -> FileKind.ZIP
        else -> FileKind.UNKNOWN
    }
}
