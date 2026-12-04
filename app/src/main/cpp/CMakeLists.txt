cmake_minimum_required(VERSION 3.22.1)
project(assetstudio_astc_bridge LANGUAGES C CXX)

include(FetchContent)

set(ASTCENC_CLI OFF CACHE BOOL "" FORCE)
set(ASTCENC_DECOMPRESSOR ON CACHE BOOL "" FORCE)
set(ASTCENC_WERROR OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_NATIVE OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_AVX2 OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_SSE41 OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_SSE2 OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_SVE_128 OFF CACHE BOOL "" FORCE)
set(ASTCENC_ISA_SVE_256 OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(ASTCENC_ISA_NEON ON CACHE BOOL "" FORCE)
    set(ASTCENC_ISA_NONE OFF CACHE BOOL "" FORCE)
else()
    set(ASTCENC_ISA_NEON OFF CACHE BOOL "" FORCE)
    set(ASTCENC_ISA_NONE ON CACHE BOOL "" FORCE)
endif()

FetchContent_Declare(
    astc_encoder
    GIT_REPOSITORY https://github.com/ARM-software/astc-encoder.git
    GIT_TAG 5.4.0
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(astc_encoder)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(ASTC_DECODER_TARGET astcdec-neon-static)
else()
    set(ASTC_DECODER_TARGET astcdec-none-static)
endif()

add_library(assetstudio_astc SHARED astc_jni.cpp)
target_compile_features(assetstudio_astc PRIVATE cxx_std_17)
target_link_libraries(assetstudio_astc PRIVATE ${ASTC_DECODER_TARGET} log)
