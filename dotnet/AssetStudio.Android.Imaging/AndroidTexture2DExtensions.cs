using System.Buffers;
using AssetStudio;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.PixelFormats;
using SixLabors.ImageSharp.Processing;

namespace AssetStudio;

/// <summary>
/// Android-safe subset of the upstream texture extensions. The upstream
/// ConvertToStream overload depends on System.Drawing.Imaging.ImageFormat,
/// which is not available on Android; pixel decoding remains upstream code.
/// </summary>
public static class AndroidTexture2DExtensions
{
    private static readonly Configuration ImageConfiguration = CreateConfiguration();

    private static Configuration CreateConfiguration()
    {
        var configuration = Configuration.Default.Clone();
        configuration.PreferContiguousImageBuffers = true;
        return configuration;
    }

    public static Image<Bgra32>? ConvertToImage(this Texture2D texture, bool flip)
    {
        ArgumentNullException.ThrowIfNull(texture);
        if (texture.m_Width <= 0 || texture.m_Height <= 0)
        {
            return null;
        }

        var pixelCount = checked(texture.m_Width * texture.m_Height);
        var byteCount = checked(pixelCount * 4);
        var pixels = ArrayPool<byte>.Shared.Rent(byteCount);
        try
        {
            var converter = new Texture2DConverter(texture);
            if (!converter.DecodeTexture2D(pixels))
            {
                return null;
            }

            var image = Image.LoadPixelData<Bgra32>(
                ImageConfiguration,
                pixels.AsSpan(0, byteCount),
                texture.m_Width,
                texture.m_Height);

            if (flip)
            {
                image.Mutate(context => context.Flip(FlipMode.Vertical));
            }

            return image;
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(pixels, clearArray: true);
        }
    }
}
