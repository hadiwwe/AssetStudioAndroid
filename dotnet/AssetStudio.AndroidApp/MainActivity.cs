using Android.App;
using Android.Graphics;
using Android.Content;
using Uri = Android.Net.Uri;
using Android.OS;
using Android.Views;
using Android.Widget;
using Android.Text;
using AssetStudio.AndroidBridge;

namespace AssetStudio.AndroidApp;

[Activity(
    Label = "AssetStudio",
    MainLauncher = true,
    Exported = true,
    Theme = "@android:style/Theme.Material.NoActionBar")]
public sealed class MainActivity : Activity
{
    private const int OpenDocumentsRequest = 0x4153;
    private const int CreateExportRequest = 0x4154;

    private TextView _status = null!;
    private Button _openButton = null!;
    private Button _exportButton = null!;
    private Button _previewButton = null!;
    private Button _inspectButton = null!;
    private ListView _objectList = null!;
    private EditText _searchBox = null!;
    private Spinner _typeFilter = null!;
    private AndroidAssetSession? _session;
    private Bitmap? _previewBitmap;
    private IReadOnlyList<AndroidAssetObjectSummary> _objects = Array.Empty<AndroidAssetObjectSummary>();
    private IReadOnlyList<AndroidAssetObjectSummary> _visibleObjects = Array.Empty<AndroidAssetObjectSummary>();
    private IReadOnlyList<string> _objectTypes = new[] { "All types" };
    private string _selectedTypeFilter = "All types";
    private AndroidAssetObjectSummary? _selectedObject;

    protected override void OnCreate(Bundle? savedInstanceState)
    {
        base.OnCreate(savedInstanceState);

        var root = new LinearLayout(this)
        {
            Orientation = Orientation.Vertical
        };
        root.SetPadding(32, 48, 32, 32);

        var title = new TextView(this)
        {
            Text = "AssetStudio",
            TextSize = 26,
            Gravity = GravityFlags.Center
        };

        var description = new TextView(this)
        {
            Text = "Unity asset inspection on Android",
            TextSize = 14,
            Gravity = GravityFlags.Center
        };

        _openButton = new Button(this) { Text = "Select Unity files" };
        _openButton.Click += (_, _) => OpenDocuments();

        _exportButton = new Button(this)
        {
            Text = "Export selected object",
            Enabled = false
        };
        _exportButton.Click += (_, _) => CreateExportDocument();

        _previewButton = new Button(this)
        {
            Text = "Preview selected texture",
            Enabled = false
        };
        _previewButton.Click += async (_, _) => await PreviewSelectedTexture();

        _inspectButton = new Button(this)
        {
            Text = "Inspect selected object",
            Enabled = false
        };
        _inspectButton.Click += async (_, _) => await InspectSelectedObject();

        _searchBox = new EditText(this)
        {
            Hint = "Search by name, type, file or PathID"
        };
        _searchBox.SetSingleLine(true);
        _searchBox.TextChanged += (_, args) => ApplyObjectFilters(args.Text?.ToString() ?? string.Empty);

        _typeFilter = new Spinner(this)
        {
            Adapter = new ArrayAdapter<string>(
                this,
                global::Android.Resource.Layout.SimpleSpinnerItem,
                _objectTypes.ToArray())
        };
        _typeFilter.SetSelection(0);
        _typeFilter.ItemSelected += (_, args) =>
        {
            if (args.Position >= 0 && args.Position < _objectTypes.Count)
            {
                _selectedTypeFilter = _objectTypes[args.Position];
                ApplyObjectFilters(_searchBox.Text ?? string.Empty);
            }
        };

        _status = new TextView(this)
        {
            Text = "Select one or more Unity files to begin.",
            TextSize = 14
        };

        _objectList = new ListView(this);
        _objectList.ItemClick += (_, args) =>
        {
            if (args.Position < 0 || args.Position >= _visibleObjects.Count)
            {
                return;
            }

            _selectedObject = _visibleObjects[args.Position];
            _exportButton.Enabled = true;
            _previewButton.Enabled = _selectedObject.TypeName is "Texture2D" or "Sprite";
            _inspectButton.Enabled = _selectedObject.TypeName is "Material" or "Shader" or "MonoBehaviour" or "AnimationClip" or "Mesh" or "AudioClip" or "Texture2D" or "Sprite";
            _status.Text = $"Selected: {_selectedObject.Name} ({_selectedObject.TypeName})";
        };

        root.AddView(title, MatchWidthWrapHeight());
        root.AddView(description, MatchWidthWrapHeight());
        root.AddView(_openButton, MatchWidthWrapHeight());
        root.AddView(_exportButton, MatchWidthWrapHeight());
        root.AddView(_previewButton, MatchWidthWrapHeight());
        root.AddView(_inspectButton, MatchWidthWrapHeight());
        root.AddView(_searchBox, MatchWidthWrapHeight());
        root.AddView(_typeFilter, MatchWidthWrapHeight());
        root.AddView(_status, MatchWidthWrapHeight());
        root.AddView(_objectList, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MatchParent, 0, 1));

        SetContentView(root);
    }

    private static LinearLayout.LayoutParams MatchWidthWrapHeight() =>
        new(ViewGroup.LayoutParams.MatchParent, ViewGroup.LayoutParams.WrapContent);

    private void OpenDocuments()
    {
        using var intent = new Intent(Intent.ActionOpenDocument);
        intent.AddCategory(Intent.CategoryOpenable);
        intent.SetType("*/*");
        intent.PutExtra(Intent.ExtraAllowMultiple, true);
        StartActivityForResult(intent, OpenDocumentsRequest);
    }

    private void CreateExportDocument()
    {
        if (_selectedObject is null)
        {
            return;
        }

        var exportName = _session?.GetObjectExportFileName(_selectedObject)
            ?? $"{_selectedObject.Name}_{_selectedObject.PathId}.bin";

        using var intent = new Intent(Intent.ActionCreateDocument);
        intent.AddCategory(Intent.CategoryOpenable);
        intent.SetType(GetMimeType(exportName));
        intent.PutExtra(Intent.ExtraTitle, exportName);
        StartActivityForResult(intent, CreateExportRequest);
    }

    protected override async void OnActivityResult(
        int requestCode,
        Result resultCode,
        Intent? data)
    {
        base.OnActivityResult(requestCode, resultCode, data);

        if (resultCode != Result.Ok || data is null)
        {
            return;
        }

        if (requestCode == CreateExportRequest)
        {
            await ExportSelectedObject(data.Data);
            return;
        }

        if (requestCode != OpenDocumentsRequest)
        {
            return;
        }

        var selectedUris = GetSelectedUris(data);
        if (selectedUris.Count == 0)
        {
            _status.Text = "No files were selected.";
            return;
        }

        _openButton.Enabled = false;
        _exportButton.Enabled = false;
        _previewButton.Enabled = false;
        _inspectButton.Enabled = false;
        _status.Text = $"Importing {selectedUris.Count} document(s)…";

        AndroidAssetSession? pendingSession = null;
        try
        {
            var service = new AndroidAssetImportService(ApplicationContext!);
            var loadedSession = await Task.Run(() => service.LoadUris(selectedUris));
            pendingSession = loadedSession;
            var newObjects = await Task.Run(() => loadedSession.GetObjectSummaries());
            var externalReferences = loadedSession.GetExternalReferenceSummaries();

            _session?.Dispose();
            _session = loadedSession;
            pendingSession = null;
            _objects = newObjects;
            _visibleObjects = newObjects;
            _selectedObject = null;
            _searchBox.Text = string.Empty;
            _selectedTypeFilter = "All types";
            _objectTypes = new[] { "All types" }
                .Concat(_objects.Select(item => item.TypeName)
                    .Distinct(StringComparer.OrdinalIgnoreCase)
                    .OrderBy(type => type, StringComparer.OrdinalIgnoreCase))
                .ToArray();
            _typeFilter.Adapter = new ArrayAdapter<string>(
                this,
                global::Android.Resource.Layout.SimpleSpinnerItem,
                _objectTypes.ToArray());
            _typeFilter.SetSelection(0);
            ApplyObjectFilters(string.Empty);

            var unresolvedReferences = externalReferences
                .Where(reference => !reference.IsLoaded)
                .Select(reference => $"{reference.SourceFile} → {reference.PathName}")
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .Take(8)
                .ToArray();

            _status.Text =
                $"Loaded files: {_session.Files.Count}  •  Unity objects: {_objects.Count}\n" +
                string.Join("\n", _session.Files.Select(file =>
                    $"{file.FileName} — {file.ObjectCount} objects — Unity {file.UnityVersion}")) +
                $"\nExternal references: {externalReferences.Count}  •  Resolved in import: {externalReferences.Count(reference => reference.IsLoaded)}" +
                (unresolvedReferences.Length == 0
                    ? string.Empty
                    : "\nNot imported:\n" + string.Join("\n", unresolvedReferences));
        }
        catch (Exception exception)
        {
            pendingSession?.Dispose();
            _status.Text = $"Import failed: {exception.Message}";
        }
        finally
        {
            _openButton.Enabled = true;
        }
    }

    private void ApplyObjectFilters(string query)
    {
        var normalizedQuery = query.Trim();
        var filtered = _objects.Where(item =>
            (_selectedTypeFilter == "All types" ||
             string.Equals(item.TypeName, _selectedTypeFilter, StringComparison.OrdinalIgnoreCase)) &&
            (normalizedQuery.Length == 0 ||
             item.Name.Contains(normalizedQuery, StringComparison.OrdinalIgnoreCase) ||
             item.TypeName.Contains(normalizedQuery, StringComparison.OrdinalIgnoreCase) ||
             item.FileName.Contains(normalizedQuery, StringComparison.OrdinalIgnoreCase) ||
             item.PathId.ToString().Contains(normalizedQuery, StringComparison.OrdinalIgnoreCase)))
            .ToArray();

        _visibleObjects = filtered;
        _objectList.Adapter = new ArrayAdapter<string>(
            this,
            global::Android.Resource.Layout.SimpleListItem1,
            global::Android.Resource.Id.Text1,
            filtered.Select(item => item.DisplayLabel).ToArray());

        _selectedObject = null;
        _exportButton.Enabled = false;
        _previewButton.Enabled = false;
        _inspectButton.Enabled = false;

        if (_session is not null)
        {
            _status.Text = $"Showing {filtered.Length:N0} of {_objects.Count:N0} objects";
        }
    }

    private void SetObjectOperationBusy(bool busy)
    {
        _openButton.Enabled = !busy;
        _searchBox.Enabled = !busy;
        _typeFilter.Enabled = !busy;
        _objectList.Enabled = !busy;
        _exportButton.Enabled = !busy && _selectedObject is not null;
        _previewButton.Enabled = !busy &&
            _selectedObject?.TypeName is "Texture2D" or "Sprite";
        _inspectButton.Enabled = !busy &&
            _selectedObject?.TypeName is "Material" or "Shader" or "MonoBehaviour" or
                "AnimationClip" or "Mesh" or "AudioClip" or "Texture2D" or "Sprite";
    }

    private async Task PreviewSelectedTexture()
    {
        if (_selectedObject is null || _session is null ||
            _selectedObject.TypeName is not ("Texture2D" or "Sprite"))
        {
            return;
        }

        var activeSession = _session;
        var selectedObject = _selectedObject;
        SetObjectOperationBusy(true);
        _status.Text = $"Decoding {selectedObject.Name}…";

        try
        {
            var selected = selectedObject;
            var pngBytes = await Task.Run(() =>
                activeSession.GetTexturePreviewPng(selected.FileName, selected.PathId));
            var bitmap = await Task.Run(() =>
                BitmapFactory.DecodeByteArray(pngBytes, 0, pngBytes.Length)
                ?? throw new InvalidDataException("Android could not decode the generated PNG."));

            _previewBitmap?.Dispose();
            _previewBitmap = bitmap;

            var imageView = new ImageView(this);
            imageView.SetAdjustViewBounds(true);
            imageView.SetImageBitmap(_previewBitmap);

            new AlertDialog.Builder(this)
                .SetTitle(selected.Name)
                .SetView(imageView)
                .SetPositiveButton("Close", (_, _) => { })
                .Show();

            _status.Text = $"Preview ready: {selected.Name}";
        }
        catch (Exception exception)
        {
            _status.Text = $"Preview failed: {exception.Message}";
        }
        finally
        {
            SetObjectOperationBusy(false);
        }
    }

    private async Task InspectSelectedObject()
    {
        if (_selectedObject is null || _session is null ||
            _selectedObject.TypeName is not ("Material" or "Shader" or "MonoBehaviour" or "AnimationClip" or "Mesh" or "AudioClip" or "Texture2D" or "Sprite"))
        {
            return;
        }

        var activeSession = _session;
        var selectedObject = _selectedObject;
        SetObjectOperationBusy(true);
        _status.Text = $"Reading details: {selectedObject.Name}…";

        try
        {
            // Mesh skinning and blend-shape metadata can be large. Keep JSON
            // serialization off the Android UI thread.
            var json = await Task.Run(() => activeSession.GetObjectDetailsJson(
                selectedObject.FileName,
                selectedObject.PathId));

            var details = new TextView(this)
            {
                Text = json,
                TextSize = 13,
                Typeface = global::Android.Graphics.Typeface.Monospace
            };
            details.SetTextIsSelectable(true);
            details.SetPadding(24, 16, 24, 16);

            var scroll = new ScrollView(this);
            scroll.AddView(details);

            new AlertDialog.Builder(this)
                .SetTitle($"{selectedObject.Name} — {selectedObject.TypeName}")
                .SetView(scroll)
                .SetPositiveButton("Close", (_, _) => { })
                .Show();

            _status.Text = $"Details ready: {selectedObject.Name}";
        }
        catch (Exception exception)
        {
            _status.Text = $"Inspection failed: {exception.Message}";
        }
        finally
        {
            SetObjectOperationBusy(false);
        }
    }

    private static string GetMimeType(string fileName)
    {
        var extension = System.IO.Path.GetExtension(fileName).ToLowerInvariant();
        return extension switch
        {
            ".txt" => "text/plain",
            ".json" => "application/json",
            ".obj" => "model/obj",
            ".png" => "image/png",
            ".ogg" => "audio/ogg",
            ".mp3" => "audio/mpeg",
            ".aac" => "audio/aac",
            ".wav" => "audio/wav",
            _ => "application/octet-stream"
        };
    }

    private async Task ExportSelectedObject(Uri? destinationUri)
    {
        if (_selectedObject is null || destinationUri is null || _session is null)
        {
            return;
        }

        var activeSession = _session;
        var selectedObject = _selectedObject;
        SetObjectOperationBusy(true);
        _status.Text = $"Exporting {selectedObject.Name}…";

        try
        {
            var selected = selectedObject;
            using var output = ContentResolver?.OpenOutputStream(destinationUri)
                ?? throw new IOException("Android could not open the selected export destination.");

            await Task.Run(() => activeSession.WriteObjectPayload(
                selected.FileName,
                selected.PathId,
                output));

            _status.Text = $"Exported: {selected.Name}";
        }
        catch (Exception exception)
        {
            _status.Text = $"Export failed: {exception.Message}";
        }
        finally
        {
            SetObjectOperationBusy(false);
        }
    }

    private static List<Uri> GetSelectedUris(Intent data)
    {
        var result = new List<Uri>();

        if (data.ClipData is { } clipData)
        {
            for (var index = 0; index < clipData.ItemCount; index++)
            {
                var uri = clipData.GetItemAt(index)?.Uri;
                if (uri is not null)
                {
                    result.Add(uri);
                }
            }
        }

        if (result.Count == 0 && data.Data is { } singleUri)
        {
            result.Add(singleUri);
        }

        return result.DistinctBy(uri => uri.ToString()).ToList();
    }

    protected override void OnDestroy()
    {
        _session?.Dispose();
        _session = null;
        _previewBitmap?.Dispose();
        _previewBitmap = null;
        base.OnDestroy();
    }
}
