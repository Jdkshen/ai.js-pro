package com.stardust.autojs.core.image;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.Random;

import static org.junit.Assert.*;

public class ArgbPixelBandsTest {
    /** Fake Bitmap.getPixels with a padded source, also tracking temporary storage and reads. */
    private static final class Frame implements ArgbPixelBands.Reader {
        final int width, height;
        final int[] data;
        int[] scratch;
        int copied;

        Frame(int width, int height) {
            this.width = width;
            this.height = height;
            this.data = new int[width * height];
        }

        @Override public void read(int[] pixels, int offset, int stride, int x, int y, int w, int h) {
            assertTrue(x >= 0 && y >= 0 && x + w <= width && y + h <= height);
            if (scratch != null) assertSame(scratch, pixels);
            scratch = pixels;
            copied += w * h;
            for (int row = 0; row < h; row++) {
                System.arraycopy(data, (y + row) * width + x, pixels, offset + row * stride, w);
            }
        }
    }

    @Test public void exportKeepsArgbAndByteOrderAcrossBandsAndPartialLastRowGroup() {
        Frame frame = new Frame(1084, 2406);
        for (int i = 0; i < frame.data.length; i++) frame.data[i] = i * 0x1030017;
        frame.data[3 * frame.width + 1] = 0x80112233;
        ByteBuffer result = ArgbPixelBands.copy(frame, 1, 3, 1080, 2400);
        assertTrue(result.isDirect());
        assertEquals(0, result.position());
        assertEquals(1080 * 2400 * 4, result.remaining());
        assertEquals(0x80, result.get(0) & 255);
        assertEquals(1080 * 2400, frame.copied);
        assertTrue(frame.scratch.length <= 128 * 1024);
        for (int y = 3; y < 2403; y++) for (int x = 1; x <= 1080; x++) {
            assertEquals(frame.data[y * frame.width + x], result.getInt());
        }
        assertFalse(result.hasRemaining());
    }

    @Test public void firstMatchDoesNotMaterializeTheRestOfTheFrame() {
        Frame frame = new Frame(1080, 2400);
        frame.data[0] = 0x80223344;
        assertArrayEquals(new int[]{0, 0}, ArgbPixelBands.find(frame, 1080, 2400, 0xff223344,
                new int[0], 0, 0, 0, 1080, 2400, 1));
        assertTrue(frame.copied <= 128 * 1024);
        assertEquals(frame.copied, frame.scratch.length);
    }

    @Test public void offsetsCrossBothBandEdgesAndMayLeaveTheRoi() {
        int[] coords = {2, 3, 250, 251, 270, 252, 509, 587};
        int[] offsets = {-1, -3, 0x334455, 2, 4, 0x556677};
        for (int max : new int[]{1, 3, 4, Integer.MAX_VALUE}) {
            Frame frame = new Frame(512, 592);
            for (int i = 0; i < coords.length; i += 2) {
                int at = coords[i + 1] * 512 + coords[i];
                frame.data[at] = 0x80223344;
                frame.data[at - 3 * 512 - 1] = 0x00334456;
                frame.data[at + 4 * 512 + 2] = 0xff556677;
            }
            int[] hits = ArgbPixelBands.find(frame, 512, 592, 0x223344, offsets,
                    1, 1, 3, 509, 585, max);
            assertArrayEquals(java.util.Arrays.copyOf(coords, Math.min(max, 4) * 2), hits);
            if (max >= 4) assertEquals(512 * 592, frame.copied);
        }
    }

    @Test public void impossibleOffsetsSkipReadsWithoutOverflow() {
        Frame frame = new Frame(16, 16);
        for (int offset : new int[]{Integer.MIN_VALUE, -16, 16, Integer.MAX_VALUE}) {
            assertEquals(0, ArgbPixelBands.find(frame, 16, 16, 0, new int[]{0, offset, 0}, 255,
                    0, 0, 16, 16, 1).length);
        }
        assertNull(frame.scratch);
    }

    @Test public void randomizedBandsMatchOnePassIncludingLargeVerticalOffsets() {
        Random rng = new Random(893763);
        Frame frame = new Frame(793, 539);
        for (int i = 0; i < frame.data.length; i++) frame.data[i] = rng.nextInt();
        for (int n = 0; n < 60; n++) {
            frame.scratch = null;
            frame.copied = 0;
            int x = rng.nextInt(35), y = rng.nextInt(40);
            int w = frame.width - x - rng.nextInt(40);
            int h = frame.height - y - rng.nextInt(45);
            int dy = n % 3 == 0 ? 470 : rng.nextInt(70) - 35;
            int[] offsets = {rng.nextInt(60) - 30, dy, rng.nextInt(), 3, -6, rng.nextInt()};
            int color = rng.nextInt(), t = n % 4 == 0 ? 256 : rng.nextInt(200);
            int max = 1000 + rng.nextInt(9000);
            int[] expected = NativeColorSearch.find(frame.data, frame.width, frame.height, color, offsets,
                    t, x, y, w, h, max);
            assertArrayEquals("iteration " + n, expected, ArgbPixelBands.find(frame, frame.width, frame.height,
                    color, offsets, t, x, y, w, h, max));
            assertTrue(frame.copied <= frame.data.length);
        }
    }

    @Test public void heapRgbaUsesAbsoluteStridesAndPreservesCursor() {
        for (int ps : new int[]{3, 4, 8}) {
            int stride = 7 * ps + 13;
            ByteBuffer rgba = ByteBuffer.allocate(4 * stride);
            rgba.put(stride + ps * 2, (byte) 0x41);
            rgba.put(ps, (byte) 0x70);
            rgba.position(5);
            int[] hits = NativeColorSearch.findRgba(rgba, 7, 4, stride, ps,
                    0xff400000, new int[]{-1, -1, 0x70700000}, 1, 2, 1, 3, 2, 3);
            assertArrayEquals(new int[]{2, 1}, hits);
            assertEquals(5, rgba.position());
        }
    }
}
