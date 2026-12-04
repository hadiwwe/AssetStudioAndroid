# AssetStudio Android

An Android-first Unity asset inspection project inspired by AssetStudio.

## Current scope
- Import APK files, AssetBundles, Unity .assets files and extracted folders through Android's Storage Access Framework.
- Identify common Unity input types.
- Inspect APK ZIP entries for likely Unity data locations.
- Initial UnityFS bundle reader for supported uncompressed and LZ4/LZ4HC blocks.
- Dark Jetpack Compose interface.
- GitHub Actions debug APK build.

## Important limitations
This is an early Android port foundation, not full feature parity with desktop AssetStudio. SerializedFile object parsing, type trees, texture/audio/mesh decoding and export pipelines are still under development. UnityFS LZMA compression is not implemented yet.

## Build
Requires JDK 17 and Android SDK platform 35.

    gradle :app:assembleDebug

The APK is produced at app/build/outputs/apk/debug/app-debug.apk.

## CI
Push to main or run Actions > Android APK > Run workflow. The workflow uploads the debug APK as an artifact.
