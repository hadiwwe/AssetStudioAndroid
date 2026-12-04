using Android.Content;
using Android.Database;
using Uri = Android.Net.Uri;
using Android.Provider;
using AssetStudio;

namespace AssetStudio.AndroidBridge;

/// <summary>
/// Stages Android Storage Access Framework documents into app-private storage
/// and passes ordinary file paths to the upstream AssetStudio C# parser.
/// </summary>
public sealed class AndroidAssetImportService
{
    private readonly Context _context;

    public AndroidAssetImportService(Context context)
    {
        ArgumentNullException.ThrowIfNull(context);
        _context = context.ApplicationContext ?? context;
    }

    public AndroidAssetSession LoadUris(
        IEnumerable<Uri> contentUris,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(contentUris);

        var uris = contentUris.ToArray();
        if (uris.Length == 0)
        {
            throw new ArgumentException("At least one Android document URI is required.", nameof(contentUris));
        }

        var cacheRoot = _context.CacheDir?.AbsolutePath
            ?? throw new InvalidOperationException("Android app cache directory is unavailable.");
        var sessionDirectory = Path.Combine(
            cacheRoot,
            "assetstudio",
            Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(sessionDirectory);

        try
        {
            var stagedPaths = new List<string>(uris.Length);
            for (var index = 0; index < uris.Length; index++)
            {
                cancellationToken.ThrowIfCancellationRequested();

                var uri = uris[index]
                    ?? throw new ArgumentException("The URI collection contains a null entry.", nameof(contentUris));
                var displayName = GetDisplayName(uri, index);
                var stagedName = $"{index:D4}_{displayName}";
                var destination = Path.Combine(sessionDirectory, stagedName);

                using var input = _context.ContentResolver?.OpenInputStream(uri)
                    ?? throw new IOException($"Android could not open the selected document: {uri}");
                using var output = new FileStream(
                    destination,
                    FileMode.CreateNew,
                    FileAccess.Write,
                    FileShare.None);

                CopyWithCancellation(input, output, cancellationToken);
                stagedPaths.Add(destination);
            }

            var manager = new AssetsManager
            {
                Game = GameManager.GetGame(GameType.Normal),
                Silent = false,
                SkipProcess = false
            };

            manager.LoadFiles(stagedPaths.ToArray());

            return new AndroidAssetSession(
                manager,
                sessionDirectory,
                stagedPaths,
                manager.assetsFileList
                    .Select(file => new AndroidAssetFileSummary(
                        file.fileName,
                        file.Objects?.Count ?? 0,
                        file.unityVersion))
                    .ToArray());
        }
        catch
        {
            TryDeleteDirectory(sessionDirectory);
            throw;
        }
    }

    private string GetDisplayName(Uri uri, int index)
    {
        string? displayName = null;
        ICursor? cursor = null;

        try
        {
            cursor = _context.ContentResolver?.Query(
                uri,
                new[] { OpenableColumns.DisplayName },
                null,
                null,
                null);

            if (cursor?.MoveToFirst() == true)
            {
                var column = cursor.GetColumnIndex(OpenableColumns.DisplayName);
                if (column >= 0 && !cursor.IsNull(column))
                {
                    displayName = cursor.GetString(column);
                }
            }
        }
        catch
        {
            // Some document providers do not expose display-name metadata.
        }
        finally
        {
            cursor?.Close();
            cursor?.Dispose();
        }

        var safeName = string.IsNullOrWhiteSpace(displayName)
            ? $"document_{index:D4}"
            : Path.GetFileName(displayName.Trim());

        foreach (var invalidCharacter in Path.GetInvalidFileNameChars())
        {
            safeName = safeName.Replace(invalidCharacter, '_');
        }

        return string.IsNullOrWhiteSpace(safeName)
            ? $"document_{index:D4}"
            : safeName;
    }

    private static void CopyWithCancellation(
        Stream input,
        Stream output,
        CancellationToken cancellationToken)
    {
        var buffer = new byte[128 * 1024];
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var bytesRead = input.Read(buffer, 0, buffer.Length);
            if (bytesRead == 0)
            {
                break;
            }

            output.Write(buffer, 0, bytesRead);
        }
    }

    private static void TryDeleteDirectory(string path)
    {
        try
        {
            if (Directory.Exists(path))
            {
                Directory.Delete(path, recursive: true);
            }
        }
        catch
        {
            // Cache cleanup must not hide the original import exception.
        }
    }

    internal static void DeleteSessionDirectory(string path) => TryDeleteDirectory(path);
}

/// <summary>
/// Owns the loaded AssetStudio manager and the staged Android documents.
/// Keep this object alive while browsing or exporting loaded objects.
/// </summary>
public sealed class AndroidAssetSession : IDisposable
{
    private readonly string _sessionDirectory;
    private bool _disposed;

    internal AndroidAssetSession(
        AssetsManager manager,
        string sessionDirectory,
        IReadOnlyList<string> importedPaths,
        IReadOnlyList<AndroidAssetFileSummary> files)
    {
        Manager = manager;
        _sessionDirectory = sessionDirectory;
        ImportedPaths = importedPaths;
        Files = files;
    }

    public AssetsManager Manager { get; }
    public IReadOnlyList<string> ImportedPaths { get; }
    public IReadOnlyList<AndroidAssetFileSummary> Files { get; }
    public int TotalObjectCount => Files.Sum(file => file.ObjectCount);

    private static string GetObjectDisplayName(AssetStudio.Object assetObject) =>
        assetObject switch
        {
            AssetStudio.Texture2D texture =>
                $"{texture.m_Name} ({texture.m_Width}×{texture.m_Height}, {texture.m_TextureFormat})",
            AssetStudio.AudioClip audio =>
                $"{audio.m_Name} ({audio.m_Length:F1}s, {audio.m_Frequency}Hz, {audio.m_CompressionFormat})",
            _ => string.IsNullOrWhiteSpace(assetObject.Name)
                ? assetObject.type.ToString()
                : assetObject.Name
        };

    public IReadOnlyList<AndroidAssetObjectSummary> GetObjectSummaries()
    {
        ThrowIfDisposed();

        return Manager.assetsFileList
            .SelectMany(file => file.Objects.Select(assetObject =>
                new AndroidAssetObjectSummary(
                    file.fileName,
                    assetObject.m_PathID,
                    assetObject.type.ToString(),
                    GetObjectDisplayName(assetObject),
                    assetObject.byteSize)))
            .OrderBy(item => item.FileName, StringComparer.OrdinalIgnoreCase)
            .ThenBy(item => item.PathId)
            .ToArray();
    }

    /// <summary>
    /// Writes a selected object's payload. TextAsset exports its script bytes;
    /// other object types export their original serialized object bytes.
    /// </summary>
    public void WriteObjectPayload(string fileName, long pathId, Stream destination)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(fileName);
        ArgumentNullException.ThrowIfNull(destination);
        ThrowIfDisposed();

        var sourceFile = Manager.assetsFileList.FirstOrDefault(file =>
            string.Equals(file.fileName, fileName, StringComparison.Ordinal));
        var assetObject = sourceFile?.Objects.FirstOrDefault(item => item.m_PathID == pathId);

        if (assetObject is null)
        {
            throw new KeyNotFoundException($"Unity object {pathId} was not found in {fileName}.");
        }

        byte[] payload = assetObject switch
        {
            AssetStudio.TextAsset textAsset => textAsset.m_Script,
            AssetStudio.Texture2D texture => AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodePng(texture),
            AssetStudio.AudioClip audioClip => audioClip.m_AudioData.GetData(),
            _ => assetObject.GetRawData()
        };

        destination.Write(payload, 0, payload.Length);
    }

    public byte[] GetTexturePreviewPng(string fileName, long pathId)
    {
        ThrowIfDisposed();
        var assetObject = FindObject(fileName, pathId);
        var texture = assetObject switch
        {
            AssetStudio.Texture2D directTexture => directTexture,
            AssetStudio.Sprite sprite when sprite.m_RD?.texture?.TryGet(out var resolvedTexture) == true
                => resolvedTexture,
            AssetStudio.Sprite => throw new NotSupportedException(
                "This Sprite has no resolvable Texture2D reference. Import its atlas or external texture file too."),
            _ => throw new InvalidOperationException(
                "The selected Unity object is neither Texture2D nor Sprite.")
        };

        return AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodePng(texture);
    }

    public string GetObjectExportFileName(AndroidAssetObjectSummary item)
    {
        ArgumentNullException.ThrowIfNull(item);
        ThrowIfDisposed();

        var assetObject = FindObject(item.FileName, item.PathId);
        var safeName = MakeSafeFileName(item.Name);

        return assetObject switch
        {
            AssetStudio.Texture2D texture =>
                $"{safeName}_{item.PathId}_{texture.m_Width}x{texture.m_Height}.png",
            AssetStudio.Sprite => $"{safeName}_{item.PathId}.png",
            AssetStudio.AudioClip audioClip =>
                $"{safeName}_{item.PathId}{GetAudioExtension(audioClip.m_CompressionFormat)}",
            AssetStudio.TextAsset => $"{safeName}_{item.PathId}.txt",
            _ => $"{safeName}_{item.PathId}.bin"
        };
    }

    private AssetStudio.Object FindObject(string fileName, long pathId)
    {
        var sourceFile = Manager.assetsFileList.FirstOrDefault(file =>
            string.Equals(file.fileName, fileName, StringComparison.Ordinal));
        return sourceFile?.Objects.FirstOrDefault(item => item.m_PathID == pathId)
            ?? throw new KeyNotFoundException($"Unity object {pathId} was not found in {fileName}.");
    }

    private static string MakeSafeFileName(string name)
    {
        var safeName = Path.GetFileName(name);
        foreach (var invalidCharacter in Path.GetInvalidFileNameChars())
        {
            safeName = safeName.Replace(invalidCharacter, '_');
        }

        return string.IsNullOrWhiteSpace(safeName) ? "unity_asset" : safeName;
    }

    private static string GetAudioExtension(AssetStudio.AudioCompressionFormat format) =>
        format switch
        {
            AssetStudio.AudioCompressionFormat.Vorbis => ".ogg",
            AssetStudio.AudioCompressionFormat.MP3 => ".mp3",
            AssetStudio.AudioCompressionFormat.AAC => ".aac",
            AssetStudio.AudioCompressionFormat.PCM => ".pcm",
            AssetStudio.AudioCompressionFormat.ADPCM => ".adpcm",
            AssetStudio.AudioCompressionFormat.ATRAC9 => ".at9",
            AssetStudio.AudioCompressionFormat.XMA => ".xma",
            AssetStudio.AudioCompressionFormat.GCADPCM => ".gcadpcm",
            AssetStudio.AudioCompressionFormat.PSMVAG => ".vag",
            AssetStudio.AudioCompressionFormat.HEVAG => ".hevag",
            _ => ".audiodata"
        };

    private void ThrowIfDisposed()
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        try
        {
            Manager.Clear();
        }
        finally
        {
            AndroidAssetImportService.DeleteSessionDirectory(_sessionDirectory);
        }
    }
}

public sealed record AndroidAssetFileSummary(
    string FileName,
    int ObjectCount,
    string UnityVersion);

public sealed record AndroidAssetObjectSummary(
    string FileName,
    long PathId,
    string TypeName,
    string Name,
    uint ByteSize)
{
    public string DisplayLabel =>
        $"{Name}  [{TypeName}]  •  {ByteSize:N0} B  •  PathID {PathId}";
}
