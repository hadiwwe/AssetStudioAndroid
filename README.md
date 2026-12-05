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
- Typed classification for Texture2D, Sprite, AudioClip, Mesh, Material, Shader and MonoBehaviour objects, with TypeTree field/schema inspection in the Android UI.
- SerializedFile script-type table and External References table parsing, including GUID, type and referenced path display.
- TypeTree-driven object field decoding for Texture2D, Sprite, AudioClip, Mesh, Material, Shader and MonoBehaviour, with an in-app values view.
- Extraction of embedded Texture2D image-data and AudioClip audio-data byte arrays from TypeTree fields.
- Parsing of Unity streamed-resource metadata (`m_StreamData`, `m_Resource`, `m_ExternalResources`) including resource path, offset and size; DATA and MIPS can read imported companion `.resS` / `.resource` files when a unique match is available.
- In-app preview for embedded PNG, JPEG and WebP Texture2D payloads when their encoded bytes are present.
- Selection and batch export of supported Texture2D mip levels as individual PNG files in a ZIP archive.
- Native ASTC Texture2D decoding through Arm astcenc 5.4.0: Unity ASTC LDR, sRGB and HDR payloads (4x4 through 12x12) can be decoded to PNG for preview/export. HDR preview/export is tone-mapped by clamping to SDR. ASTC mip levels can also be exported losslessly as standard `.astc` containers in a ZIP.
- Basic detection of already-encoded PNG/JPEG/WebP, Ogg/WAV/MP3/FLAC and DDS payload signatures when available.
- Original-file export for inputs that are not recognized by the current parsers.
- Kotlin modules separated into app, domain, Unity parsing and export foundations.

## Current limitations

This is an incremental Android implementation, not yet feature parity with desktop AssetStudio.

- SerializedFile metadata parsing currently supports versions 19-22. Older formats and versions newer than 22 are identified at header level but their object tables are not parsed yet.
- Files built with stripped TypeTrees can show object records, but generic object decoding requires matching type information.
- Texture2D embedded image bytes can be extracted and PNG/JPEG/WebP payloads previewed. Sprite can follow same-file and imported external-file texture PPtrs and extract that Texture2D payload, including a companion streamed resource; references to streamed-resource nodes available only inside an unopened bundle are not resolved. Imported companion `.resS` / `.resource` files can be resolved by exact resource filename, or by extension only when exactly one matching companion file was imported; ambiguous matches are rejected. Unity TextureFormat DXT1 (10), DXT5 (12), ETC1 RGB (34), ETC2 RGB (45), ETC2 RGB8A1 punch-through alpha (46), and ETC2 RGBA8 (47) payloads can be decoded to PNG for preview/export. ETC2 RGB supports individual, differential, T, H and Planar modes; RGB8A1 supports differential, T, H and Planar modes with punch-through transparency and its format-specific differential modifier mapping; RGBA8 includes EAC alpha decoding. ASTC LDR, sRGB and HDR pixel decompression uses the Arm astcenc 5.4.0 codec built as a decompressor-only native library for Android. The current PNG preview path is capped at 8 million pixels; HDR values are clamped to SDR for PNG output, so this is not a lossless HDR export. Raw ASTC mip levels remain available as standard `.astc` containers in a ZIP. Other GPU formats and platform-specific swizzles remain unsupported. Supported DXT/ETC 4x4 block formats can decode individual mip levels and batch-export all advertised mip levels as PNG files in a ZIP archive. PNG scanlines are streamed through the deflater to avoid a second full-size raw-image buffer, and decoding is capped at 16 million pixels for mobile memory safety.
- AudioClip embedded byte payloads can be extracted, but Unity codec/container decompression and playback-ready conversion are not implemented yet.
- Mesh objects support an initial Wavefront OBJ exporter for triangle submeshes with interleaved VertexData streams, Float32/Float16 and common normalized/integer formats, 16/32-bit indices, positions, normals and UV0. Unsupported layouts/topologies fail explicitly; material assignment, skinning, blend shapes and GLTF are not implemented.
- Material, Shader and MonoBehaviour expose decoded TypeTree field values and bounded JSON export where the schema is supported; binary fields are represented by their byte lengths. AnimationClip has a dedicated CURVES JSON export that separates position, rotation, compressed rotation, Euler, scale, float and object-pointer curve families, preserves version-specific curve/keyframe fields, and includes clip metadata and events. Packed integer, float and quaternion vectors are decoded; StreamedClip frames and tangent estimates, DenseClip sample frames, generic binding ranges, and ConstantClip start/end samples are exported when their TypeTree fields are available. This is structured curve data, not yet a playable animation or FBX/GLTF reconstruction. Complete Unity-specific material property, shader-program and script-type interpretation is still pending.
- External References are parsed and displayed. PPtr resolution supports local objects and imported external SerializedFiles through one-based external-reference indices and exact, unambiguous filename matching; Sprite can use this resolver to locate a Texture2D in another imported file. Full GUID-based asset identity, general dependency graph visualization, nested unopened-bundle references and SerializeReference registries are not implemented yet.
- Legacy UnityWeb/UnityRaw containers are not supported.
- Large UnityFS bundles are currently read into bounded memory; a file-backed streaming implementation is still planned.

## FoxCoder .NET Android port (separate project)

The complete public source snapshot from [FoxCoderGit/assetstudio-android](https://github.com/FoxCoderGit/assetstudio-android) is vendored at `upstream/assetstudio-android/`. It is kept separate from this repository's Kotlin/Jetpack Compose implementation; it has **not** been merged into or substituted for the Kotlin app.

- Imported upstream source: 293 files, including AssetStudio 0.16.47, the .NET Android app, and native texture decoder libraries for arm64-v8a and x86_64.
- Imported upstream revision: see [FOXCODER_SOURCE_COMMIT.txt](upstream/FOXCODER_SOURCE_COMMIT.txt).
- Upstream build and feature caveats: [upstream README](upstream/assetstudio-android/README.md), [validation notes](upstream/assetstudio-android/VALIDATION.md), and [attribution](upstream/assetstudio-android/NOTICE.md).
- Minimum Android API: 24. The generated APK package ID is `com.codebyfox.assetstudio.dotnet`.

### Build and download the FoxCoder APK

The **Import complete FoxCoder Android source** workflow checks out the latest upstream `main`, imports the complete source snapshot, builds a Debug APK with .NET 10 / Android workload, verifies its APK signature, and uploads the APK artifact. It can also be started manually from **Actions → Import complete FoxCoder Android source → Run workflow**.

A separate **Build AssetStudio Android APK** workflow rebuilds from the already-imported local snapshot without fetching upstream. Both workflows upload an `AssetStudio-Android-APK` artifact containing signed and unsigned APKs. Use the **signed** APK for installation. Workflow artifacts are temporary and expire after 14 days.

The current verified build completed successfully on 2026-12-05. The signed APK was produced and its signature verification passed in CI. Runtime testing on a physical Android device or emulator has not yet been performed.

**Important upstream limitations:** this is an experimental port, not feature parity with desktop AssetStudio. Only arm64-v8a and x86_64 native decoder libraries are included. Some Unity formats and optional FBX/FMOD operations may be unavailable. The upstream README also documents separate SixLabors licensing requirements for Release builds and a dependency security advisory; do not treat this Debug build as a production-ready distribution.

### Build this repository's Kotlin app

Requires JDK 17, Android SDK platform 35, Android NDK 27.2.12479018 and CMake 3.22.1. The ASTC codec is fetched at the pinned Arm astc-encoder 5.4.0 tag during native configuration and is licensed under Apache-2.0.

    gradle :app:assembleDebug

The Kotlin app's debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
