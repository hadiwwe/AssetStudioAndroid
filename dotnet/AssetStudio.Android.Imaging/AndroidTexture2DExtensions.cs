using System.Buffers;
using Android.Graphics;
using AssetStudio;

namespace AssetStudio;

/// <summary>
/// Android-native texture conversion. Uses AssetStudio's decoder and Android
/// Bitmap PNG compression, avoiding a desktop imaging dependency.
/// </summary>
public static class AndroidTexture2DExtensions
{
    public static Bitmap? ConvertToBitmap(this Texture2D texture, bool flip)
    {
        ArgumentNullException.ThrowIfNull(texture);
        if (texture.m_Width <= 0 || texture.m_Height <= 0)
        {
            return null;
        }

        var pixelCount = checked(texture.m_Width * texture.m_Height);
        var byteCount = checked(pixelCount * 4);
        var bytes = ArrayPool<byte>.Shared.Rent(byteCount);
        var colors = ArrayPool<int>.Shared.Rent(pixelCount);

        try
        {
            var converter = new Texture2DConverter(texture);
            if (!converter.DecodeTexture2D(bytes))
            {
                return null;
            }

            // Texture2DConverter produces BGRA byte order. Android SetPixels
            // expects packed ARGB integers.
            for (var y = 0; y < texture.m_Height; y++)
            {
                var targetY = flip ? texture.m_Height - 1 - y : y;
                for (var x = 0; x < texture.m_Width; x++)
                {
                    var source = (y * texture.m_Width + x) * 4;
                    var b = bytes[source];
                    var g = bytes[source + 1];
                    var r = bytes[source + 2];
                    var a = bytes[source + 3];
                    colors[targetY * texture.m_Width + x] =
                        (a << 24) | (r << 16) | (g << 8) | b;
                }
            }

            var bitmap = Bitmap.CreateBitmap(
                texture.m_Width,
                texture.m_Height,
                Bitmap.Config.Argb8888);
            bitmap.SetPixels(
                colors,
                0,
                texture.m_Width,
                0,
                0,
                texture.m_Width,
                texture.m_Height);
            return bitmap;
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(bytes, clearArray: true);
            ArrayPool<int>.Shared.Return(colors, clearArray: true);
        }
    }
}
