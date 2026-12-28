package com.jdkshen.aijspro.vd;

import android.view.MotionEvent;
import org.junit.Test;
import static org.junit.Assert.*;

/** FLT-04/05: shared validation rules for display coordinates and manual pointer snapshots. */
public class VdTouchRulesTest {
    private final VdSize size = VdSize.resolve(720, 1591, 320, -1, -1, -1);

    @Test public void displayCoordinatesAreHalfOpenAndRejectNegativeOrOverflow() {
        assertNull(VdTouchRules.coordinateError(size, 0, 0));
        assertNull(VdTouchRules.coordinateError(size, 719, 1590));
        assertNull(VdTouchRules.coordinateError(size, 0, 0, 719, 1590));
        int[][] bad = {{-1, 0}, {0, -1}, {720, 0}, {0, 1591}, {Integer.MIN_VALUE, 0}, {0, Integer.MAX_VALUE}};
        for (int[] point : bad) {
            assertEquals("point " + point[0] + "," + point[1],
                    "ERR VD_INVALID_COORDINATE", VdTouchRules.coordinateError(size, point[0], point[1]));
        }
    }

    @Test public void everySwipeEndpointIsValidated() {
        assertNull(VdTouchRules.coordinateError(size, 1, 2, 3, 4, 719, 1590, 0, 0));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.coordinateError(size, -1, 2, 3, 4));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.coordinateError(size, 1, 1591, 3, 4));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.coordinateError(size, 1, 2, 720, 4));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.coordinateError(size, 1, 2, 3, -1));
        assertEquals("ERR VD_DISPLAY_CHANGED", VdTouchRules.coordinateError(null, 1, 2));
    }

    @Test public void snapshotsRequireConsistentCountsUniqueIdsAndAPointerIndexForPointerEdges() {
        int[] ids = {0, 1}, xs = {10, 30}, ys = {20, 40};
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.DOWN, 0, new int[]{0}, new int[]{10}, new int[]{20}));
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_DOWN, 1, ids, xs, ys));
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0, ids, xs, ys));
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_UP, 0, ids, xs, ys));
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.UP, 0, new int[]{1}, new int[]{30}, new int[]{40}));
        assertNull(VdTouchRules.snapshotError(size, VdTouchQueue.CANCEL, 0, ids, xs, ys));

        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.DOWN, 0, ids, xs, ys));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_DOWN, 2, ids, xs, ys));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_UP, -1, ids, xs, ys));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_DOWN, 1,
                new int[]{0, 0}, new int[]{10, 30}, new int[]{20, 40}));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0,
                new int[]{0, 1}, new int[]{10}, new int[]{20, 40}));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0,
                new int[]{-1}, new int[]{10}, new int[]{20}));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, 99, 0, ids, xs, ys));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0,
                new int[11], new int[11], new int[11]));
        assertEquals("ERR VD_INVALID_TOUCH", VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0, null, xs, ys));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.snapshotError(size, VdTouchQueue.POINTER_DOWN, 1,
                ids, new int[]{10, 720}, ys));
        assertEquals("ERR VD_INVALID_COORDINATE", VdTouchRules.snapshotError(size, VdTouchQueue.MOVE, 0,
                ids, xs, new int[]{20, -1}));
    }

    @Test public void motionActionCarriesThePointerIndexOnlyForPointerEdges() {
        assertEquals(MotionEvent.ACTION_DOWN, VdTouchRules.motionAction(VdTouchQueue.DOWN, 0));
        assertEquals(MotionEvent.ACTION_MOVE, VdTouchRules.motionAction(VdTouchQueue.MOVE, 0));
        assertEquals(MotionEvent.ACTION_UP, VdTouchRules.motionAction(VdTouchQueue.UP, 0));
        assertEquals(MotionEvent.ACTION_CANCEL, VdTouchRules.motionAction(VdTouchQueue.CANCEL, 0));
        assertEquals(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                VdTouchRules.motionAction(VdTouchQueue.POINTER_DOWN, 1));
        assertEquals(MotionEvent.ACTION_POINTER_UP | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                VdTouchRules.motionAction(VdTouchQueue.POINTER_UP, 2));
        assertThrows(IllegalArgumentException.class, () -> VdTouchRules.motionAction(99, 0));
    }
}
