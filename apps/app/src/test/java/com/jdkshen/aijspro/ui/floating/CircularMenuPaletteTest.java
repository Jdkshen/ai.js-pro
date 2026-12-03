package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;

public class CircularMenuPaletteTest {
    @Test public void cyanButtonsUseDarkIcons() {
        CircularMenuPalette colors = CircularMenuPalette.from(0xff4dd0e1, 0xffef7676, 0xff1f2123);
        assertEquals(0xff000000, colors.onPrimary);
        assertTrue(CircularMenuPalette.contrast(colors.onPrimary, colors.primary) >= 4.5);
        assertTrue(CircularMenuPalette.contrast(colors.onError, colors.danger) >= 4.5);
    }

    @Test public void paletteChangesAffectEverySemanticRole() {
        CircularMenuPalette light = CircularMenuPalette.from(0xff00696b, 0xffd32f2f, 0xffffffff);
        CircularMenuPalette dark = CircularMenuPalette.from(0xff80d5d5, 0xffef7676, 0xff1f2123);
        assertNotEquals(light.primary, dark.primary);
        assertNotEquals(light.surface, dark.surface);
        assertNotEquals(light.recordContainer, dark.recordContainer);
        assertEquals(0xff00696b, light.primary);
        assertEquals(0xff80d5d5, dark.primary);
        assertNotEquals(dark.recordContainer, dark.danger);
        assertNotEquals(dark.recordContainer, dark.primary);
    }

    @Test public void arbitraryAccentsRetainReadableOpaqueIconsAndSurfaces() {
        Random random = new Random(0x20261117);
        for (int i = 0; i < 1000; i++) {
            CircularMenuPalette colors = CircularMenuPalette.from(random.nextInt(), random.nextInt(), random.nextInt());
            assertTrue(CircularMenuPalette.contrast(colors.onPrimary, colors.primary) >= 4.5);
            assertTrue(CircularMenuPalette.contrast(colors.onError, colors.danger) >= 4.5);
            assertTrue(CircularMenuPalette.contrast(colors.onRecordContainer, colors.recordContainer) >= 4.5);
            assertTrue(CircularMenuPalette.contrast(colors.onSurface, colors.surface) >= 4.5);
            assertEquals(255, colors.primary >>> 24);
            assertEquals(255, colors.recordContainer >>> 24);
            assertEquals(255, colors.surface >>> 24);
        }
    }
}
