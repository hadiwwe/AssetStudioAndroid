# .NET for Android migration

The Android-facing C# projects live in:

- `AssetStudio.AndroidApp`: native .NET for Android application shell.
- `AssetStudio.AndroidBridge`: Android document access and platform boundary.
- `AssetStudio.Android.Imaging`: Android-targeted texture decoding and PNG encoding.
- `third_party/assetstudio`: pinned upstream AssetStudio C# source (Git submodule).

## Upstream source

- Repository: https://github.com/Razviar/assetstudio
- Pinned revision: `3b362f61546340ea226a6724081a3a16ceeb414b`
- License: MIT (retain the upstream license and notices when redistributing).

The desktop GUI, CLI host, Windows FBX native projects, and Windows-specific
texture decoder package are not referenced by the Android host.

## Android document import and inspection

`AndroidAssetImportService` copies selected Storage Access Framework URIs
into app-private cache, then passes those staged paths to upstream
`AssetsManager.LoadFiles`. The returned session owns the manager and staged
files. Dispose it after browsing/exporting to close readers and clear cache.

The host supports multi-file import, an object list, type-specific export
names, and Storage Access Framework output. Texture2D payloads are decoded
using upstream AssetStudio conversion sources and encoded as PNG. The decoder
is linked into the Android imaging project without the Windows utility host,
FBX wrapper, or Windows native decoder package. Unsupported formats return a
clear error instead of a misleading image.

AudioClip payloads are exported in their matching encoded format where known.
PCM and other raw codecs are not transcoded to WAV. Mesh objects are exported
as OBJ with vertex positions, UV0, normals, and validated triangle indices;
invalid or incomplete geometry is reported instead of silently producing an
empty model. External-reference matching normalizes path separators and
compares imported basenames to reduce false unresolved-dependency reports.
If an import fails partway through parsing, the partially initialized
AssetStudio manager is cleared before staged cache files are removed.

Game-specific profiles, persistent URI permissions, and large-file streaming
remain follow-up work.

## Build without creating an APK

Install the .NET 10 SDK and Android workload, then run:

```sh
dotnet workload install android
dotnet build dotnet/AssetStudio.AndroidApp/AssetStudio.AndroidApp.csproj --configuration Release -p:AndroidBuildApplicationPackage=false
```

The app project explicitly disables Android package generation for this
development build. No APK or AAB is produced by this workflow.
