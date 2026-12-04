# AssetStudio Android

Android-first Unity asset inspection project inspired by desktop AssetStudio.

## Current implementation

- Dark Jetpack Compose interface with Android document picker.
- Multi-file import and recursive folder scanning, including nested directories and non-Unity files.
- APK, ZIP and OBB archive listing, nested entry inspection, and individual entry export without manually extracting the whole archive.
- UnityFS format 6-8 reader with uncompressed, LZ4/LZ4HC and LZMA block decompression.
- SerializedFile header parsing for format versions 19-22, including legacy and modern 64-bit headers.
- Serialized type metadata, TypeTree nodes and Object table parsing.
- Raw export of individual SerializedFile objects.
- Initial TypeTree-driven TextAsset preview and TXT export.
- Original-file export for inputs that are not recognized by the current parsers.
- Kotlin modules separated into app, domain, Unity parsing and export foundations.

## Current limitations

This is an incremental Android implementation, not yet feature parity with desktop AssetStudio.

- SerializedFile metadata parsing currently supports versions 19-22. Older formats and versions newer than 22 are identified at header level but their object tables are not parsed yet.
- Files built with stripped TypeTrees can show object records, but generic object decoding requires matching type information.
- Texture2D, Sprite, AudioClip, Mesh, Material, Shader, AnimationClip and MonoBehaviour-specific decoders and previewers are not implemented yet.
- External references, SerializeReference registries and full asset dependency resolution are not implemented yet.
- Legacy UnityWeb/UnityRaw containers are not supported.
- Large UnityFS bundles are currently read into bounded memory; a file-backed streaming implementation is still planned.

## Development

APK generation is intentionally manual-only while features are being developed. The GitHub Actions workflow can be started with **Run workflow** when a test build is needed.

Requires JDK 17 and Android SDK platform 35.

    gradle :app:assembleDebug

The debug APK is written to app/build/outputs/apk/debug/app-debug.apk.
