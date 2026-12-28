package com.jdkshen.aijspro.inrt;

import android.util.Log;
import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeLogPaletteTest {
    @Test public void allLevelsHaveReadableContrastOnBothSurfaces() {
        for (boolean night : new boolean[]{false, true}) {
            int background = RuntimeLogPalette.surface(night);
            assertEquals(255, background >>> 24);
            for (int level = Log.VERBOSE; level <= Log.ASSERT; level++) {
                int ink = RuntimeLogPalette.ink(level, night);
                assertEquals(255, ink >>> 24);
                double ratio = contrast(ink, background);
                assertTrue("level=" + level + " night=" + night + " contrast=" + ratio, ratio >= 4.5);
            }
            assertTrue(contrast(RuntimeLogPalette.ink(Log.DEBUG, night), background)
                    > contrast(RuntimeLogPalette.ink(Log.VERBOSE, night), background));
        }
    }

    private static double contrast(int left, int right) {
        double a = luminance(left) + .05;
        double b = luminance(right) + .05;
        return Math.max(a, b) / Math.min(a, b);
    }

    private static double luminance(int rgb) {
        return .2126 * channel(rgb >> 16) + .7152 * channel(rgb >> 8) + .0722 * channel(rgb);
    }

    private static double channel(int value) {
        double c = (value & 255) / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }
}
