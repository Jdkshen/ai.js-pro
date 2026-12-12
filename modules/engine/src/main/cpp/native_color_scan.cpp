#include <jni.h>
#include "color_scan.h"
#ifdef __ANDROID__
#include <android/bitmap.h>
#include <limits>
#endif

namespace {
std::vector<aijs_color::Offset> readOffsets(JNIEnv* env, jintArray rawOffsets) {
    const jsize length = env->GetArrayLength(rawOffsets);
    if (length == 0) return {};
    std::vector<jint> values(static_cast<size_t>(length));
    env->GetIntArrayRegion(rawOffsets, 0, length, values.data());
    if (env->ExceptionCheck()) return {};
    std::vector<aijs_color::Offset> offsets;
    offsets.reserve(static_cast<size_t>(length / 3));
    for (jsize i = 0; i + 2 < length; i += 3)
        offsets.push_back({values[i], values[i + 1], static_cast<uint32_t>(values[i + 2])});
    return offsets;
}

jintArray packedResult(JNIEnv* env, const std::vector<jint>& out) {
    auto result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result && !out.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}
} // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_com_stardust_autojs_core_image_NativeColorSearch_nativeScan(
        JNIEnv* env, jclass, jintArray argb, jobject rgba, jint fw, jint fh,
        jint rowStride, jint pixelStride, jint color, jintArray rawOffsets,
        jint threshold, jint x, jint y, jint width, jint height, jint max) {
    const auto offsets = readOffsets(env, rawOffsets);
    if (env->ExceptionCheck()) return nullptr;
    std::vector<jint> out;
    auto emit = [&](int px, int py) {
        out.push_back(px); out.push_back(py);
        return out.size() / 2 < static_cast<size_t>(max);
    };
    if (argb != nullptr) {
        // GetIntArrayElements may pin or copy depending on ART. One bulk transfer,
        // never a Bitmap.getPixel/JNI transition for each candidate and offset.
        jint* pixels = env->GetIntArrayElements(argb, nullptr);
        if (!pixels) return nullptr;
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
        const int red = 1, blue = 3;
#else
        const int red = 2, blue = 0;
#endif
        aijs_color::scan(reinterpret_cast<const uint8_t*>(pixels), fw, fh,
                std::ptrdiff_t(fw) * 4, 4, red, blue, static_cast<uint32_t>(color), offsets,
                threshold, x, y, width, height, emit);
        env->ReleaseIntArrayElements(argb, pixels, JNI_ABORT);
    } else {
        const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgba));
        aijs_color::scan(data, fw, fh, rowStride, pixelStride, 0, 2, static_cast<uint32_t>(color),
                offsets, threshold, x, y, width, height, emit);
    }
    return packedResult(env, out);
}

#ifdef __ANDROID__
namespace {
template<bool Premultiplied>
jintArray scanBitmap(
        JNIEnv* env, jobject bitmap, jint fw, jint fh, jint color, jintArray rawOffsets,
        jint threshold, jint x, jint y, jint width, jint height, jint max, const uint8_t* straight) {
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS
            || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || info.width != static_cast<uint32_t>(fw) || info.height != static_cast<uint32_t>(fh)
            || info.stride < uint64_t(info.width) * 4
            || uint64_t(info.stride) * info.height > std::numeric_limits<std::ptrdiff_t>::max()) return nullptr;

    const auto offsets = readOffsets(env, rawOffsets);
    if (env->ExceptionCheck()) return nullptr;
    std::vector<jint> out;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return nullptr;
    {
        struct UnlockPixels {
            JNIEnv* env;
            jobject bitmap;
            ~UnlockPixels() { AndroidBitmap_unlockPixels(env, bitmap); }
        } unlock{env, bitmap};
        if (!pixels) return nullptr;
        const bool valid = aijs_color::scan<Premultiplied>(
                static_cast<const uint8_t*>(pixels), fw, fh, info.stride, 4, 0, 2,
                static_cast<uint32_t>(color), offsets, threshold, x, y, width, height,
                [&](int px, int py) {
                    out.push_back(px);
                    out.push_back(py);
                    return out.size() / 2 < static_cast<size_t>(max);
                }, straight);
        if (!valid) return nullptr;
    }
    return packedResult(env, out);
}
} // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_com_stardust_autojs_core_image_NativeColorSearch_nativeScanOpaqueBitmap(
        JNIEnv* env, jclass, jobject bitmap, jint fw, jint fh, jint color, jintArray rawOffsets,
        jint threshold, jint x, jint y, jint width, jint height, jint max) {
    return scanBitmap<false>(env, bitmap, fw, fh, color, rawOffsets, threshold, x, y, width, height, max, nullptr);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_stardust_autojs_core_image_NativeColorSearch_nativeScanPremultipliedBitmap(
        JNIEnv* env, jclass, jobject bitmap, jobject lookup, jint fw, jint fh, jint color, jintArray rawOffsets,
        jint threshold, jint x, jint y, jint width, jint height, jint max) {
    if (!lookup || env->GetDirectBufferCapacity(lookup) != 256 * 256) return nullptr;
    const auto* straight = static_cast<const uint8_t*>(env->GetDirectBufferAddress(lookup));
    if (!straight) return nullptr;
    return scanBitmap<true>(env, bitmap, fw, fh, color, rawOffsets, threshold, x, y, width, height, max, straight);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_stardust_autojs_core_image_NativeColorSearch_nativeScanCapturePlane(
        JNIEnv* env, jclass, jobject rgba, jobject lookup, jint fw, jint fh, jint rowStride,
        jint color, jintArray rawOffsets, jint threshold, jint x, jint y, jint width, jint height, jint max) {
    if (!rgba || !lookup || fw <= 0 || fh <= 0 || rowStride < int64_t(fw) * 4
            || env->GetDirectBufferCapacity(lookup) != 256 * 256) return nullptr;
    const int64_t required = int64_t(fh - 1) * rowStride + int64_t(fw) * 4;
    if (required > env->GetDirectBufferCapacity(rgba)
            || required > std::numeric_limits<std::ptrdiff_t>::max()) return nullptr;
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgba));
    const auto* straight = static_cast<const uint8_t*>(env->GetDirectBufferAddress(lookup));
    if (!data || !straight) return nullptr;
    const auto offsets = readOffsets(env, rawOffsets);
    if (env->ExceptionCheck()) return nullptr;
    std::vector<jint> out;
    const bool valid = aijs_color::scan<true>(data, fw, fh, rowStride, 4, 0, 2,
            static_cast<uint32_t>(color), offsets, threshold, x, y, width, height,
            [&](int px, int py) {
                out.push_back(px);
                out.push_back(py);
                return out.size() / 2 < static_cast<size_t>(max);
            }, straight);
    return valid ? packedResult(env, out) : nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_autojs_source_engine_android_Node24CaptureConsentActivity_copyOpaqueRgba(
        JNIEnv* env, jclass, jobject rgba, jint rowStride, jobject bitmap) {
    if (!rgba || !bitmap || rowStride <= 0) return JNI_FALSE;
    AndroidBitmapInfo info{};
    const auto* source = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgba));
    const jlong capacity = env->GetDirectBufferCapacity(rgba);
    if (!source || capacity < 0
            || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS
            || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0)
        return JNI_FALSE;
    const uint64_t rowBytes = uint64_t(info.width) * 4;
    const uint64_t sourceEnd = uint64_t(info.height - 1) * rowStride + rowBytes;
    constexpr auto maxOffset = std::numeric_limits<std::ptrdiff_t>::max();
    if (rowBytes > uint64_t(rowStride) || rowBytes > info.stride
            || sourceEnd > uint64_t(capacity) || sourceEnd > uint64_t(maxOffset)
            || uint64_t(info.stride) * info.height > uint64_t(maxOffset)) return JNI_FALSE;

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        return JNI_FALSE;
    if (pixels == nullptr) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return JNI_FALSE;
    }
    auto* destination = static_cast<uint8_t*>(pixels);
    // Frame alpha is ignored by the Node capture API. Keep RGB intact even for alpha zero.
#if defined(__ARM_NEON) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
    const uint8x16_t opaque = vreinterpretq_u8_u32(vdupq_n_u32(0xff000000U));
#endif
    for (uint32_t y = 0; y < info.height; ++y) {
        const uint8_t* sourceRow = source + std::ptrdiff_t(y) * rowStride;
        uint8_t* destinationRow = destination + std::ptrdiff_t(y) * info.stride;
        size_t x = 0;
#if defined(__ARM_NEON) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
        for (; x + 16 <= rowBytes; x += 16)
            vst1q_u8(destinationRow + x, vorrq_u8(vld1q_u8(sourceRow + x), opaque));
#endif
        for (; x < rowBytes; x += 4) {
            destinationRow[x] = sourceRow[x];
            destinationRow[x + 1] = sourceRow[x + 1];
            destinationRow[x + 2] = sourceRow[x + 2];
            destinationRow[x + 3] = 255;
        }
    }
    return AndroidBitmap_unlockPixels(env, bitmap) == ANDROID_BITMAP_RESULT_SUCCESS
            ? JNI_TRUE : JNI_FALSE;
}
#endif
