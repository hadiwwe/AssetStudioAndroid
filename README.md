# AssetStudio Android

Android-first Unity asset inspection project inspired by AssetStudio.

## Current implementation
- Dark Jetpack Compose interface.
- Android document picker for importing multiple files.
- APK ZIP entry inspection and Unity-related path hints.
- Initial UnityFS metadata and node reader for uncompressed and LZ4/LZ4HC blocks.
- Modular Kotlin project structure and GitHub Actions debug APK workflow.

## Limitations
This is an early port foundation, not feature parity with desktop AssetStudio. SerializedFile object/type-tree parsing, texture/audio/mesh decoding and export pipelines remain to be implemented. UnityFS LZMA and legacy UnityWeb/UnityRaw formats are not supported yet.

## Build
Requires JDK 17 and Android SDK platform 35.

    gradle :app:assembleDebug

The debug APK is written to app/build/outputs/apk/debug/app-debug.apk. Push to main or manually run the Android APK workflow to create a downloadable Actions artifact.
