# .NET for Android migration

The new Android host and C# bridge live in:

- `AssetStudio.AndroidApp`: native .NET for Android application shell.
- `AssetStudio.AndroidBridge`: Android document access and platform boundary.
- `third_party/assetstudio`: pinned upstream AssetStudio C# source (Git submodule).

## Upstream source

- Repository: https://github.com/Razviar/assetstudio
- Pinned revision: `3b362f61546340ea226a6724081a3a16ceeb414b`
- License: MIT (retain the upstream license and notices when redistributing).

The desktop GUI, CLI host, and Windows FBX native projects are intentionally
not referenced by the Android host. The parser project is reused as a .NET
library.

## Android document import

`AndroidAssetImportService` copies selected Storage Access Framework URIs
into app-private cache, then passes those staged paths to upstream
`AssetsManager.LoadFiles`. This is the first platform boundary: Android
content URIs are not passed into the path-based desktop parser.

The returned `AndroidAssetSession` owns the manager and staged files. Keep it
alive while inspecting or exporting objects, then call `Dispose()` to close
AssetStudio readers and remove its temporary cache directory.

The initial host currently provides a basic native Android screen, multi-file
document selection, import progress text, and a summary of parsed files and
Unity objects. Game-specific profiles, browsing/export UI, persistent URI
permissions, and streaming large documents remain follow-up work.

## Build without creating an APK

Install the .NET 10 SDK and Android workload, then run:

```sh
dotnet workload install android
dotnet build dotnet/AssetStudio.AndroidApp/AssetStudio.AndroidApp.csproj --configuration Release -p:AndroidBuildApplicationPackage=false
```

The application project explicitly disables Android package generation for
this development build. The repository's older Gradle/Kotlin host remains
untouched until the .NET host reaches feature parity. The APK workflow is
separate and is not part of this migration.
