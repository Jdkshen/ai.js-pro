package com.jdkshen.aijspro.ui.floating.layoutinspector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class InspectorNodeMenuPlacementTest {
    @Test public void menuPointsBackToBottomEdgeOfSelectedNode() {
        InspectorNodeMenuPlacement menu = InspectorNodeMenuPlacement.fit(20, 900, 210, 280, 230, 304, 56, 3);

        assertTrue(menu.below);
        assertEquals(283, menu.top);
        assertEquals(304, menu.height);
    }

    @Test public void menuFlipsWhenTheNodeIsCloseToTheBottom() {
        InspectorNodeMenuPlacement menu = InspectorNodeMenuPlacement.fit(20, 900, 700, 760, 735, 304, 56, 3);

        assertFalse(menu.below);
        assertEquals(697, menu.top + menu.height);
    }

    @Test public void menuScrollsWithinLargerSideWhenNeitherSideHasFullHeight() {
        InspectorNodeMenuPlacement menu = InspectorNodeMenuPlacement.fit(20, 370, 121, 249, 165, 304, 56, 3);

        assertTrue(menu.below);
        assertEquals(252, menu.top);
        assertEquals(370, menu.top + menu.height);
    }

    @Test public void fullScreenNodeUsesTheTouchWithinItsOutline() {
        InspectorNodeMenuPlacement menu = InspectorNodeMenuPlacement.fit(20, 900, 20, 900, 400, 304, 56, 3);

        assertTrue(menu.below);
        assertEquals(403, menu.top);
        assertEquals(304, menu.height);
    }

    @Test public void smallViewportKeepsMenuInsideVisibleRegion() {
        InspectorNodeMenuPlacement menu = InspectorNodeMenuPlacement.fit(50, 100, 52, 95, 60, 304, 56, 3);

        assertTrue(menu.below);
        assertTrue(menu.top >= 50);
        assertTrue(menu.height > 0);
        assertEquals(100, menu.top + menu.height);
    }
}
