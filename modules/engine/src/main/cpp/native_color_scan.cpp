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
#endif
