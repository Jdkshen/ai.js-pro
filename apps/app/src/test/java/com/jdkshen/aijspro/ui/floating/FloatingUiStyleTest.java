package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;

public class FloatingUiStyleTest {
    @Test public void floatingPrimaryRolesMatchTheActualFlutterWorkspaceTheme() throws Exception {
        String dart = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "../../flutter-ui/lib/app_theme.dart")), java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher colors = java.util.regex.Pattern.compile(
                "primaryFor\\(bool dark\\)\\s*=>\\s*dark\\s*\\? const Color\\(0x([0-9a-f]+)\\) : const Color\\(0x([0-9a-f]+)\\)")
                .matcher(dart);
        assertTrue("Flutter workspace primary role moved; update both presentations together", colors.find());
        assertEquals((int) Long.parseLong(colors.group(1), 16), FloatingUiStyle.workspacePrimary(true));
        assertEquals((int) Long.parseLong(colors.group(2), 16), FloatingUiStyle.workspacePrimary(false));
        for (boolean dark : new boolean[]{false, true}) {
            int primary = FloatingUiStyle.workspacePrimary(dark);
            assertTrue(CircularMenuPalette.contrast(FloatingUiStyle.onColor(primary), primary) >= 4.5);
        }
    }

    @Test public void normalTextRemainsReadableForLightAndDarkSurfacesWithArbitraryThemeSeeds() {
        Random random = new Random(1624);
        for (int background : new int[]{0xffffffff, 0xff1f2123, 0xff2a2c2e}) {
            for (int i = 0; i < 1000; i++) {
                int result = FloatingUiStyle.textAccent(random.nextInt(), background);
                assertTrue(CircularMenuPalette.contrast(result, background) >= 4.5);
                assertEquals(255, result >>> 24);
            }
        }
    }

    @Test public void readableAccentsArePreservedAndLowContrastSeedsOnlyAdjustForText() {
        assertEquals(0xff4dd0e1, FloatingUiStyle.textAccent(0xff4dd0e1, 0xff1f2123));
        assertEquals(0xff00696b, FloatingUiStyle.textAccent(0xff00696b, 0xffffffff));
        assertNotEquals(0xff009688, FloatingUiStyle.textAccent(0xff009688, 0xff1f2123));
        assertNotEquals(0xffffee58, FloatingUiStyle.textAccent(0xffffee58, 0xffffffff));
        assertTrue(CircularMenuPalette.contrast(FloatingUiStyle.onColor(0xff4dd0e1), 0xff4dd0e1) >= 4.5);
    }
}
