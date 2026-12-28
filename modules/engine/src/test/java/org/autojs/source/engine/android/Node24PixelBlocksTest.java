// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;
import static org.autojs.source.engine.android.JvmTestAssertions.assertThrows;

public class Node24PixelBlocksTest {
    private static final int PAD = 0x13579bdf;
    private static final int[] SOURCE = {
            1, 2, 3, 4, 5, PAD, PAD,
            6, 0xffff0000, 0x800000ff, 0x00123456, 7, PAD, PAD,
            8, 0xff00ff00, 0xff010203, 0xffffffff, 9, PAD, PAD,
    };
    private static final Node24PixelBlocks.Source PADDED = (out, x, y, w, h) -> {
        assertTrue(x >= 1 && y >= 1 && x + w <= 4 && y + h <= 3);
        for (int row = 0; row < h; row++) {
            System.arraycopy(SOURCE, (y + row) * 7 + x, out, row * w, w);
        }
    };
    private static final byte[] BGRA = {
            0, 0, -1, -1, -1, 0, 0, -128, 0x56, 0x34, 0x12, 0,
            0, -1, 0, -1, 3, 2, 1, -1, -1, -1, -1, -1
    };

    @Test public void oddCropIsTightlyPackedAcrossVerticalAndHorizontalBlockSplits() throws Exception {
        for (int capacity : new int[] {4, 8, 12, 19, 24, 64}) {
            ByteBuffer reusable = ByteBuffer.allocateDirect(capacity);
            for (boolean argb : new boolean[] {true, false, true}) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Node24PixelBlocks.write(PADDED, 1, 1, 3, 2, argb, new int[6], reusable,
                        Channels.newChannel(out), null);
                assertArrayEquals(argb ? BGRA : new byte[] {76, (byte) 29, 46, (byte) 150, 2, -1},
                        out.toByteArray());
            }
        }
    }

    @Test public void inlineGrayKeepsEveryPixelAcrossRowAndColumnSplits() throws Exception {
        for (int cap : new int[]{1, 2, 3, 5, 6, 99}) {
            byte[] result = new byte[6];
            Node24PixelBlocks.readGray(PADDED, 1, 1, 3, 2, new int[cap], result);
            assertArrayEquals(new byte[] {76, (byte) 29, 46, (byte) 150, 2, -1}, result);
        }
    }

    @Test public void drainsShortWritesAndReportsSeparateTimings() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WritableByteChannel slow = new WritableByteChannel() {
            public boolean isOpen() { return true; }
            public void close() {}
            public int write(ByteBuffer buffer) { out.write(buffer.get()); return 1; }
        };
        Node24PixelBlocks.Times times = new Node24PixelBlocks.Times(new AtomicLong()::incrementAndGet);
        Node24PixelBlocks.write(PADDED, 1, 1, 3, 2, true, new int[3], ByteBuffer.allocate(12),
                slow, times);
        assertArrayEquals(BGRA, out.toByteArray());
        assertEquals(2, times.blocks);
        assertEquals(2, times.getPixelsNs);
        assertEquals(2, times.packNs);
        assertEquals(2, times.writeNs);
    }

    @Test public void rejectsNoProgressAndCancellationWithoutReturningAPartialFrame() {
        WritableByteChannel stuck = new WritableByteChannel() {
            public boolean isOpen() { return true; }
            public void close() {}
            public int write(ByteBuffer buffer) { return 0; }
        };
        assertThrows(IOException.class, () -> Node24PixelBlocks.write(PADDED, 1, 1, 3, 2, true,
                new int[3], ByteBuffer.allocate(12), stuck, null));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> Node24PixelBlocks.write(PADDED,
                    1, 1, 3, 2, true, new int[3], ByteBuffer.allocate(12), stuck, null));
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void strictSharedOptionsAndLegacyRegionOverflow() throws Exception {
        JSONObject request = new JSONObject().put("id", 3).put("capacity", 4);
        Node24Images.checkSharedOptions(request);
        for (Object x : new Object[] { -1, 1.25, Long.MAX_VALUE, "0", JSONObject.NULL }) {
            JSONArray region = new JSONArray().put(x).put(0).put(1).put(1);
            request.put("region", region);
            assertThrows(IllegalArgumentException.class, () -> Node24Images.checkSharedOptions(request));
        }
        assertThrows(IllegalArgumentException.class, () -> Node24Images.parseRegion(
                new JSONArray().put(1).put(0).put(Long.MAX_VALUE).put(1), 2, 2));
        assertThrows(IllegalArgumentException.class, () -> Node24Images.parseRegion(
                new JSONArray().put(0).put(Long.MAX_VALUE).put(1).put(32), 2, 2));
    }
}
