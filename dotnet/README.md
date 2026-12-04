# .NET for Android migration

The Android-facing C# bridge lives in `AssetStudio.AndroidBridge`. It references the
upstream AssetStudio parser through the pinned Git submodule at
`third_party/assetstudio`.

## Upstream source

- Repository: https://github.com/Razviar/assetstudio
- Pinned revision: `3b362f61546340ea226a6724081a3a16ceeb414b`
- License: MIT (retain the upstream license and notices when redistributing).

The desktop GUI, CLI host, and Windows FBX native projects are intentionally not
referenced by the Android bridge. The parser project is reused as a .NET library.

## Android document import

`AndroidAssetImportService` copies selected Storage Access Framework URIs into
the app-private cache, then passes those staged paths to upstream
`AssetsManager.LoadFiles`. This is the first platform boundary; it avoids
passing Android content URIs into path-based desktop code.

The returned `AndroidAssetSession` owns the manager and staged files. Keep it
alive while inspecting or exporting objects, then call `Dispose()` to close
AssetStudio readers and remove its temporary cache directory.

The initial bridge selects AssetStudio's normal Unity mode. Game-specific
profiles, persistent permissions, streaming large documents, and Android-native
export destinations remain follow-up work.

## Build the bridge without creating an APK

Install the .NET 10 SDK and Android workload, then run:

```sh
dotnet workload install android
dotnet build dotnet/AssetStudio.AndroidBridge/AssetStudio.AndroidBridge.csproj --configuration Release
```

This is an Android class-library build, not an Android application package build.
The repository's APK workflow remains separate and is not part of this migration.
