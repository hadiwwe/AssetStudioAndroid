using AssetStudio;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.Formats.Png;

namespace AssetStudio.Android.Imaging;

/// <summary>
/// Reuses upstream AssetStudio texture decoding without its Windows-only
/// utility host, FBX wrapper, or Windows native decoder package.
/// </summary>
public static class TexturePreviewEncoder
{
    public static byte[] EncodePng(Texture2D texture, bool flipVertically = true)
    {
        ArgumentNullException.ThrowIfNull(texture);
        if (texture.m_Width <= 0 || texture.m_Height <= 0)
        {
            throw new InvalidDataException(
                $"Texture dimensions are invalid: {texture.m_Width}x{texture.m_Height}.");
        }

        using var image = texture.ConvertToImage(flipVertically)
            ?? throw new NotSupportedException(
                $"Texture format {texture.m_TextureFormat} could not be decoded.");

        using var output = new MemoryStream();
        image.Save(output, new PngEncoder());
        return output.ToArray();
    }
}
