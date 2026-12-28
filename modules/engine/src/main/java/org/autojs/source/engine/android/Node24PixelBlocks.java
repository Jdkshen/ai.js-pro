// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.WritableByteChannel;

/** Bounded, tightly packed output shared by regular files and anonymous memory files. */
final class Node24PixelBlocks {
    private Node24PixelBlocks() {}

    interface Source {
        // The provider supplies straight ARGB values, respecting the original bitmap's stride.
        void read(int[] dest, int x, int y, int width, int height) throws IOException;
    }

    interface NanoClock { long now(); }

    static final class Times {
        final NanoClock clock;
        long getPixelsNs, packNs, writeNs;
        int blocks;

        Times(NanoClock clock) { this.clock = clock; }
    }

    /** Match OpenCV COLOR_RGBA2GRAY (yuv_shift=14) in both inline and file exports. */
    static int gray(int r, int g, int b) {
        return (r * 4899 + g * 9617 + b * 1868 + 8192) >> 14;
    }

    // Inline gray output is already allocated. Reuse it directly without a second byte slab.
    static void readGray(Source source, int x, int y, int width, int height, int[] pixels, byte[] out)
            throws IOException {
        if (pixels.length == 0 || width <= 0 || height <= 0 || (long) width * height != out.length)
            throw new IllegalArgumentException("Invalid gray region");
        int columns = Math.min(pixels.length, width);
        int step = pixels.length / columns;
        int cursor = 0;
        for (int row = 0; row < height; row += step) {
            int h = Math.min(height - row, step);
            for (int col = 0; col < width; col += columns) {
                int w = Math.min(width - col, columns);
                source.read(pixels, x + col, y + row, w, h);
                for (int i = 0; i < w * h; i++) {
                    int p = pixels[i];
                    out[cursor++] = (byte) gray((p >>> 16) & 255, (p >>> 8) & 255, p & 255);
                }
            }
        }
    }

    // A long, single-row region is split horizontally. Otherwise each read covers complete rows.
    static void write(Source source, int x, int y, int width, int height, boolean argb,
                      int[] pixels, ByteBuffer slab, WritableByteChannel out, Times times)
            throws IOException {
        final int stride = argb ? 4 : 1;
        final int budget = Math.min(pixels.length, slab.capacity() / stride);
        if (budget <= 0 || x < 0 || y < 0 || width <= 0 || height <= 0
                || width > Integer.MAX_VALUE - x || height > Integer.MAX_VALUE - y) {
            throw new IllegalArgumentException("Invalid pixel block dimensions");
        }
        slab.clear();
        slab.order(ByteOrder.LITTLE_ENDIAN);
        final IntBuffer ints = argb ? slab.asIntBuffer() : null;
        final int blockRows = Math.max(1, budget / width);
        for (int row = 0; row < height; ) {
            int rows = Math.min(blockRows, height - row);
            for (int col = 0; col < width; ) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int columns = Math.min(budget, width - col);
                int count = rows * columns;
                long t = times == null ? 0 : times.clock.now();
                source.read(pixels, x + col, y + row, columns, rows);
                if (times != null) {
                    long now = times.clock.now();
                    times.getPixelsNs += now - t;
                    t = now;
                }
                slab.clear();
                if (argb) {
                    // Bitmap.getPixels already converts color spaces/unpremultiplies alpha.
                    // Bulk-copy straight ARGB ints into little-endian bytes (B G R A).
                    ints.clear();
                    ints.put(pixels, 0, count);
                } else {
                    for (int i = 0; i < count; i++) {
                        int p = pixels[i];
                        slab.put((byte) gray((p >>> 16) & 255, (p >>> 8) & 255, p & 255));
                    }
                    slab.position(0);
                }
                slab.limit(count * stride);
                if (times != null) {
                    long now = times.clock.now();
                    times.packNs += now - t;
                    t = now;
                }
                while (slab.hasRemaining()) {
                    if (out.write(slab) <= 0) throw new IOException("像素写入未取得进展");
                }
                if (times != null) {
                    times.writeNs += times.clock.now() - t;
                    times.blocks++;
                }
                col += columns;
            }
            row += rows;
        }
    }
}
