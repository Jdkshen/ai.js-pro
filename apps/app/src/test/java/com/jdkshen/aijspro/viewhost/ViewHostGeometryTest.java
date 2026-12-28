package com.jdkshen.aijspro.viewhost;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.*;

/** Bounds accepted from MCP must remain valid Android measured dimensions. */
public class ViewHostGeometryTest {
    @Test public void classifiesHostedTreesBeforeReparenting() {
        assertEquals("C:", ViewHostGeometry.riskPrefix("androidx.compose.ui.platform.AndroidComposeView"));
        assertEquals("C:", ViewHostGeometry.riskPrefix("sample.CustomComposeView"));
        assertEquals("A:", ViewHostGeometry.riskPrefix("androidx.recyclerview.widget.RecyclerView"));
        assertEquals("A:", ViewHostGeometry.riskPrefix("androidx.viewpager2.widget.ViewPager2"));
        assertEquals("A:", ViewHostGeometry.riskPrefix("com.google.android.material.appbar.MaterialToolbar"));
        assertNull(ViewHostGeometry.riskPrefix("androidx.appcompat.widget.AppCompatTextView"));
        assertNull(ViewHostGeometry.riskPrefix("android.widget.ImageView"));
    }

    @Test public void scalingPreservesNaturalAspectAndSupportsIndependentStretch() {
        assertDimensions(720, 1600, ViewHostGeometry.scaledDimensions(1080, 2400, 2d / 3, 2d / 3));
        assertDimensions(720, 400, ViewHostGeometry.scaledDimensions(1080, 2400, 2d / 3, 1d / 6));
        assertDimensions(1, 1, ViewHostGeometry.scaledDimensions(100, 200, .0001, .0001));
    }

    @Test public void untrustedValuesCannotProduceNaNOverflowOrAZeroFloatTransform() {
        for (double invalid : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.MIN_VALUE, Double.MAX_VALUE}) {
            reject(1080, 2400, invalid, 1);
            reject(1080, 2400, 1, invalid);
        }
        reject(0, 100, 1, 1); reject(100, -1, 1, 1);
        reject(Integer.MAX_VALUE, 100, 1, 1);
        reject(100, 0x00ffffff, 1, 1.01);
        reject(0x00ffffff, 100, 1.01, 1);
    }

    @Test public void validLargeBoundsCannotSpillIntoTheOtherPackedDimension() {
        assertDimensions(0x00ffffff, 1, ViewHostGeometry.scaledDimensions(0x00ffffff, 1, 1, 1));
        assertDimensions(1, 0x00ffffff, ViewHostGeometry.scaledDimensions(1, 0x00ffffff, 1, 1));
        Random random = new Random(1626);
        for (int index = 0; index < 10000; index++) {
            int width = 1 + random.nextInt(10000), height = 1 + random.nextInt(10000);
            double sx = .001 + random.nextDouble() * 5, sy = .001 + random.nextDouble() * 5;
            assertDimensions((int) Math.max(1, Math.round(width * sx)),
                    (int) Math.max(1, Math.round(height * sy)),
                    ViewHostGeometry.scaledDimensions(width, height, sx, sy));
        }
    }

    private static void reject(int w, int h, double sx, double sy) {
        try { ViewHostGeometry.scaledDimensions(w, h, sx, sy); fail("invalid bounds accepted"); }
        catch (IllegalArgumentException expected) { }
    }

    private static void assertDimensions(int width, int height, long packed) {
        assertEquals(width, (int) (packed >>> 32)); assertEquals(height, (int) packed);
    }
}
