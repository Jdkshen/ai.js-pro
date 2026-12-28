package com.jdkshen.aijspro.vd;

import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public final class VdFramePixelsTest {
    private final VdFramePixels pixels = new VdFramePixels();

    @Test public void directAddressIncludesBufferPositionAndSkipsPadding() {
        ByteBuffer plane = ByteBuffer.allocateDirect(127);
        plane.position(3);
        plane.limit(55);
        assertEquals(47, VdFramePixels.checkedOffset(plane, 20, 4, 3, 3, 1, 2, 2, 1));
        assertEquals(3, plane.position());
        assertEquals(55, plane.limit());
        plane.limit(54);
        assertThrows(IllegalArgumentException.class,
                () -> VdFramePixels.checkedOffset(plane, 20, 4, 3, 3, 1, 2, 2, 1));
    }

    @Test public void directAddressCannotWrapStrideOrReadBeyondLastPixel() {
        ByteBuffer plane = ByteBuffer.allocateDirect(32);
        assertThrows(IllegalArgumentException.class, () -> VdFramePixels.checkedOffset(
                plane, Integer.MAX_VALUE, 4, 1, Integer.MAX_VALUE, 0, 2, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> VdFramePixels.checkedOffset(
                plane, 8, 4, Integer.MAX_VALUE, 1, 0, 0, 1, 1));
    }

    @Test public void cropIncludesLastRowWithoutPaddingAndPreservesPosition() {
        ByteBuffer plane = ByteBuffer.allocateDirect(3 + 16 + 12);
        plane.position(3);
        plane.putInt(0).putInt(0xFF0000FF).putInt(0x0000FFFF).putInt(0xDEADBEEF);
        plane.putInt(1).putInt(0x01020304).putInt(0x05060708);
        plane.position(3);
        ByteBuffer packed = pixels.pack(plane, 16, 4, 3, 2, 1, 0, 2, 2);
        assertEquals(16, packed.remaining());
        assertEquals(0xFF0000FF, packed.getInt());
        assertEquals(0x0000FFFF, packed.getInt());
        assertEquals(0x01020304, packed.getInt());
        assertEquals(0x05060708, packed.getInt());
        assertEquals(3, plane.position());
        assertEquals(31, plane.limit());
        assertEquals(0x05060708, pixels.pack(plane, 16, 4, 3, 2, 2, 1, 1, 1).getInt());
        ByteBuffer small = pixels.pack(plane, 16, 4, 3, 2, 0, 0, 1, 2);
        assertEquals(8, small.remaining());
        assertEquals(0, small.getInt());
        assertEquals(1, small.getInt());
    }

    @Test public void wholeRowsAreBorrowedWithoutCopying() {
        ByteBuffer plane = ByteBuffer.allocateDirect(48);
        ByteBuffer borrowed = pixels.pack(plane, 16, 4, 4, 3, 0, 1, 4, 2);
        plane.putInt(16, 12345);
        assertEquals(32, borrowed.remaining());
        assertEquals(12345, borrowed.getInt());
        assertFalse(pixels.hasScratch());
    }

    @Test public void repeatedPaddedFramesShareScratchUntilIdle() {
        ByteBuffer plane = ByteBuffer.allocate(28);
        ByteBuffer first = pixels.pack(plane, 16, 4, 3, 2, 0, 0, 3, 2);
        assertSame(first, pixels.pack(plane, 16, 4, 3, 2, 1, 0, 2, 2));
        pixels.clear();
        assertFalse(pixels.hasScratch());
        assertNotSame(first, pixels.pack(plane, 16, 4, 3, 2, 0, 0, 3, 2));
    }

    @Test public void invalidRegionCannotWrapAround() {
        assertFalse(VdFramePixels.validRegion(200, 300, 5, 0, Integer.MAX_VALUE, 300));
        assertFalse(VdFramePixels.validRegion(200, 300, 0, Integer.MAX_VALUE, 200, 1));
        assertFalse(VdFramePixels.validRegion(200, 300, -1, 0, 1, 1));
        assertFalse(VdFramePixels.validRegion(200, 300, 0, 0, 0, 300));
        assertTrue(VdFramePixels.validRegion(200, 300, 199, 299, 1, 1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void truncatedLastRowFails() {
        pixels.pack(ByteBuffer.allocate(27), 16, 4, 3, 2, 1, 0, 2, 2);
    }

    @Test(expected = IllegalArgumentException.class)
    public void unsupportedFormatFails() {
        pixels.pack(ByteBuffer.allocate(28), 16, 2, 3, 2, 1, 0, 2, 2);
    }
}
