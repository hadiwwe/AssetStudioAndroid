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
using upstream AssetStudio conversion sources and Android Bitmap PNG
compression. The Android imaging project avoids the Windows utility host,
FBX wrapper, Windows native decoder package, and external desktop imaging
runtime. Unsupported formats return a clear error instead of a misleading image.

AnimationClip objects expose structured JSON summaries for transform, rotation,
scale, Euler, float, and object-reference curve groups, including paths,
keyframe/sample counts, clip settings, and animation events. This is metadata
inspection rather than reconstruction of compressed muscle data into a playable
animation.

AudioClip payloads are exported in their matching encoded format where known.
Valid PCM streams with supported channel/sample-rate/bit-depth metadata are
wrapped in a standard WAV container; malformed PCM frames are rejected rather
than mislabeled. Other compressed codecs remain in their original encoded form. Mesh objects are exported
as OBJ with vertex positions, UV0, normals, validated triangle indices, and
separate OBJ groups for decoded Unity submeshes. Mesh inspection JSON reports all eight UV channel sizes, submesh ranges and
topology, bone-name hashes, bind poses, per-vertex skin weights, and blend-shape
channels, frames, full weights, and delta vertices. Invalid or incomplete geometry is reported instead of silently
producing an empty model. AudioClip inspection JSON reports duration, sample
rate, channels, bit depth, codec, source range, and loading flags. Texture2D
inspection reports dimensions, format, mip settings, streaming-resource range,
and sampler settings. Sprite preview/export crops the sprite's texture rectangle from its atlas rather
than returning the full atlas. Unrotated sprites are supported; sprites packed
with atlas rotation currently return a clear unsupported-format error instead
of exporting a wrongly oriented crop. Sprite inspection reports its rect, pivot,
border, atlas/texture references, packing settings, and secondary textures. External-reference matching normalizes path separators and
compares imported basenames to reduce false unresolved-dependency reports.
If an import fails partway through parsing, the partially initialized
AssetStudio manager is cleared before staged cache files are removed.

Large Mesh inspection is serialized off the Android UI thread to avoid blocking
interaction while skinning and blend-shape metadata is collected.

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


APK packaging note: the CI workflow applies Android signing explicitly with `apksigner` and verifies the signature before publishing the artifact.
