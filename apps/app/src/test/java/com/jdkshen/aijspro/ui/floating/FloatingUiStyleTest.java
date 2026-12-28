package com.jdkshen.aijspro.ui.floating;

import com.aijs.editor.theme.WorkspaceColors;
import com.jdkshen.aijspro.theme.HostUiAppearance;
import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;

public class FloatingUiStyleTest {
    @Test public void nativeRolesMatchTheFlutterWorkspaceTheme() throws Exception {
        String dart = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "../../flutter-ui/lib/workspace_palette.dart")), java.nio.charset.StandardCharsets.UTF_8)
                .replace("Colors.white", "const Color(0xffffffff)");
        for (boolean dark : new boolean[]{false, true}) {
            WorkspaceColors colors = WorkspaceColors.get(dark);
            assertRole(dart, "canvas", dark, HostUiAppearance.surface(dark));
            assertRole(dart, "canvas", dark, colors.status);
            assertRole(dart, "canvas", dark, colors.navigation);
            assertRole(dart, "panel", dark, colors.drawer);
            assertRole(dart, "sheet", dark, FloatingUiStyle.workspaceSurface(dark));
            assertRole(dart, "field", dark, colors.field);
            assertRole(dart, "active", dark, colors.selectedTool);
            assertRole(dart, "hairline", dark, colors.divider);
            assertRole(dart, "outline", dark, colors.outline);
            assertRole(dart, "ink", dark, colors.primary);
            assertRole(dart, "muted", dark, colors.secondary);
            assertRole(dart, "error", dark, colors.error);
            int primary = FloatingUiStyle.workspacePrimary(dark);
            assertRole(dart, "accent", dark, primary);
            assertRole(dart, "onAccent", dark, FloatingUiStyle.onColor(primary));
            assertTrue(CircularMenuPalette.contrast(FloatingUiStyle.onColor(primary), primary) >= 4.5);
            for (int background : new int[]{colors.canvas, colors.popup, colors.drawer, colors.field}) {
                for (int text : new int[]{primary, colors.primary, colors.secondary, colors.error}) {
                    assertTrue(CircularMenuPalette.contrast(text, background) >= 4.5);
                }
            }
        }
    }

    private static void assertRole(String dart, String role, boolean dark, int nativeColor) {
        String color = "const\\s+Color\\(0x([0-9a-fA-F]{8})\\)";
        java.util.regex.Matcher colors = java.util.regex.Pattern.compile(
                "get\\s+" + role + "\\s*=>\\s*dark\\s*\\?\\s*" + color + "\\s*:\\s*" + color)
                .matcher(dart);
        assertTrue("Missing workspace color: " + role, colors.find());
        assertEquals(role, (int) Long.parseLong(colors.group(dark ? 1 : 2), 16), nativeColor);
    }

    @Test public void controllerStatusAndIconsRemainReadableOnBothThemes() {
        for (boolean dark : new boolean[]{false, true}) {
            int accent = com.stardust.autojs.runtime.api.ScriptControllerBar.controllerAccent(dark);
            int surface = FloatingUiStyle.workspaceSurface(dark);
            for (float fraction : new float[]{0f, .14f, dark ? .20f : .15f}) {
                int fill = 0xff000000;
                for (int shift = 0; shift <= 16; shift += 8) {
                    int from = (surface >>> shift) & 255, to = (accent >>> shift) & 255;
                    fill |= (int) (from * (1f - fraction) + to * fraction) << shift;
                }
                assertTrue(CircularMenuPalette.contrast(accent, fill) >= 4.5);
            }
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
