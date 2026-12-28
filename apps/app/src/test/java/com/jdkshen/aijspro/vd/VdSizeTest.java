package com.jdkshen.aijspro.vd;

import org.junit.Test;

import static org.junit.Assert.*;

public class VdSizeTest {
    @Test public void missingScreenDefaultsAreSharedWithPip() {
        VdSize size = VdSize.resolve(0, 0, 0, -1, 1200, 520);
        assertEquals(720, size.getWidth());
        assertEquals(1591, size.getHeight());
        assertEquals(320, size.getDpi());
        assertEquals("720x1591@320", size.toString());
        assertEquals("540x1591@440", VdSize.resolve(540, 0, 440, 0, -1, -1).toString());
    }

    @Test public void existingScreenRetainsEveryUnspecifiedDimension() {
        VdSize size = VdSize.resolve(0, 0, 0, 1080, 2400, 440);
        assertEquals(VdSize.resolve(1080, 2400, 440, -1, -1, -1), size);
        assertEquals("540x2400@440", VdSize.resolve(540, 0, 0, 1080, 2400, 440).toString());
        assertEquals("1080x1200@440", VdSize.resolve(0, 1200, 0, 1080, 2400, 440).toString());
        assertNotEquals(size, VdSize.resolve(0, 0, 320, 1080, 2400, 440));
    }

    @Test public void validateResolvedSizeBeforeReplacingAnExistingDisplay() {
        assertEquals("8192x2048@1600", VdSize.resolve(8192, 0, 1600, 720, 2048, 320).toString());
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(8192, 0, 0, 720, 2049, 320));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(8193, 10, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(10, 8193, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(0, 0, 1601, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(-1, 0, 0, 720, 1591, 320));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(0, -1, 0, 720, 1591, 320));
        assertThrows(IllegalArgumentException.class, () -> VdSize.resolve(0, 0, -1, 720, 1591, 320));
    }
}
