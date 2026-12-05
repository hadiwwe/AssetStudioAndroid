using System;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.PixelFormats;
using SixLabors.ImageSharp.Processing;
using System.IO;

namespace AssetStudio
{
    public static class Texture2DExtensions
    {
        public static Image<Bgra32> ConvertToImage(this Texture2D m_Texture2D, bool flip)
        {
            var converter = new Texture2DConverter(m_Texture2D);
            if (!converter.CanDecode || converter.Width <= 0 || converter.Height <= 0)
            {
                return null;
            }
            var pixelCount = (long)converter.Width * converter.Height;
            if (pixelCount <= 0 || pixelCount > int.MaxValue / 4)
            {
                return null;
            }
            var buff = BigArrayPool<byte>.Shared.Rent((int)(pixelCount * 4));
            try
            {
                if (converter.DecodeTexture2D(buff))
                {
                    try
                    {
                        var image = Image.LoadPixelData<Bgra32>(buff, converter.Width, converter.Height);
                        if (flip)
                        {
                            image.Mutate(x => x.Flip(FlipMode.Vertical));
                        }
                        return image;
                    }
                    catch
                    {
                        return null;
                    }
                }
                return null;
            }
            finally
            {
                BigArrayPool<byte>.Shared.Return(buff);
            }
        }

        /// <summary>
        /// Converts one Texture2DArray slice to an image stream.
        /// </summary>
        public static MemoryStream ConvertSliceToStream(this Texture2DArray textureArray, int index, ImageFormat imageFormat, bool flip)
        {
            var image = ConvertSliceToImage(textureArray, index, flip);
            if (image != null)
            {
                using (image)
                {
                    return image.ConvertToStream(imageFormat);
                }
            }
            return null;
        }

        private static Image<Bgra32> ConvertSliceToImage(Texture2DArray textureArray, int index, bool flip)
        {
            if (index < 0 || index >= textureArray.m_Depth)
            {
                throw new ArgumentOutOfRangeException(nameof(index));
            }

            var sliceSize = textureArray.SliceSize;
            if (sliceSize <= 0 || textureArray.image_data == null ||
                !textureArray.m_Format.TryGetTextureFormat(out var textureFormat))
            {
                return null;
            }

            var pixelCount = (long)textureArray.m_Width * textureArray.m_Height;
            if (pixelCount <= 0 || pixelCount > int.MaxValue / 4)
            {
                return null;
            }

            var slice = textureArray.image_data.Slice((long)index * sliceSize, sliceSize);
            var converter = new Texture2DConverter(
                slice,
                textureArray.m_Width,
                textureArray.m_Height,
                textureFormat,
                textureArray.version,
                textureArray.platform);

            if (!converter.CanDecode)
            {
                return null;
            }

            var buff = BigArrayPool<byte>.Shared.Rent((int)(pixelCount * 4));
            try
            {
                if (!converter.DecodeTexture2D(buff))
                {
                    return null;
                }

                var image = Image.LoadPixelData<Bgra32>(buff, converter.Width, converter.Height);
                if (flip)
                {
                    image.Mutate(x => x.Flip(FlipMode.Vertical));
                }
                return image;
            }
            finally
            {
                BigArrayPool<byte>.Shared.Return(buff);
            }
        }

        public static MemoryStream ConvertToStream(this Texture2D m_Texture2D, ImageFormat imageFormat, bool flip)
        {
            var image = ConvertToImage(m_Texture2D, flip);
            if (image != null)
            {
                using (image)
                {
                    return image.ConvertToStream(imageFormat);
                }
            }
            return null;
        }
    }
}
