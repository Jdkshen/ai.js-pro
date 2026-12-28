#include <android/bitmap.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

static int rgba_info(JNIEnv *env, jobject bitmap, AndroidBitmapInfo *info) {
    return bitmap && AndroidBitmap_getInfo(env, bitmap, info) == ANDROID_BITMAP_RESULT_SUCCESS &&
           info->format == ANDROID_BITMAP_FORMAT_RGBA_8888 && info->width && info->height &&
           (uint64_t)info->width * 4 <= info->stride &&
           (uint64_t)info->stride * info->height <= SIZE_MAX;
}

// Compare visible RGBA bytes only. The final row of an Image plane may have no padding.
static int equal_rows(const uint8_t *src, size_t pitch, const uint8_t *expected,
                      size_t expected_pitch, size_t row_bytes, size_t rows) {
    if (pitch == row_bytes && expected_pitch == row_bytes)
        return memcmp(src, expected, row_bytes * rows) == 0;
    for (size_t i = 0; i < rows; ++i) {
        if (memcmp(src + i * pitch, expected + i * expected_pitch, row_bytes) != 0) return 0;
    }
    return 1;
}

// expected may be a read-only shared mapping. Never pass it to transfer(), even on mismatch.
static int matches_pixels(JNIEnv *env, const uint8_t *src, size_t pitch,
                          jobject expected, const AndroidBitmapInfo *info) {
    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, expected, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    int result = pixels ? equal_rows(src, pitch, pixels, info->stride,
                                     (size_t)info->width * 4, info->height) : -1;
    if (AndroidBitmap_unlockPixels(env, expected) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    return result;
}

JNIEXPORT jint JNICALL
Java_com_jdkshen_aijspro_vd_VdNativePixels_nativeMatches(
        JNIEnv *env, jclass type, jobject buffer, jint offset, jint limit,
        jint stride, jint width, jint height, jobject expected) {
    (void)type;
    if (!buffer || offset < 0 || limit <= offset || width <= 0 || height <= 0 ||
        stride < (int64_t)width * 4 || (int64_t)offset + (height - 1LL) * stride +
        (int64_t)width * 4 > limit || (*env)->GetDirectBufferCapacity(env, buffer) < limit) return -1;
    const uint8_t *src = (*env)->GetDirectBufferAddress(env, buffer);
    AndroidBitmapInfo info;
    if (!src || !rgba_info(env, expected, &info) || info.width != (uint32_t)width ||
        info.height != (uint32_t)height) return -1;
    return matches_pixels(env, src + offset, stride, expected, &info);
}

JNIEXPORT jint JNICALL
Java_com_jdkshen_aijspro_vd_VdNativePixels_nativeMatchesRegion(
        JNIEnv *env, jclass type, jobject source, jint x, jint y, jobject expected) {
    (void)type;
    AndroidBitmapInfo src, ref;
    if (x < 0 || y < 0 || !rgba_info(env, source, &src) || !rgba_info(env, expected, &ref) ||
        (uint64_t)x + ref.width > src.width || (uint64_t)y + ref.height > src.height) return -1;
    if ((*env)->IsSameObject(env, source, expected)) return 1; // Only a full-size comparison fits.
    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, source, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    size_t offset = (size_t)y * src.stride + (size_t)x * 4;
    int result = pixels ? matches_pixels(env, (const uint8_t *)pixels + offset,
                                         src.stride, expected, &ref) : -1;
    if (AndroidBitmap_unlockPixels(env, source) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    return result;
}

// The plane and software Bitmap are separate allocations. Neither pointer escapes this call.
static int transfer(const uint8_t *src, size_t pitch, uint8_t *out, size_t out_pitch,
                    size_t row_bytes, size_t rows, int compare) {
    size_t row = 0;
    if (compare) {
        for (; row < rows; ++row) {
            if (memcmp(src + row * pitch, out + row * out_pitch, row_bytes) != 0) break;
        }
        if (row == rows) return 1;
    }
    if (pitch == row_bytes && out_pitch == row_bytes) {
        memcpy(out + row * row_bytes, src + row * row_bytes, row_bytes * (rows - row));
        return 0;
    }
    for (; row < rows; ++row) {
        memcpy(out + row * out_pitch, src + row * pitch, row_bytes);
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_jdkshen_aijspro_vd_VdNativePixels_nativeCopy(
        JNIEnv *env, jclass type, jobject buffer, jint offset, jint limit,
        jint stride, jint width, jint height, jobject bitmap, jboolean compare) {
    (void)type;
    if (!buffer || !bitmap || offset < 0 || limit <= offset || width <= 0 || height <= 0 ||
        stride < (int64_t)width * 4 || (int64_t)offset + (height - 1LL) * stride +
        (int64_t)width * 4 > limit) return -1;
    // Android may omit the last row's padding. Read only the visible pixels.
    if ((*env)->GetDirectBufferCapacity(env, buffer) < limit) return -1;
    const uint8_t *src = (*env)->GetDirectBufferAddress(env, buffer);
    AndroidBitmapInfo info;
    if (!src || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width != (uint32_t)width ||
        info.height != (uint32_t)height || info.stride < (uint32_t)width * 4u ||
        (uint64_t)info.stride * info.height > SIZE_MAX) return -1;
    void *dst = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &dst) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    int result = dst ? transfer(src + offset, stride, dst, info.stride, (size_t)width * 4,
                                height, compare) : -1;
    if (AndroidBitmap_unlockPixels(env, bitmap) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    return result;
}
