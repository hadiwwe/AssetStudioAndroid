using Android.Content;
using System.Globalization;
using System.Text;
using Newtonsoft.Json;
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
        AssetsManager? manager = null;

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

            cancellationToken.ThrowIfCancellationRequested();

            manager = new AssetsManager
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
            // Release any readers opened during a partially failed LoadFiles call
            // before deleting the staged documents on Android.
            try
            {
                manager?.Clear();
            }
            catch
            {
                // Preserve the original import/cancellation exception.
            }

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

    private static string NormalizeReferenceFileName(string? fileName)
    {
        if (string.IsNullOrWhiteSpace(fileName))
        {
            return string.Empty;
        }

        var normalized = fileName.Trim().Replace('\\', '/');
        var separator = normalized.LastIndexOf('/');
        return separator >= 0 ? normalized[(separator + 1)..] : normalized;
    }

    public IReadOnlyList<AndroidAssetExternalReferenceSummary> GetExternalReferenceSummaries()
    {
        ThrowIfDisposed();
        // External reference fileName values can contain relative folders and
        // either Windows or Unix separators. Compare normalized basenames as well
        // as the original names so Android imports do not report false misses.
        var loadedNames = Manager.assetsFileList
            .SelectMany(file => new[]
            {
                file.fileName,
                NormalizeReferenceFileName(file.fileName)
            })
            .Where(name => !string.IsNullOrWhiteSpace(name))
            .ToHashSet(StringComparer.OrdinalIgnoreCase);

        return Manager.assetsFileList
            .SelectMany(file => file.m_Externals.Select(reference =>
            {
                var normalizedName = NormalizeReferenceFileName(reference.fileName);
                var isLoaded = loadedNames.Contains(reference.fileName) ||
                    (!string.IsNullOrWhiteSpace(normalizedName) && loadedNames.Contains(normalizedName));

                return new AndroidAssetExternalReferenceSummary(
                    file.fileName,
                    reference.guid.ToString(),
                    reference.type,
                    reference.pathName,
                    reference.fileName,
                    isLoaded);
            }))
            .ToArray();
    }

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
            AssetStudio.Material or AssetStudio.Shader or AssetStudio.MonoBehaviour or AssetStudio.AnimationClip =>
                Encoding.UTF8.GetBytes(GetStructuredObjectJson(assetObject)),
            AssetStudio.Texture2D texture => AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodePng(texture),
            AssetStudio.Sprite sprite => GetSpritePng(sprite),
            AssetStudio.Mesh mesh => Encoding.UTF8.GetBytes(EncodeMeshObj(mesh)),
            AssetStudio.AudioClip audioClip => GetAudioPayload(audioClip),
            _ => assetObject.GetRawData()
        };

        destination.Write(payload, 0, payload.Length);
    }

    public string GetObjectDetailsJson(string fileName, long pathId)
    {
        ThrowIfDisposed();
        return GetStructuredObjectJson(FindObject(fileName, pathId));
    }

    public byte[] GetTexturePreviewPng(string fileName, long pathId)
    {
        ThrowIfDisposed();
        var assetObject = FindObject(fileName, pathId);
        return assetObject switch
        {
            AssetStudio.Texture2D texture =>
                AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodePng(texture),
            AssetStudio.Sprite sprite =>
                AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodeSpritePng(sprite),
            _ => throw new InvalidOperationException(
                "The selected Unity object is neither Texture2D nor Sprite.")
        };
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
            AssetStudio.Mesh => $"{safeName}_{item.PathId}.obj",
            AssetStudio.AudioClip audioClip =>
                $"{safeName}_{item.PathId}{GetAudioExtension(audioClip)}",
            AssetStudio.TextAsset => $"{safeName}_{item.PathId}.txt",
            AssetStudio.Material or AssetStudio.Shader or AssetStudio.MonoBehaviour or AssetStudio.AnimationClip =>
                $"{safeName}_{item.PathId}.json",
            _ => $"{safeName}_{item.PathId}.bin"
        };
    }

    private static string GetStructuredObjectJson(AssetStudio.Object assetObject)
    {
        object data = assetObject switch
        {
            AssetStudio.Material material => new
            {
                kind = "Material",
                name = material.m_Name,
                shader = material.m_Shader?.Name,
                textures = material.m_SavedProperties?.m_TexEnvs?.Select(pair => new
                {
                    name = pair.Key,
                    texture = pair.Value.m_Texture?.Name,
                    scale = new[] { pair.Value.m_Scale.X, pair.Value.m_Scale.Y },
                    offset = new[] { pair.Value.m_Offset.X, pair.Value.m_Offset.Y }
                }),
                floats = material.m_SavedProperties?.m_Floats?.Select(pair => new { name = pair.Key, value = pair.Value }),
                integers = material.m_SavedProperties?.m_Ints?.Select(pair => new { name = pair.Key, value = pair.Value }),
                colors = material.m_SavedProperties?.m_Colors?.Select(pair => new { name = pair.Key, value = pair.Value.ToString() })
            },
            AssetStudio.Shader shader => new
            {
                kind = "Shader",
                name = shader.Name,
                parsedName = shader.m_ParsedForm?.m_Name,
                customEditor = shader.m_ParsedForm?.m_CustomEditorName,
                fallback = shader.m_ParsedForm?.m_FallbackName,
                keywords = shader.m_ParsedForm?.m_KeywordNames,
                properties = shader.m_ParsedForm?.m_PropInfo?.m_Props?.Select(property => new
                {
                    name = property.m_Name,
                    description = property.m_Description,
                    type = property.m_Type.ToString(),
                    flags = property.m_Flags.ToString(),
                    defaultValue = property.m_DefValue,
                    textureDefault = property.m_DefTexture?.m_DefaultName,
                    textureDimension = property.m_DefTexture?.m_TexDim.ToString()
                }),
                dependencies = shader.m_ParsedForm?.m_Dependencies?.Select(item => new { from = item.from, to = item.to }),
                subShaderCount = shader.m_ParsedForm?.m_SubShaders?.Count ?? 0,
                platforms = shader.platforms?.Select(platform => platform.ToString()),
                compressedBlobBytes = shader.compressedBlob?.Length ?? 0
            },
            AssetStudio.MonoBehaviour behaviour => BuildMonoBehaviourInfo(behaviour),
            AssetStudio.AnimationClip animationClip => BuildAnimationClipInfo(animationClip),
            AssetStudio.Mesh mesh => BuildMeshInfo(mesh),
            AssetStudio.AudioClip audioClip => BuildAudioClipInfo(audioClip),
            AssetStudio.Texture2D texture => BuildTextureInfo(texture),
            AssetStudio.Sprite sprite => BuildSpriteInfo(sprite),
            _ => throw new ArgumentOutOfRangeException(nameof(assetObject))
        };

        return JsonConvert.SerializeObject(data, Formatting.Indented);
    }

    private static object BuildTextureInfo(AssetStudio.Texture2D texture)
    {
        return new
        {
            kind = "Texture2D",
            name = texture.m_Name,
            width = texture.m_Width,
            height = texture.m_Height,
            format = texture.m_TextureFormat.ToString(),
            mipCount = texture.m_MipCount,
            mipMap = texture.m_MipMap,
            streamingPath = texture.m_StreamData?.path,
            streamingOffset = texture.m_StreamData?.offset,
            streamingSize = texture.m_StreamData?.size,
            imageDataBytes = texture.image_data?.Size ?? 0,
            filterMode = texture.m_TextureSettings?.m_FilterMode,
            anisotropicLevel = texture.m_TextureSettings?.m_Aniso,
            mipBias = texture.m_TextureSettings?.m_MipBias,
            wrapMode = texture.m_TextureSettings?.m_WrapMode
        };
    }

    private static object BuildSpriteInfo(AssetStudio.Sprite sprite)
    {
        return new
        {
            kind = "Sprite",
            name = sprite.m_Name,
            rect = new
            {
                x = sprite.m_Rect?.x ?? 0,
                y = sprite.m_Rect?.y ?? 0,
                width = sprite.m_Rect?.width ?? 0,
                height = sprite.m_Rect?.height ?? 0
            },
            offset = new[] { sprite.m_Offset.X, sprite.m_Offset.Y },
            pivot = new[] { sprite.m_Pivot.X, sprite.m_Pivot.Y },
            border = new[] { sprite.m_Border.X, sprite.m_Border.Y, sprite.m_Border.Z, sprite.m_Border.W },
            pixelsToUnits = sprite.m_PixelsToUnits,
            isPolygon = sprite.m_IsPolygon,
            atlasTags = sprite.m_AtlasTags,
            spriteAtlas = sprite.m_SpriteAtlas?.Name,
            texture = sprite.m_RD?.texture?.Name,
            alphaTexture = sprite.m_RD?.alphaTexture?.Name,
            textureRect = sprite.m_RD?.textureRect is { } rect
                ? new { x = rect.x, y = rect.y, width = rect.width, height = rect.height }
                : null,
            packingRotation = sprite.m_RD?.settingsRaw?.packingRotation.ToString(),
            packingMode = sprite.m_RD?.settingsRaw?.packingMode.ToString(),
            meshType = sprite.m_RD?.settingsRaw?.meshType.ToString(),
            secondaryTextures = sprite.m_RD?.secondaryTextures?.Select(item => new
            {
                name = item.name,
                texture = item.texture?.Name
            })
        };
    }

    private static object BuildMeshInfo(AssetStudio.Mesh mesh)
    {
        return new
        {
            kind = "Mesh",
            name = mesh.m_Name,
            vertexCount = mesh.m_VertexCount,
            vertexComponents = mesh.m_Vertices?.Length ?? 0,
            normalComponents = mesh.m_Normals?.Length ?? 0,
            uvChannels = new
            {
                uv0 = mesh.m_UV0?.Length ?? 0,
                uv1 = mesh.m_UV1?.Length ?? 0,
                uv2 = mesh.m_UV2?.Length ?? 0,
                uv3 = mesh.m_UV3?.Length ?? 0,
                uv4 = mesh.m_UV4?.Length ?? 0,
                uv5 = mesh.m_UV5?.Length ?? 0,
                uv6 = mesh.m_UV6?.Length ?? 0,
                uv7 = mesh.m_UV7?.Length ?? 0
            },
            tangentComponents = mesh.m_Tangents?.Length ?? 0,
            colorComponents = mesh.m_Colors?.Length ?? 0,
            triangleIndexCount = mesh.m_Indices?.Count ?? 0,
            triangleCount = (mesh.m_Indices?.Count ?? 0) / 3,
            subMeshes = mesh.m_SubMeshes?.Select((subMesh, index) => new
            {
                index,
                topology = subMesh.topology.ToString(),
                decodedTriangleIndexCount = subMesh.indexCount,
                firstByte = subMesh.firstByte,
                firstVertex = subMesh.firstVertex,
                vertexCount = subMesh.vertexCount,
                baseVertex = subMesh.baseVertex
            }),
            boneCount = mesh.m_BindPose?.Length ?? 0,
            boneNameHashes = mesh.m_BoneNameHashes,
            bindPoses = mesh.m_BindPose?.Select(matrix => matrix.ToString()),
            skinWeightCount = mesh.m_Skin?.Count ?? 0,
            skinWeights = mesh.m_Skin?.Select((weight, vertex) => new
            {
                vertex,
                weights = weight.weight,
                boneIndices = weight.boneIndex
            }),
            blendShapeCount = mesh.m_Shapes?.shapes?.Count ?? 0,
            blendShapes = mesh.m_Shapes?.shapes?.Select(shape => new
            {
                shape.name,
                shape.firstVertex,
                shape.vertexCount,
                shape.hasNormals,
                shape.hasTangents
            }),
            blendShapeChannels = mesh.m_Shapes?.channels?.Select(channel => new
            {
                channel.name,
                channel.nameHash,
                channel.frameIndex,
                channel.frameCount
            }),
            blendShapeFullWeights = mesh.m_Shapes?.fullWeights,
            blendShapeDeltaVertices = mesh.m_Shapes?.vertices?.Select(vertex => new
            {
                vertex.index,
                position = new[] { vertex.vertex.X, vertex.vertex.Y, vertex.vertex.Z },
                normal = new[] { vertex.normal.X, vertex.normal.Y, vertex.normal.Z },
                tangent = new[] { vertex.tangent.X, vertex.tangent.Y, vertex.tangent.Z }
            })
        };
    }

    private static object BuildAudioClipInfo(AssetStudio.AudioClip clip)
    {
        return new
        {
            kind = "AudioClip",
            name = clip.m_Name,
            durationSeconds = clip.m_Length,
            frequencyHz = clip.m_Frequency,
            channels = clip.m_Channels,
            bitsPerSample = clip.m_BitsPerSample,
            compressionFormat = clip.m_CompressionFormat.ToString(),
            loadType = clip.m_LoadType,
            preloadAudioData = clip.m_PreloadAudioData,
            loadInBackground = clip.m_LoadInBackground,
            isTrackerFormat = clip.m_IsTrackerFormat,
            source = clip.m_Source,
            sourceOffset = clip.m_Offset,
            sourceSize = clip.m_Size,
            legacyFormat = clip.m_Format,
            legacySoundType = clip.m_Type.ToString(),
            audioDataBytes = clip.m_AudioData?.Size ?? 0
        };
    }

    private static object BuildAnimationClipInfo(AssetStudio.AnimationClip clip)
    {
        return new
        {
            kind = "AnimationClip",
            name = clip.Name,
            legacy = clip.m_Legacy,
            compressed = clip.m_Compressed,
            highQualityCurve = clip.m_UseHighQualityCurve,
            sampleRate = clip.m_SampleRate,
            wrapMode = clip.m_WrapMode,
            rotationCurves = clip.m_RotationCurves?.Select(curve => new
            {
                path = curve.path,
                keyframes = curve.curve?.m_Curve?.Count ?? 0
            }),
            compressedRotationCurves = clip.m_CompressedRotationCurves?.Select(curve => new
            {
                path = curve.m_Path,
                timeSamples = curve.m_Times?.m_NumItems ?? 0,
                valueSamples = curve.m_Values?.m_NumItems ?? 0,
                slopeSamples = curve.m_Slopes?.m_NumItems ?? 0
            }),
            eulerCurves = clip.m_EulerCurves?.Select(curve => new
            {
                path = curve.path,
                keyframes = curve.curve?.m_Curve?.Count ?? 0
            }),
            positionCurves = clip.m_PositionCurves?.Select(curve => new
            {
                path = curve.path,
                keyframes = curve.curve?.m_Curve?.Count ?? 0
            }),
            scaleCurves = clip.m_ScaleCurves?.Select(curve => new
            {
                path = curve.path,
                keyframes = curve.curve?.m_Curve?.Count ?? 0
            }),
            floatCurves = clip.m_FloatCurves?.Select(curve => new
            {
                path = curve.path,
                attribute = curve.attribute,
                classId = (int)curve.classID,
                flags = curve.flags,
                keyframes = curve.curve?.m_Curve?.Count ?? 0,
                script = curve.script?.Name
            }),
            objectReferenceCurves = clip.m_PPtrCurves?.Select(curve => new
            {
                path = curve.path,
                attribute = curve.attribute,
                classId = curve.classID,
                flags = curve.flags,
                keyframes = curve.curve?.Count ?? 0,
                script = curve.script?.Name
            }),
            eventCount = clip.m_Events?.Count ?? 0,
            events = clip.m_Events?.Select(animationEvent => new
            {
                time = animationEvent.time,
                functionName = animationEvent.functionName,
                data = animationEvent.data,
                floatParameter = animationEvent.floatParameter,
                intParameter = animationEvent.intParameter,
                messageOptions = animationEvent.messageOptions
            }),
            muscleClipSize = clip.m_MuscleClipSize,
            bindingCount = clip.m_ClipBindingConstant?.genericBindings?.Count ?? 0,
            note = "Curve metadata and keyframe counts are exported. Compressed muscle data is not reconstructed into a playable animation."
        };
    }

    private static object BuildMonoBehaviourInfo(AssetStudio.MonoBehaviour behaviour)
    {
        var info = new Dictionary<string, object?>
        {
            ["kind"] = "MonoBehaviour",
            ["name"] = behaviour.Name,
            ["enabled"] = behaviour.m_Enabled != 0,
            ["scriptReferenceName"] = behaviour.m_Script?.Name,
            ["customSerializedDataAvailable"] = false,
            ["note"] = "Custom fields are included when the imported Unity file contains an embedded TypeTree. If no TypeTree is present, game-specific class definitions are still required."
        };

        if (behaviour.m_Script?.TryGet(out var script) == true)
        {
            info["scriptClass"] = script.m_ClassName;
            info["scriptNamespace"] = script.m_Namespace;
            info["scriptAssembly"] = script.m_AssemblyName;
        }

        try
        {
            // AssetStudio's Object.ToType() reads the object's embedded serialized
            // TypeTree and returns its fields as an OrderedDictionary.
            var serializedFields = behaviour.ToType();
            if (serializedFields is { Count: > 0 })
            {
                info["customSerializedDataAvailable"] = true;
                info["customDataSource"] = "embedded Unity TypeTree";
                info["customSerializedData"] = serializedFields;
            }
        }
        catch (Exception exception)
        {
            info["customSerializedDataError"] = exception.Message;
        }

        return info;
    }

    private static byte[] GetSpritePng(AssetStudio.Sprite sprite) =>
        AssetStudio.Android.Imaging.TexturePreviewEncoder.EncodeSpritePng(sprite);

    private static string EncodeMeshObj(AssetStudio.Mesh mesh)
    {
        if (mesh.m_VertexCount <= 0 || mesh.m_Vertices is not { Length: >= 3 })
        {
            throw new NotSupportedException("This Mesh has no decoded vertex data.");
        }

        if (mesh.m_Vertices.Length % mesh.m_VertexCount != 0)
        {
            throw new InvalidDataException("Mesh vertex buffer length is inconsistent with its vertex count.");
        }

        var vertexStride = mesh.m_Vertices.Length / mesh.m_VertexCount;
        if (vertexStride < 3)
        {
            throw new InvalidDataException("Mesh vertex data has an invalid stride.");
        }

        var hasUv = mesh.m_UV0 is { Length: > 0 } &&
            mesh.m_UV0.Length % mesh.m_VertexCount == 0 &&
            mesh.m_UV0.Length / mesh.m_VertexCount >= 2;
        var uvStride = hasUv ? mesh.m_UV0.Length / mesh.m_VertexCount : 0;
        var hasNormals = mesh.m_Normals is { Length: > 0 } &&
            mesh.m_Normals.Length % mesh.m_VertexCount == 0 &&
            mesh.m_Normals.Length / mesh.m_VertexCount >= 3;
        var normalStride = hasNormals ? mesh.m_Normals.Length / mesh.m_VertexCount : 0;

        var builder = new StringBuilder(Math.Max(1024, mesh.m_VertexCount * 48));
        builder.AppendLine("# Exported by AssetStudioAndroid");
        builder.Append("o ").AppendLine(SanitizeObjName(mesh.m_Name));

        for (var i = 0; i < mesh.m_VertexCount; i++)
        {
            var offset = i * vertexStride;
            builder.Append("v ")
                .Append(ObjFloat(mesh.m_Vertices[offset])).Append(' ')
                .Append(ObjFloat(mesh.m_Vertices[offset + 1])).Append(' ')
                .Append(ObjFloat(mesh.m_Vertices[offset + 2])).AppendLine();
        }

        if (hasUv)
        {
            for (var i = 0; i < mesh.m_VertexCount; i++)
            {
                var offset = i * uvStride;
                builder.Append("vt ")
                    .Append(ObjFloat(mesh.m_UV0[offset])).Append(' ')
                    .Append(ObjFloat(mesh.m_UV0[offset + 1])).AppendLine();
            }
        }

        if (hasNormals)
        {
            for (var i = 0; i < mesh.m_VertexCount; i++)
            {
                var offset = i * normalStride;
                builder.Append("vn ")
                    .Append(ObjFloat(mesh.m_Normals[offset])).Append(' ')
                    .Append(ObjFloat(mesh.m_Normals[offset + 1])).Append(' ')
                    .Append(ObjFloat(mesh.m_Normals[offset + 2])).AppendLine();
            }
        }

        var indices = mesh.m_Indices;
        if (indices is null || indices.Count < 3)
        {
            throw new NotSupportedException("This Mesh has no decoded triangle indices.");
        }

        var validFaceCount = 0;
        // AssetStudio flattens each decoded submesh into m_Indices in order and
        // updates indexCount when it converts strips/quads to triangles.
        var subMeshes = mesh.m_SubMeshes;
        if (subMeshes is { Count: > 0 })
        {
            var indexOffset = 0;
            for (var subMeshIndex = 0; subMeshIndex < subMeshes.Count; subMeshIndex++)
            {
                var subMesh = subMeshes[subMeshIndex];
                var remaining = indices.Count - indexOffset;
                var requestedCount = (ulong)subMesh.indexCount;
                var subMeshIndexCount = (int)Math.Min(requestedCount, (ulong)Math.Max(0, remaining));
                if (subMeshIndexCount < 3)
                {
                    indexOffset += subMeshIndexCount;
                    continue;
                }

                builder.Append("g SubMesh_").AppendLine((subMeshIndex + 1).ToString(CultureInfo.InvariantCulture));
                AppendObjFaces(
                    builder,
                    indices,
                    indexOffset,
                    subMeshIndexCount,
                    subMesh.baseVertex,
                    mesh.m_VertexCount,
                    hasUv,
                    hasNormals,
                    ref validFaceCount);
                indexOffset += subMeshIndexCount;
            }
        }
        else
        {
            AppendObjFaces(
                builder,
                indices,
                0,
                indices.Count,
                0,
                mesh.m_VertexCount,
                hasUv,
                hasNormals,
                ref validFaceCount);
        }

        if (validFaceCount == 0)
        {
            throw new InvalidDataException("Mesh contains no valid triangle faces for OBJ export.");
        }

        return builder.ToString();
    }

    private static void AppendObjFaces(
        StringBuilder builder,
        IReadOnlyList<uint> indices,
        int offset,
        int count,
        uint baseVertex,
        int vertexCount,
        bool hasUv,
        bool hasNormals,
        ref int validFaceCount)
    {
        var end = offset + count;
        for (var i = offset; i + 2 < end; i += 3)
        {
            // Unity stores submesh indices relative to baseVertex on newer
            // serialized versions; AssetStudio exposes the raw decoded indices.
            var a = (ulong)indices[i] + baseVertex + 1;
            var b = (ulong)indices[i + 1] + baseVertex + 1;
            var c = (ulong)indices[i + 2] + baseVertex + 1;
            if (a > (ulong)vertexCount || b > (ulong)vertexCount || c > (ulong)vertexCount)
            {
                continue;
            }

            builder.Append("f ");
            AppendObjIndex(builder, (uint)a, hasUv, hasNormals);
            builder.Append(' ');
            AppendObjIndex(builder, (uint)b, hasUv, hasNormals);
            builder.Append(' ');
            AppendObjIndex(builder, (uint)c, hasUv, hasNormals);
            builder.AppendLine();
            validFaceCount++;
        }
    }

    private static void AppendObjIndex(StringBuilder builder, uint index, bool hasUv, bool hasNormals)
    {
        builder.Append(index);
        if (hasUv || hasNormals)
        {
            builder.Append('/');
            if (hasUv)
            {
                builder.Append(index);
            }

            if (hasNormals)
            {
                builder.Append('/').Append(index);
            }
        }
    }

    private static string ObjFloat(float value) =>
        value.ToString("G9", CultureInfo.InvariantCulture);

    private static string SanitizeObjName(string name)
    {
        var safe = new string((name ?? "Mesh").Select(c =>
            char.IsLetterOrDigit(c) || c is '_' or '-' ? c : '_').ToArray());
        return string.IsNullOrWhiteSpace(safe) ? "Mesh" : safe;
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

    private static string GetAudioExtension(AssetStudio.AudioClip clip) =>
        clip.m_CompressionFormat switch
        {
            AssetStudio.AudioCompressionFormat.Vorbis => ".ogg",
            AssetStudio.AudioCompressionFormat.MP3 => ".mp3",
            AssetStudio.AudioCompressionFormat.AAC => ".aac",
            AssetStudio.AudioCompressionFormat.PCM when CanWrapPcmAsWav(clip) => ".wav",
            AssetStudio.AudioCompressionFormat.PCM => ".pcm",
            AssetStudio.AudioCompressionFormat.ADPCM => ".adpcm",
            AssetStudio.AudioCompressionFormat.ATRAC9 => ".at9",
            AssetStudio.AudioCompressionFormat.XMA => ".xma",
            AssetStudio.AudioCompressionFormat.GCADPCM => ".gcadpcm",
            AssetStudio.AudioCompressionFormat.PSMVAG => ".vag",
            AssetStudio.AudioCompressionFormat.HEVAG => ".hevag",
            _ => ".audiodata"
        };

    private static bool CanWrapPcmAsWav(AssetStudio.AudioClip clip) =>
        clip.m_Frequency > 0 &&
        clip.m_Channels is > 0 and <= 32 &&
        clip.m_BitsPerSample is 8 or 16 or 24 or 32;

    private static byte[] GetAudioPayload(AssetStudio.AudioClip clip)
    {
        var audioData = clip.m_AudioData?.GetData() ?? Array.Empty<byte>();
        if (clip.m_CompressionFormat != AssetStudio.AudioCompressionFormat.PCM ||
            !CanWrapPcmAsWav(clip))
        {
            return audioData;
        }

        var blockAlign = checked((ushort)(clip.m_Channels * (clip.m_BitsPerSample / 8)));
        var byteRate = checked((uint)(clip.m_Frequency * blockAlign));
        if (blockAlign == 0 || audioData.Length % blockAlign != 0)
        {
            throw new InvalidDataException(
                "PCM audio data does not contain complete sample frames; WAV export was stopped.");
        }

        using var output = new MemoryStream(checked(44 + audioData.Length));
        using var writer = new BinaryWriter(output, Encoding.ASCII, leaveOpen: true);
        writer.Write(Encoding.ASCII.GetBytes("RIFF"));
        writer.Write(checked((uint)(36 + audioData.Length)));
        writer.Write(Encoding.ASCII.GetBytes("WAVE"));
        writer.Write(Encoding.ASCII.GetBytes("fmt "));
        writer.Write(16u);
        writer.Write((ushort)1); // WAVE_FORMAT_PCM
        writer.Write(checked((ushort)clip.m_Channels));
        writer.Write(checked((uint)clip.m_Frequency));
        writer.Write(byteRate);
        writer.Write(blockAlign);
        writer.Write(checked((ushort)clip.m_BitsPerSample));
        writer.Write(Encoding.ASCII.GetBytes("data"));
        writer.Write(checked((uint)audioData.Length));
        writer.Write(audioData);
        writer.Flush();
        return output.ToArray();
    }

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

public sealed record AndroidAssetExternalReferenceSummary(
    string SourceFile,
    string Guid,
    int Type,
    string PathName,
    string FileName,
    bool IsLoaded);
