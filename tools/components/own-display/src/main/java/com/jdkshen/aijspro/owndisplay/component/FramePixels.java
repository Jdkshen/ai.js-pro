package com.jdkshen.aijspro.owndisplay.component;

import java.nio.ByteBuffer;

/** Pixel layout and the card's visible round signature. No Android dependencies. */
final class FramePixels {
    static final int WIDTH = 540;
    static final int HEIGHT = 840;
    static final int DPI = 240;
    static final int LIMIT = 250_000;

    // Two end marks and sixteen two-bit swatches distinguish every round, even
    // when the accent colour repeats or a queued frame precedes advance().
    static final int MARKS = 18;
    static final int Y = 756;
    private static final int[] INK = {0xffc4d8e4, 0xff85adbe, 0xff4b788d, 0xff173f58};

    static int x(int index) {
        return 66 + index * 24;
    }

    static int ink(int round, int index) {
        if (index == 0) return 0xff193449;
        if (index == MARKS - 1) return 0xffda7959;
        return INK[(round >>> (2 * (index - 1))) & 3];
    }

    static final class Stamp {
        final int round;
        final int left, top, width, height;

        Stamp(int round, int left, int top, int width, int height) {
            this.round = round;
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }
    }

    // ImageReader buffers can have row padding, a non-zero position, and
    // no padding after the final pixel. Never consume the caller's position.
    static int[] read(ByteBuffer rgba, int rowStride, int pixelStride, Stamp stamp) {
        int start = rgba.position();
        long lastRow = (long) (WIDTH - 1) * pixelStride + 4;
        if (pixelStride < 4 || rowStride < lastRow
                || rgba.remaining() < (long) (HEIGHT - 1) * rowStride + lastRow) {
            throw new IllegalArgumentException("屏幕图像的像素布局无效");
        }
        if (stamp == null || stamp.width <= 0 || stamp.height <= 0) return null;
        int y = stamp.top + Math.round(Y * (float) stamp.height / HEIGHT);
        if (y < 0 || y >= HEIGHT) return null;
        for (int i = 0; i < MARKS; i++) {
            int x = stamp.left + Math.round(x(i) * (float) stamp.width / WIDTH);
            if (x < 0 || x >= WIDTH) return null;
            int offset = start + y * rowStride + x * pixelStride;
            int color = ink(stamp.round, i);
            for (int c = 0; c < 3; c++) {
                int expected = (color >>> (16 - c * 8)) & 255;
                if (Math.abs((rgba.get(offset + c) & 255) - expected) > 18) return null;
            }
        }

        // The card has an opaque background. Convert RGBA explicitly rather
        // than depending on native endianness or bitmap row alignment.
        int[] pixels = new int[WIDTH * HEIGHT];
        int dest = 0;
        for (int row = 0; row < HEIGHT; row++) {
            int src = start + row * rowStride;
            for (int col = 0; col < WIDTH; col++, src += pixelStride) {
                pixels[dest++] = 0xff000000 | ((rgba.get(src) & 255) << 16)
                        | ((rgba.get(src + 1) & 255) << 8) | (rgba.get(src + 2) & 255);
            }
        }
        return pixels;
    }

    private FramePixels() {}
}
