package com.stardust.autojs.core.image;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.os.Build;
import android.os.Process;

import java.nio.ByteBuffer;

/** Shared Bitmap adapter for the Rhino and Node color search paths. */
public final class BitmapColorSearch {
    private BitmapColorSearch() { }

    public static int[] find(Bitmap bitmap, int color, int[] offsets, int threshold,
                             int x, int y, int width, int height, int max) {
        int fw = bitmap.getWidth();
        int fh = bitmap.getHeight();
        if (canReadDirectly(bitmap)) {
            int[] direct = bitmap.hasAlpha()
                    ? NativeColorSearch.tryFindPremultipliedBitmap(bitmap, PremultipliedColors.LOOKUP, fw, fh,
                            color, offsets, threshold, x, y, width, height, max)
                    : NativeColorSearch.tryFindOpaqueBitmap(bitmap, fw, fh, color, offsets,
                            threshold, x, y, width, height, max);
            if (direct != null) return direct;
        }

        int[] bounds = NativeColorSearch.copyBounds(fw, fh, offsets, x, y, width, height);
        int[] pixels = new int[bounds[2] * bounds[3]];
        bitmap.getPixels(pixels, 0, bounds[2], bounds[0], bounds[1], bounds[2], bounds[3]);
        int[] packed = NativeColorSearch.find(pixels, bounds[2], bounds[3], color, offsets, threshold,
                x - bounds[0], y - bounds[1], width, height, max);
        for (int i = 0; i < packed.length; i += 2) {
            packed[i] += bounds[0];
            packed[i + 1] += bounds[1];
        }
        return packed;
    }

    private static boolean canReadDirectly(Bitmap bitmap) {
        if (bitmap.isRecycled() || bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
            return false;
        }
        if (Build.VERSION.SDK_INT < 26) return !bitmap.hasAlpha();
        ColorSpace colorSpace = bitmap.getColorSpace();
        if (colorSpace == null) return false;
        if (!bitmap.hasAlpha()) return colorSpace.isSrgb();
        return bitmap.isPremultiplied() && Process.is64Bit()
                && colorSpace.getId() == ColorSpace.Named.SRGB.ordinal();
    }

    // The legacy capture copies these same bytes into an sRGB, premultiplied Bitmap.
    static int[] findCapturePlane(ByteBuffer rgba, int fw, int fh, int rowStride, int color,
                                  int[] offsets, int threshold, int x, int y, int width, int height, int max) {
        if (Build.VERSION.SDK_INT < 26 || !Process.is64Bit()) return null;
        return NativeColorSearch.tryFindCapturePlane(rgba, PremultipliedColors.LOOKUP, fw, fh,
                rowStride, color, offsets, threshold, x, y, width, height, max);
    }

    private static final class PremultipliedColors {
        private static final int CHANNEL_VALUES = 256;
        private static final ByteBuffer LOOKUP = calibrate();

        /** Read Android's conversion table once, including its exact channel rounding. */
        private static ByteBuffer calibrate() {
            if (!NativeColorSearch.isNativeAvailable()) return null;
            Bitmap probe = null;
            try {
                probe = Bitmap.createBitmap(CHANNEL_VALUES, CHANNEL_VALUES, Bitmap.Config.ARGB_8888);
                if (!probe.isPremultiplied() || probe.getRowBytes() != CHANNEL_VALUES * 4) return null;

                int count = CHANNEL_VALUES * CHANNEL_VALUES;
                ByteBuffer raw = ByteBuffer.allocateDirect(count * 4);
                for (int alpha = 0; alpha < CHANNEL_VALUES; alpha++) {
                    for (int value = 0; value < CHANNEL_VALUES; value++) {
                        int red = value <= alpha ? value : 0;
                        raw.put((byte) red).put((byte) (alpha - red))
                                .put((byte) nextChannel(red, alpha)).put((byte) alpha);
                    }
                }
                raw.rewind();
                probe.copyPixelsFromBuffer(raw);
                int[] pixels = new int[count];
                probe.getPixels(pixels, 0, CHANNEL_VALUES, 0, 0, CHANNEL_VALUES, CHANNEL_VALUES);

                ByteBuffer lookup = ByteBuffer.allocateDirect(count);
                for (int alpha = 0; alpha < CHANNEL_VALUES; alpha++) {
                    int row = alpha * CHANNEL_VALUES;
                    int previous = 0;
                    for (int value = 0; value <= alpha; value++) {
                        int color = pixels[row + value];
                        int straight = (color >>> 16) & 255;
                        if ((color >>> 24) != alpha || straight < previous
                                || (alpha == 255 && straight != value) || (alpha == 0 && straight != 0)) return null;
                        lookup.put(row + value, (byte) straight);
                        previous = straight;
                    }
                }

                // Verify independent channel conversion and the platform's single-pixel row path.
                int[] column = new int[CHANNEL_VALUES];
                for (int value = 0; value < CHANNEL_VALUES; value++) {
                    probe.getPixels(column, 0, 1, value, 0, 1, CHANNEL_VALUES);
                    for (int alpha = value; alpha < CHANNEL_VALUES; alpha++) {
                        int row = alpha * CHANNEL_VALUES;
                        int color = pixels[row + value];
                        if (color != column[alpha]
                                || ((color >>> 8) & 255) != (lookup.get(row + alpha - value) & 255)
                                || (color & 255) != (lookup.get(row + nextChannel(value, alpha)) & 255)) return null;
                    }
                }
                return lookup;
            } catch (RuntimeException unsupported) {
                return null;
            } finally {
                if (probe != null) probe.recycle();
            }
        }

        private static int nextChannel(int value, int alpha) {
            return value < alpha ? value + 1 : 0;
        }
    }
}
