package com.stardust.autojs.execution;

import org.junit.Test;
import static org.junit.Assert.*;

public class HostedSpinnerBoundsTest {
    @Test public void opensBelowAtAnchorWithOffsets() {
        HostedSpinnerBounds menu = new HostedSpinnerBounds(360, 720, 8, 48, 100, 140, 150,
                false, 200, 5, 6, 336);
        assertEquals(53, menu.left);
        assertEquals(156, menu.top(160));
        assertEquals(200, menu.width);
        assertEquals(336, menu.maxHeight);
    }

    @Test public void flipsUpAndClampsAtBottomRight() {
        HostedSpinnerBounds menu = new HostedSpinnerBounds(360, 720, 8, 260, 600, 350, 640,
                false, 200, 0, 0, 336);
        assertEquals(152, menu.left);
        assertEquals(440, menu.top(160));
        assertEquals(640, menu.top(64));
    }

    @Test public void rightToLeftUsesEndEdge() {
        HostedSpinnerBounds menu = new HostedSpinnerBounds(360, 720, 8, 160, 200, 300, 240,
                true, 200, 5, 0, 336);
        assertEquals(95, menu.left);
        assertEquals(240, menu.top(160));
    }

    @Test public void longListAndWideMenuStayInsidePanel() {
        HostedSpinnerBounds menu = new HostedSpinnerBounds(280, 420, 8, 100, 176, 210, 232,
                false, 700, 0, 0, 336);
        assertEquals(8, menu.left);
        assertEquals(264, menu.width);
        assertEquals(180, menu.maxHeight);
        assertEquals(232, menu.top(menu.maxHeight));
    }

    @Test public void fullHeightAnchorStillLeavesRoomForChoices() {
        HostedSpinnerBounds menu = new HostedSpinnerBounds(280, 120, 8, 0, 0, 280, 120,
                false, 280, 0, 0, 336);
        assertEquals(104, menu.maxHeight);
        assertEquals(8, menu.top(menu.maxHeight));
    }
}
