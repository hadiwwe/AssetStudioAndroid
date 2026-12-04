using Android.Graphics;
using AssetStudio;

namespace AssetStudio.Android.Imaging;

/// <summary>
/// Encodes Unity textures and sprite rectangles through Android's native bitmap PNG encoder.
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

        return EncodeBitmap(bitmap);
    }

    public static byte[] EncodeSpritePng(Sprite sprite)
    {
        ArgumentNullException.ThrowIfNull(sprite);
        if (sprite.m_RD?.texture?.TryGet(out var texture) != true)
        {
            throw new NotSupportedException(
                "This Sprite has no resolvable Texture2D reference. Import its atlas or external texture file too.");
        }

        var rect = sprite.m_RD.textureRect
            ?? throw new NotSupportedException("This Sprite has no texture rectangle metadata.");

        var rotation = sprite.m_RD.settingsRaw?.packingRotation ?? SpritePackingRotation.None;
        if (rotation != SpritePackingRotation.None)
        {
            throw new NotSupportedException(
                $"Sprite atlas packing rotation '{rotation}' is not supported by the current crop exporter.");
        }

        var x = (int)MathF.Round(rect.x);
        var width = (int)MathF.Round(rect.width);
        var height = (int)MathF.Round(rect.height);
        var y = texture.m_Height - (int)MathF.Round(rect.y + rect.height);

        if (x < 0 || y < 0 || width <= 0 || height <= 0 ||
            x > texture.m_Width - width || y > texture.m_Height - height)
        {
            throw new InvalidDataException(
                $"Sprite rectangle ({rect.x}, {rect.y}, {rect.width}, {rect.height}) is outside its {texture.m_Width}x{texture.m_Height} texture.");
        }

        using var source = texture.ConvertToBitmap(flip: true)
            ?? throw new NotSupportedException(
                $"Sprite texture format {texture.m_TextureFormat} could not be decoded.");
        using var cropped = Bitmap.CreateBitmap(source, x, y, width, height);
        return EncodeBitmap(cropped);
    }

    private static byte[] EncodeBitmap(Bitmap bitmap)
    {
        using var output = new MemoryStream();
        if (!bitmap.Compress(Bitmap.CompressFormat.Png, 100, output))
        {
            throw new IOException("Android failed to encode the image as PNG.");
        }

        return output.ToArray();
    }
}
