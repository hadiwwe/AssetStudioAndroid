using Android.Graphics;
using AssetStudio;

namespace AssetStudio.Android.Imaging;

/// <summary>
/// Encodes Unity textures through Android's native bitmap PNG encoder.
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

        using var bitmap = texture.ConvertToBitmap(flipVertically)
            ?? throw new NotSupportedException(
                $"Texture format {texture.m_TextureFormat} could not be decoded.");

        using var output = new MemoryStream();
        if (!bitmap.Compress(Bitmap.CompressFormat.Png, 100, output))
        {
            throw new IOException("Android failed to encode the texture as PNG.");
        }

        return output.ToArray();
    }
}
