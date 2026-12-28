package com.jdkshen.aijspro.vd;

import java.nio.ByteBuffer;

/** Owner-only scratch for RGBA_8888. A packed view is valid only until the next read. */
final class VdFramePixels {
    static final int MAX_RAW_BYTES = 16 * 1024 * 1024;
    private ByteBuffer scratch;

    static boolean validRegion(int frameWidth, int frameHeight, int x, int y, int width, int height) {
        return x >= 0 && y >= 0 && width > 0 && height > 0
                && width <= frameWidth && height <= frameHeight
                && x <= frameWidth - width && y <= frameHeight - height;
    }

    static int checkedOffset(ByteBuffer source, int stride, int pixelStride,
                             int frameWidth, int frameHeight, int x, int y, int width, int height) {
        if (!validRegion(frameWidth, frameHeight, x, y, width, height)
                || pixelStride != 4 || stride < (long) frameWidth * 4) {
            throw new IllegalArgumentException("unsupported RGBA layout");
        }
        // The final row may end immediately after the last pixel. Never read padding.
        int rowBytes = width * 4;
        long start = source.position() + (long) y * stride + x * 4;
        long end = start + (long) (height - 1) * stride + rowBytes;
        if (end > source.limit()) throw new IllegalArgumentException("short RGBA buffer");
        return (int) start;
    }

    ByteBuffer pack(ByteBuffer source, int stride, int pixelStride,
                    int frameWidth, int frameHeight, int x, int y, int width, int height) {
        int start = checkedOffset(source, stride, pixelStride, frameWidth, frameHeight, x, y, width, height);
        int rowBytes = width * 4;
        int end = start + (height - 1) * stride + rowBytes;
        ByteBuffer window = source.duplicate();
        window.position(start);
        window.limit(end);
        if (stride == rowBytes || height == 1) return window.slice();

        // The range check above also bounds rowBytes * height by source.limit().
        int size = rowBytes * height;
        ByteBuffer out = scratch;
        if (out == null || out.capacity() < size) {
            out = ByteBuffer.allocateDirect(size);
            if (size <= MAX_RAW_BYTES) scratch = out;
        }
        out.clear();
        for (int row = 0; row < height; row++) {
            int offset = start + row * stride;
            window.limit(offset + rowBytes);
            window.position(offset);
            out.put(window);
        }
        out.flip();
        return out;
    }

    boolean hasScratch() { return scratch != null; }
    void clear() { scratch = null; }
}
