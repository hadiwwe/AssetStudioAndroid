using Android.App;
using Android.Content;
using Uri = Android.Net.Uri;
using Android.OS;
using Android.Views;
using Android.Widget;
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

    private TextView _status = null!;
    private Button _openButton = null!;
    private AndroidAssetSession? _session;

    protected override void OnCreate(Bundle? savedInstanceState)
    {
        base.OnCreate(savedInstanceState);

        var root = new LinearLayout(this)
        {
            Orientation = Orientation.Vertical
        };
        root.SetPadding(48, 64, 48, 48);

        var title = new TextView(this)
        {
            Text = "AssetStudio",
            TextSize = 26,
            Gravity = GravityFlags.Center
        };

        var description = new TextView(this)
        {
            Text = "Unity asset inspection on Android",
            TextSize = 15,
            Gravity = GravityFlags.Center
        };

        _openButton = new Button(this)
        {
            Text = "Select Unity files"
        };
        _openButton.Click += (_, _) => OpenDocuments();

        _status = new TextView(this)
        {
            Text = "Select one or more Unity files to begin.",
            TextSize = 15,
            Gravity = GravityFlags.Center
        };

        root.AddView(title, MatchWidthWrapHeight());
        root.AddView(description, MatchWidthWrapHeight());
        root.AddView(_openButton, MatchWidthWrapHeight());
        root.AddView(_status, MatchWidthWrapHeight());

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

    protected override async void OnActivityResult(
        int requestCode,
        Result resultCode,
        Intent? data)
    {
        base.OnActivityResult(requestCode, resultCode, data);

        if (requestCode != OpenDocumentsRequest ||
            resultCode != Result.Ok ||
            data is null)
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
        _status.Text = $"Importing {selectedUris.Count} document(s)…";

        try
        {
            var service = new AndroidAssetImportService(ApplicationContext!);
            var newSession = await Task.Run(() => service.LoadUris(selectedUris));

            _session?.Dispose();
            _session = newSession;

            _status.Text =
                $"Loaded files: {_session.Files.Count}\n" +
                $"Unity objects: {_session.TotalObjectCount}\n" +
                string.Join("\n", _session.Files.Select(file =>
                    $"{file.FileName} — {file.ObjectCount} objects — Unity {file.UnityVersion}"));
        }
        catch (Exception exception)
        {
            _status.Text = $"Import failed: {exception.Message}";
        }
        finally
        {
            _openButton.Enabled = true;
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

        return result
            .DistinctBy(uri => uri.ToString())
            .ToList();
    }

    protected override void OnDestroy()
    {
        _session?.Dispose();
        _session = null;
        base.OnDestroy();
    }
}
