// SPDX-License-Identifier: Apache-2.0
#include <jni.h>
#include <astcenc.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <new>
#include <vector>

namespace {
constexpr uint64_t kMaxPixels = 8ULL * 1024ULL * 1024ULL;
constexpr uint64_t kMaxCompressedBytes = 128ULL * 1024ULL * 1024ULL;

float halfToFloat(uint16_t value) {
    const uint32_t sign = static_cast<uint32_t>(value & 0x8000U) << 16U;
    uint32_t exponent = (value >> 10U) & 0x1FU;
    uint32_t mantissa = value & 0x03FFU;
    uint32_t bits = 0;
    if (exponent == 0) {
        if (mantissa == 0) {
            bits = sign;
        } else {
            int shift = 0;
            while ((mantissa & 0x0400U) == 0U) {
                mantissa <<= 1U;
                ++shift;
            }
            mantissa &= 0x03FFU;
            const uint32_t exp32 = static_cast<uint32_t>(127 - 15 - shift + 1);
            bits = sign | (exp32 << 23U) | (mantissa << 13U);
        }
    } else if (exponent == 0x1FU) {
        bits = sign | 0x7F800000U | (mantissa << 13U);
    } else {
        exponent = exponent + (127U - 15U);
        bits = sign | (exponent << 23U) | (mantissa << 13U);
    }
    float result = 0.0F;
    static_assert(sizeof(result) == sizeof(bits), "float must be 32-bit");
    __builtin_memcpy(&result, &bits, sizeof(result));
    return result;
}

uint8_t toUnorm8(float value) {
    if (!std::isfinite(value)) return 0;
    value = std::max(0.0F, std::min(1.0F, value));
    return static_cast<uint8_t>(std::lround(value * 255.0F));
}

jbyteArray decodeAstc(
    JNIEnv* env,
    jbyteArray compressed,
    jint width,
    jint height,
    jint blockX,
    jint blockY,
    jint profileValue
) {
    if (compressed == nullptr || width <= 0 || height <= 0 ||
        blockX <= 0 || blockY <= 0) return nullptr;

    const uint64_t pixels = static_cast<uint64_t>(width) * static_cast<uint64_t>(height);
    if (pixels == 0 || pixels > kMaxPixels || pixels > std::numeric_limits<jsize>::max() / 4) {
        return nullptr;
    }

    const uint64_t blocksX = (static_cast<uint64_t>(width) + blockX - 1U) / blockX;
    const uint64_t blocksY = (static_cast<uint64_t>(height) + blockY - 1U) / blockY;
    const uint64_t expectedBytes = blocksX * blocksY * 16ULL;
    const jsize inputLength = env->GetArrayLength(compressed);
    if (expectedBytes != static_cast<uint64_t>(inputLength) ||
        expectedBytes > kMaxCompressedBytes) return nullptr;

    astcenc_profile profile = ASTCENC_PRF_LDR;
    if (profileValue == 1) profile = ASTCENC_PRF_LDR_SRGB;
    else if (profileValue == 2) profile = ASTCENC_PRF_HDR;
    else if (profileValue != 0) return nullptr;

    std::vector<uint8_t> output;
    std::vector<uint16_t> hdrOutput;
    try {
        output.resize(static_cast<size_t>(pixels) * 4U);
        if (profile == ASTCENC_PRF_HDR) hdrOutput.resize(static_cast<size_t>(pixels) * 4U);
    } catch (const std::bad_alloc&) {
        return nullptr;
    }

    jbyte* input = env->GetByteArrayElements(compressed, nullptr);
    if (input == nullptr) return nullptr;

    astcenc_config config{};
    astcenc_context* context = nullptr;
    astcenc_error status = astcenc_config_init(
        profile,
        static_cast<unsigned int>(blockX),
        static_cast<unsigned int>(blockY),
        1,
        ASTCENC_PRE_FASTEST,
        ASTCENC_FLG_DECOMPRESS_ONLY,
        &config
    );
    if (status == ASTCENC_SUCCESS) {
        status = astcenc_context_alloc(&config, 1, &context, nullptr);
    }

    if (status == ASTCENC_SUCCESS && context != nullptr) {
        void* slices[1] = {
            profile == ASTCENC_PRF_HDR
                ? static_cast<void*>(hdrOutput.data())
                : static_cast<void*>(output.data())
        };
        astcenc_image image{};
        image.dim_x = static_cast<unsigned int>(width);
        image.dim_y = static_cast<unsigned int>(height);
        image.dim_z = 1;
        image.data_type = profile == ASTCENC_PRF_HDR ? ASTCENC_TYPE_F16 : ASTCENC_TYPE_U8;
        image.data = slices;

        const astcenc_swizzle swizzle{
            ASTCENC_SWZ_R, ASTCENC_SWZ_G, ASTCENC_SWZ_B, ASTCENC_SWZ_A
        };
        status = astcenc_decompress_image(
            context,
            reinterpret_cast<const uint8_t*>(input),
            static_cast<size_t>(inputLength),
            &image,
            &swizzle,
            0
        );
    }

    if (context != nullptr) astcenc_context_free(context);
    env->ReleaseByteArrayElements(compressed, input, JNI_ABORT);
    if (status != ASTCENC_SUCCESS) return nullptr;

    if (profile == ASTCENC_PRF_HDR) {
        for (size_t i = 0; i < static_cast<size_t>(pixels); ++i) {
            const size_t p = i * 4U;
            output[p] = toUnorm8(halfToFloat(hdrOutput[p]));
            output[p + 1] = toUnorm8(halfToFloat(hdrOutput[p + 1]));
            output[p + 2] = toUnorm8(halfToFloat(hdrOutput[p + 2]));
            output[p + 3] = toUnorm8(halfToFloat(hdrOutput[p + 3]));
        }
    }

    // Android ARGB_8888 bitmap storage is BGRA byte order on supported Android ABIs.
    for (size_t i = 0; i < static_cast<size_t>(pixels); ++i) {
        const size_t p = i * 4U;
        std::swap(output[p], output[p + 2]);
    }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(output.size()));
    if (result == nullptr) return nullptr;
    env->SetByteArrayRegion(
        result, 0, static_cast<jsize>(output.size()),
        reinterpret_cast<const jbyte*>(output.data())
    );
    return result;
}
} // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_assetstudio_android_AstcNativeDecoder_decodeNative(
    JNIEnv* env,
    jobject,
    jbyteArray compressed,
    jint width,
    jint height,
    jint blockX,
    jint blockY,
    jint profile
) {
    try {
        return decodeAstc(env, compressed, width, height, blockX, blockY, profile);
    } catch (...) {
        return nullptr;
    }
}
