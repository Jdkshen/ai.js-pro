package com.stardust.autojs.core.image;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;

/** Bitmap.getPixels fallback. Never retain a frame or a scratch array between calls. */
final class ArgbPixelBands {
    // 512 KiB for common frames. Always fit at least one row plus any offset samples.
    private static final int TARGET_PIXELS = 128 * 1024;

    interface Reader {
        void read(int[] pixels, int offset, int stride, int x, int y, int width, int height);
    }

    private ArgbPixelBands() { }

    static ByteBuffer copy(Reader source, int x, int y, int width, int height) {
        if ((long) width * height > Integer.MAX_VALUE / 4) {
            throw new IllegalArgumentException("Pixel buffer is too large");
        }
        ByteBuffer buffer = ByteBuffer.allocateDirect(width * height * 4);
        // Keep PixelBuffer's existing ARGB int byte order. The view has its own position.
        IntBuffer out = buffer.asIntBuffer();
        int step = Math.min(height, Math.max(1, TARGET_PIXELS / width));
        int[] pixels = new int[width * step];
        for (int row = 0; row < height; ) {
            int rows = Math.min(step, height - row);
            source.read(pixels, 0, width, x, y + row, width, rows);
            out.put(pixels, 0, width * rows);
            row += rows;
        }
        return buffer;
    }

    static int[] find(Reader source, int fw, int fh, int color, int[] offsets, int threshold,
                      int x, int y, int width, int height, int max) {
        NativeColorSearch.validate(fw, fh, offsets, x, y, width, height, max);
        int minX = 0, maxX = 0, minY = 0, maxY = 0;
        for (int i = 0; i < offsets.length; i += 3) {
            minX = Math.min(minX, offsets[i]);
            maxX = Math.max(maxX, offsets[i]);
            minY = Math.min(minY, offsets[i + 1]);
            maxY = Math.max(maxY, offsets[i + 1]);
        }
        // Anchors must be in the ROI, but probes can be anywhere in the frame.
        // Reject impossible offsets before negating them (including Integer.MIN_VALUE).
        if (minX <= -fw || maxX >= fw || minY <= -fh || maxY >= fh) return new int[0];
        int left = Math.max(x, -minX), right = Math.min(x + width, fw - maxX);
        int top = Math.max(y, -minY), bottom = Math.min(y + height, fh - maxY);
        if (left >= right || top >= bottom) return new int[0];

        int originX = left + minX;
        int stride = right + maxX - originX;
        int overlap = maxY - minY;
        // For wide vertical offsets, process at least as many rows as we carry.
        // This keeps copying linear even when the pattern spans most of the screen.
        int step = Math.min(bottom - top, Math.max(Math.max(1, overlap), TARGET_PIXELS / stride - overlap));
        int[] pixels = new int[stride * (step + overlap)];
        ArrayList<int[]> chunks = new ArrayList<>();
        int count = 0;
        for (int row = top; row < bottom && count < max; ) {
            int rows = Math.min(step, bottom - row);
            int kept = row == top ? 0 : overlap;
            if (kept > 0) System.arraycopy(pixels, step * stride, pixels, 0, kept * stride);
            int originY = row + minY;
            source.read(pixels, kept * stride, stride, originX, originY + kept, stride, rows + overlap - kept);
            int[] hits = NativeColorSearch.find(pixels, stride, rows + overlap, color, offsets, threshold,
                    -minX, -minY, right - left, rows, max - count);
            if (hits.length != 0) {
                for (int i = 0; i < hits.length; i += 2) {
                    hits[i] += originX;
                    hits[i + 1] += originY;
                }
                chunks.add(hits);
                count += hits.length / 2;
            }
            row += rows;
        }
        if (chunks.size() == 1) return chunks.get(0);
        int[] result = new int[count * 2];
        int cursor = 0;
        for (int[] chunk : chunks) {
            System.arraycopy(chunk, 0, result, cursor, chunk.length);
            cursor += chunk.length;
        }
        return result;
    }
}
