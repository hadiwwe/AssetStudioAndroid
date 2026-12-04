// The upstream AssetStudio texture converter only uses ImageSharp's
// Size value type. Keep that tiny API surface locally so the Android build
// does not require the ImageSharp package or its commercial license target.
namespace SixLabors.ImageSharp;

public readonly struct Size
{
    public Size(int width, int height)
    {
        Width = width;
        Height = height;
    }

    public int Width { get; }
    public int Height { get; }
}
