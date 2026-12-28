package com.stardust.autojs.runtime.api;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class OcrRegionTest {
    @Test public void handlesWholeImagesAndOriginsWithoutAddingAdjacentPixels() {
        check(0, 0, 1080, 2400, null);
        check(10, 20, 1070, 2380, new int[]{10, 20});
        check(200, 880, 650, 140, new int[]{200, 880, 650, 140});
        check(100, 100, 4, 5, new int[]{100, 100, 4, 5});
        check(1079, 2399, 1, 1, new int[]{1079, 2399, 100, 100});
    }

    @Test public void clampsToSourceWithoutIntegerOverflow() {
        check(0, 0, 1080, 2400, new int[]{Integer.MIN_VALUE, -2});
        check(1079, 2399, 1, 1, new int[]{Integer.MAX_VALUE, 2600});
        check(300, 400, 780, 2000, new int[]{300, 400, Integer.MAX_VALUE, Integer.MAX_VALUE});
    }

    @Test public void legacyBoxProtectionIsBoundedAndHandlesBothOrientations() {
        OcrRegion roi = new OcrRegion(1080, 2400, new int[]{200, 880, 650, 140});
        int side = roi.legacyMinSide();
        assertEquals(434, side);
        assertEquals(0, roi.insetX(side));
        assertEquals(147, roi.insetY(side));
        OcrRegion tall = new OcrRegion(140, 650, null);
        assertEquals(147, tall.insetX(tall.legacyMinSide()));
        assertEquals(0, tall.insetY(tall.legacyMinSide()));
        assertEquals(0, new OcrRegion(300, 200, null).legacyMinSide());
        assertEquals(0, new OcrRegion(1080, 2400, null).legacyMinSide());
        assertEquals(0, new OcrRegion(100000, 2, null).legacyMinSide());
    }

    @Test public void tinyEdgeRegionCanBePaddedWithoutShiftingSourceLocation() {
        OcrRegion roi = new OcrRegion(1080, 2400, new int[]{1079, 2379});
        assertEquals(15, roi.insetX(32));
        assertEquals(5, roi.insetY(32));
        assertEquals(1, roi.width);
        assertEquals(21, roi.height);
    }

    private static void check(int x, int y, int w, int h, int[] selection) {
        OcrRegion roi = new OcrRegion(1080, 2400, selection);
        assertEquals(x, roi.x);
        assertEquals(y, roi.y);
        assertEquals(w, roi.width);
        assertEquals(h, roi.height);
    }
}
