package com.jdkshen.aijspro.ui.floating.layoutinspector;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HierarchyPullGestureTest {
    @Test public void pullsInRequestedDirectionAtThreshold() {
        assertTrue(HierarchyPullGesture.reached(12, 40, 40, true));
        assertTrue(HierarchyPullGesture.reached(-12, -40, 40, false));
        assertFalse(HierarchyPullGesture.reached(0, 40, 40, false));
        assertFalse(HierarchyPullGesture.reached(0, -40, 40, true));
    }

    @Test public void leavesShortAndHorizontalMovesAlone() {
        assertFalse(HierarchyPullGesture.reached(0, 39, 40, true));
        assertFalse(HierarchyPullGesture.reached(60, 40, 40, true));
        assertFalse(HierarchyPullGesture.reached(-40, 40, 40, true));
    }
}
