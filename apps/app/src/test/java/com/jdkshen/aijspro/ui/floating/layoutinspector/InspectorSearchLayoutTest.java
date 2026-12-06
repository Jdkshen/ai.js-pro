package com.jdkshen.aijspro.ui.floating.layoutinspector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class InspectorSearchLayoutTest {
    @Test public void fullPanelKeepsItsHeightAndClampsDraggedAnchorsBelowToolbar() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(24, 824, 88, 8, 48, 480, 200);

        assertFalse(fit.compact);
        assertEquals(480, fit.height);
        assertEquals(96f, fit.clampY(-40f), 0f);
        assertEquals(216.5f, fit.clampY(216.5f), 0f);
        assertEquals(336f, fit.clampY(800f), 0f);
    }

    @Test public void fullPanelShrinksToFitBelowToolbarAndAboveBottomGap() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(24, 370, 88, 8, 48, 480, 200);

        assertFalse(fit.compact);
        assertEquals(266, fit.height);
        assertEquals(96f, fit.clampY(500f), 0f);
    }

    @Test public void tallKeyboardLeavesOneRowBelowToolbar() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(0, 176, 72, 8, 48, 352, 200);

        assertTrue(fit.compact);
        assertEquals(48, fit.height);
        assertEquals(80f, fit.clampY(200f), 0f);
    }

    @Test public void veryTallKeyboardPinsInputToVisibleTop() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(24, 78, 96, 8, 48, 352, 200);

        assertTrue(fit.compact);
        assertEquals(48, fit.height);
        assertEquals(24f, fit.clampY(88f), 0f);
    }

    @Test public void exceptionallyShortViewportShrinksCompactRowWithoutLosingIt() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(19, 34, 40, 8, 48, 352, 200);

        assertTrue(fit.compact);
        assertEquals(15, fit.height);
        assertEquals(19f, fit.clampY(0f), 0f);
    }

    @Test public void visibleInsetBoundsFullPanelWhenToolbarIsAboveIt() {
        InspectorSearchLayout fit = InspectorSearchLayout.fit(32, 600, 16, 8, 48, 352, 200);

        assertFalse(fit.compact);
        assertEquals(32f, fit.clampY(0f), 0f);
        assertEquals(240f, fit.clampY(600f), 0f);
    }
}
