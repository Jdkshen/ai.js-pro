package com.stardust.autojs.core.image;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** One bulk call for first/all multi-color matches. RGB tolerance ignores alpha. */
public final class NativeColorSearch {
    private static final boolean NATIVE_AVAILABLE;
    static {
        boolean available;
        try {
            System.loadLibrary("quickjs");
            System.loadLibrary("quickjs_jni");
            // An older runtime may load successfully but lack this JNI entry.
            available = nativeScan(new int[]{0}, null, 1, 1, 0, 4, 0, new int[0],
                    0, 0, 0, 1, 1, 1).length == 2;
        } catch (LinkageError unavailable) {
            // JVM tests and deliberately trimmed runtimes retain identical Java semantics.
            available = false;
        }
        NATIVE_AVAILABLE = available;
    }
    private static volatile boolean bitmapScanAvailable = NATIVE_AVAILABLE;
    private static volatile boolean premultipliedBitmapScanAvailable = NATIVE_AVAILABLE;
    private static volatile boolean capturePlaneScanAvailable = NATIVE_AVAILABLE;

    private NativeColorSearch() { }
    public static boolean isNativeAvailable() { return NATIVE_AVAILABLE; }

    /** Returns null when a runtime with an older native library needs the copy path. */
    static int[] tryFindOpaqueBitmap(Object bitmap, int fw, int fh, int color, int[] offsets,
                                     int threshold, int x, int y, int width, int height, int max) {
        if (!bitmapScanAvailable) return null;
        validate(fw, fh, offsets, x, y, width, height, max);
        try {
            return nativeScanOpaqueBitmap(bitmap, fw, fh, color, offsets, threshold, x, y, width, height, max);
        } catch (UnsatisfiedLinkError unavailable) {
            bitmapScanAvailable = false;
            return null;
        }
    }

    static int[] tryFindPremultipliedBitmap(Object bitmap, ByteBuffer lookup, int fw, int fh,
                                            int color, int[] offsets, int threshold,
                                            int x, int y, int width, int height, int max) {
        if (!premultipliedBitmapScanAvailable || lookup == null) return null;
        validate(fw, fh, offsets, x, y, width, height, max);
        try {
            return nativeScanPremultipliedBitmap(bitmap, lookup, fw, fh, color, offsets,
                    threshold, x, y, width, height, max);
        } catch (UnsatisfiedLinkError unavailable) {
            premultipliedBitmapScanAvailable = false;
            return null;
        }
    }

    static int[] tryFindCapturePlane(ByteBuffer rgba, ByteBuffer lookup, int fw, int fh,
                                     int rowStride, int color, int[] offsets, int threshold,
                                     int x, int y, int width, int height, int max) {
        if (!capturePlaneScanAvailable || lookup == null) return null;
        validate(fw, fh, offsets, x, y, width, height, max);
        try {
            return nativeScanCapturePlane(rgba, lookup, fw, fh, rowStride, color, offsets,
                    threshold, x, y, width, height, max);
        } catch (UnsatisfiedLinkError unavailable) {
            capturePlaneScanAvailable = false;
            return null;
        }
    }

    /** Bounding rectangle of the ROI and all offset samples, clipped to the source. */
    public static int[] copyBounds(int fw, int fh, int[] offsets, int x, int y, int w, int h) {
        long left = x, top = y, right = (long) x + w, bottom = (long) y + h;
        for (int i = 0; i < offsets.length; i += 3) {
            left = Math.min(left, (long) x + offsets[i]);
            top = Math.min(top, (long) y + offsets[i + 1]);
            right = Math.max(right, (long) x + w + offsets[i]);
            bottom = Math.max(bottom, (long) y + h + offsets[i + 1]);
        }
        int l = (int) Math.max(0, left), t = (int) Math.max(0, top);
        return new int[]{l, t, (int) Math.min(fw, right) - l, (int) Math.min(fh, bottom) - t};
    }

    public static int[] find(int[] pixels, int frameWidth, int frameHeight, int color,
                             int[] offsets, int threshold, int x, int y, int width, int height, int max) {
        validate(frameWidth, frameHeight, offsets, x, y, width, height, max);
        if (pixels == null || (long) frameWidth * frameHeight > pixels.length)
            throw new IllegalArgumentException("findColors: pixel array is shorter than the frame");
        if (NATIVE_AVAILABLE)
            return nativeScan(pixels, null, frameWidth, frameHeight, 0, 4, color, offsets,
                    threshold, x, y, width, height, max);
        return reference((col, row, expected, t) -> matches(pixels[row * frameWidth + col], expected, t),
                frameWidth, frameHeight, color, offsets, threshold, x, y, width, height, max);
    }

    public static int[] findRgba(ByteBuffer rgba, int frameWidth, int frameHeight, int rowStride,
                                 int pixelStride, int color, int[] offsets, int threshold,
                                 int x, int y, int width, int height, int max) {
        validate(frameWidth, frameHeight, offsets, x, y, width, height, max);
        long length = (long) (frameHeight - 1) * rowStride + (long) frameWidth * pixelStride;
        if (rgba == null || pixelStride < 3 || rowStride < (long) frameWidth * pixelStride
                || length > rgba.capacity()) throw new IllegalArgumentException("findColors: invalid RGBA strides/capacity");
        if (NATIVE_AVAILABLE && rgba.isDirect())
            return nativeScan(null, rgba, frameWidth, frameHeight, rowStride, pixelStride, color,
                    offsets, threshold, x, y, width, height, max);
        // Absolute reads preserve the caller's position and avoid converting the entire
        // frame when only a small ROI or the first match is needed.
        if (length - pixelStride + 3 > rgba.limit())
            throw new IndexOutOfBoundsException("findColors: RGBA limit shorter than the frame");
        return reference((col, row, expected, t) -> {
            int at = row * rowStride + col * pixelStride;
            return Math.abs((rgba.get(at) & 255) - ((expected >>> 16) & 255)) <= t
                    && Math.abs((rgba.get(at + 1) & 255) - ((expected >>> 8) & 255)) <= t
                    && Math.abs((rgba.get(at + 2) & 255) - (expected & 255)) <= t;
        }, frameWidth, frameHeight, color, offsets, threshold, x, y, width, height, max);
    }

    static void validate(int fw, int fh, int[] offsets, int x, int y, int w, int h, int max) {
        if (fw <= 0 || fh <= 0 || (long) fw * fh > Integer.MAX_VALUE || x < 0 || y < 0
                || w <= 0 || h <= 0 || (long) x + w > fw || (long) y + h > fh || max < 1
                || offsets == null || offsets.length % 3 != 0 || offsets.length > 4096 * 3)
            throw new IllegalArgumentException("findColors: invalid frame, region, offsets or max");
    }

    private static boolean matches(int pixel, int color, int t) {
        return Math.abs(((pixel >>> 16) & 255) - ((color >>> 16) & 255)) <= t
                && Math.abs(((pixel >>> 8) & 255) - ((color >>> 8) & 255)) <= t
                && Math.abs((pixel & 255) - (color & 255)) <= t;
    }

    private interface PixelMatcher {
        boolean matches(int col, int row, int expected, int t);
    }

    // Portable fallback is deliberately simple and independent of the native filter.
    private static int[] reference(PixelMatcher pixels, int fw, int fh, int color, int[] offsets,
                                    int threshold, int x, int y, int width, int height, int max) {
        int t = Math.max(0, Math.min(255, threshold));
        int capacity = (int) Math.min(128L, Math.min((long) max * 2, (long) width * height * 2));
        int[] out = new int[capacity]; int count = 0;
        for (int row = y; row < y + height; row++) for (int col = x; col < x + width; col++) {
            if (!pixels.matches(col, row, color, t)) continue;
            boolean found = true;
            for (int i = 0; i < offsets.length; i += 3) {
                long px = (long) col + offsets[i], py = (long) row + offsets[i + 1];
                if (px < 0 || py < 0 || px >= fw || py >= fh
                        || !pixels.matches((int) px, (int) py, offsets[i + 2], t)) {
                    found = false; break;
                }
            }
            if (!found) continue;
            if (count + 2 > out.length) out = Arrays.copyOf(out, (int) Math.min(Integer.MAX_VALUE - 8L,
                    Math.max((long) count + 2, (long) out.length * 2)));
            out[count++] = col; out[count++] = row;
            if (count / 2 >= max) return out.length == count ? out : Arrays.copyOf(out, count);
        }
        return out.length == count ? out : Arrays.copyOf(out, count);
    }

    private static native int[] nativeScan(int[] argb, ByteBuffer rgba, int frameWidth, int frameHeight,
            int rowStride, int pixelStride, int color, int[] offsets, int threshold,
            int x, int y, int width, int height, int max);

    // Object keeps the standalone JNI/fallback tests independent of Android classes.
    private static native int[] nativeScanOpaqueBitmap(Object bitmap, int frameWidth, int frameHeight,
            int color, int[] offsets, int threshold, int x, int y, int width, int height, int max);
    private static native int[] nativeScanPremultipliedBitmap(Object bitmap, ByteBuffer lookup,
            int frameWidth, int frameHeight, int color, int[] offsets, int threshold,
            int x, int y, int width, int height, int max);
    private static native int[] nativeScanCapturePlane(ByteBuffer rgba, ByteBuffer lookup,
            int frameWidth, int frameHeight, int rowStride, int color, int[] offsets, int threshold,
            int x, int y, int width, int height, int max);
}
