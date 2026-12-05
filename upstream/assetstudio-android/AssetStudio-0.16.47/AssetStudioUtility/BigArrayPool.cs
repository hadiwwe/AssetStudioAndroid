using System.Buffers;

namespace AssetStudio
{
    // Kept in the Android utility layer because the newer parser core uses ArrayPool directly.
    public static class BigArrayPool<T>
    {
        private static readonly ArrayPool<T> s_shared = ArrayPool<T>.Create(64 * 1024 * 1024, 3);
        public static ArrayPool<T> Shared => s_shared;
    }
}
