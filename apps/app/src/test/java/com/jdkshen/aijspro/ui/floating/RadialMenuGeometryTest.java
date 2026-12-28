package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RadialMenuGeometryTest {
    private static final int WIDTH = 390;
    private static final int TOP = 24;
    private static final int BOTTOM = 780;
    private static final int BALL = 48;
    private static final float RADIUS = BALL * 2.05f;

    @Test public void leavesExactlyHalfOfTheBallAtEitherEdge() {
        assertEquals(0, RadialMenuGeometry.dockX(WIDTH, BALL, false, false));
        assertEquals(-24, RadialMenuGeometry.dockX(WIDTH, BALL, false, true));
        assertEquals(WIDTH - 48, RadialMenuGeometry.dockX(WIDTH, BALL, true, false));
        assertEquals(WIDTH - 24, RadialMenuGeometry.dockX(WIDTH, BALL, true, true));
    }

    @Test public void releaseChoosesNearestEdgeUsingTheEntireBallWidth() {
        for (int width : new int[]{390, 391}) {
            for (int diameter : new int[]{48, 49}) {
                for (int x = -diameter / 2; x <= width - diameter / 2; x++) {
                    boolean right = RadialMenuGeometry.nearestEdgeIsRight(width, diameter, x);
                    int target = RadialMenuGeometry.dockX(width, diameter, right, false);
                    assertEquals(Math.min(Math.abs(x), Math.abs(width - diameter - x)),
                            Math.abs(target - x));
                    // Hiding half the ball must never change the edge on the next interaction.
                    int halfHidden = RadialMenuGeometry.dockX(width, diameter, right, true);
                    assertEquals(right, RadialMenuGeometry.nearestEdgeIsRight(width, diameter, halfHidden));
                }
            }
        }
    }

    @Test public void fiveTargetsMirrorAroundBothSides() {
        RadialMenuGeometry left = fit(WIDTH, TOP, BOTTOM, 24, 380, true);
        RadialMenuGeometry right = fit(WIDTH, TOP, BOTTOM, WIDTH - 24, 380, false);
        assertEquals(5, left.itemX.length);
        assertEquals(BALL, left.itemSize);
        assertEquals(24 + Math.round(RADIUS), left.left + left.itemX[2] + BALL / 2);
        for (int i = 0; i < 5; i++) {
            int x = left.left + left.itemX[i];
            assertTrue(Math.abs(WIDTH - x - BALL - right.left - right.itemX[i]) <= 1);
            assertEquals(left.top + left.itemY[i], right.top + right.itemY[i]);
        }
        assertTrue(left.width < 150);
        assertVisibleAndSeparated(left, WIDTH, TOP, BOTTOM);
        assertVisibleAndSeparated(right, WIDTH, TOP, BOTTOM);
    }

    @Test public void ballNearEitherVerticalEdgeKeepsTheFanOnScreen() {
        RadialMenuGeometry top = fit(WIDTH, TOP, BOTTOM, 24, TOP + 24, true);
        RadialMenuGeometry bottom = fit(WIDTH, TOP, BOTTOM, WIDTH - 24, BOTTOM - 24, false);
        assertEquals(TOP + 24, top.top + top.anchorY);
        assertEquals(BOTTOM - 24, bottom.top + bottom.anchorY);
        assertEquals(BALL, top.itemSize);
        assertEquals(BALL, bottom.itemSize);
        assertVisibleAndSeparated(top, WIDTH, TOP, BOTTOM);
        assertVisibleAndSeparated(bottom, WIDTH, TOP, BOTTOM);
    }

    @Test public void shortViewportKeepsEveryTargetWithinReportedBounds() {
        RadialMenuGeometry fan = fit(172, 10, 116, 24, 40, true);
        assertVisibleAndSeparated(fan, 172, 10, 116);
    }

    private static RadialMenuGeometry fit(int width, int top, int bottom, int x, int y, boolean rightward) {
        return RadialMenuGeometry.fit(width, top, bottom, x, y, rightward, BALL, RADIUS,
                Math.toRadians(165), 5);
    }

    private static void assertVisibleAndSeparated(RadialMenuGeometry fan, int width, int top, int bottom) {
        for (int i = 0; i < fan.itemX.length; i++) {
            int x = fan.left + fan.itemX[i];
            int y = fan.top + fan.itemY[i];
            assertTrue(x >= 0 && x + fan.itemSize <= width);
            assertTrue(y >= top && y + fan.itemSize <= bottom);
            for (int j = 0; j < i; j++) {
                assertTrue(Math.hypot(fan.itemX[i] - fan.itemX[j], fan.itemY[i] - fan.itemY[j])
                        >= fan.itemSize - 2);
            }
        }
    }
}
