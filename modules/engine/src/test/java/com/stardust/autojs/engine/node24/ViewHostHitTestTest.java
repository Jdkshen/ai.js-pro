package com.stardust.autojs.engine.node24;

import org.junit.Test;

import static org.junit.Assert.*;

public class ViewHostHitTestTest {
    @Test public void reverseTraversalStartsWithLastChildAtHighestElevation() throws Exception {
        Integer[] children = new Integer[4];
        assertTrue(ViewHostHitTest.orderChildren(children, i -> i, null, i -> 0));
        assertArrayEquals(new Integer[]{0, 1, 2, 3}, children);
        assertTrue(ViewHostHitTest.orderChildren(children, i -> i, null, i -> i == 1 ? 3 : 0));
        assertArrayEquals(new Integer[]{0, 2, 3, 1}, children);
    }

    @Test public void zOrderingIsStableOverCustomDrawingOrder() throws Exception {
        Integer[] children = new Integer[4];
        assertTrue(ViewHostHitTest.orderChildren(children, i -> i, i -> 3 - i, i -> i % 2));
        assertArrayEquals(new Integer[]{2, 0, 3, 1}, children);
    }

    @Test public void neverAcceptAChildOrderThatCouldSkipAnOverlay() throws Exception {
        Integer[] children = new Integer[2];
        assertFalse(ViewHostHitTest.orderChildren(children, i -> i, i -> 0, i -> 0));
        assertFalse(ViewHostHitTest.orderChildren(children, i -> i, i -> i + 1, i -> 0));
        assertFalse(ViewHostHitTest.orderChildren(children, i -> i, i -> i - 1, i -> 0));
        assertFalse(ViewHostHitTest.orderChildren(children, i -> null, null, i -> 0));
    }

    @Test public void transformedHitUsesHalfOpenPixelsWithoutRounding() {
        assertTrue(ViewHostHitTest.inside(1f, 2f, 1, 2, 10, 20));
        assertTrue(ViewHostHitTest.inside(9.99f, 19.99f, 1, 2, 10, 20));
        assertFalse(ViewHostHitTest.inside(0.99f, 10f, 1, 2, 10, 20));
        assertFalse(ViewHostHitTest.inside(10f, 10f, 1, 2, 10, 20));
        assertFalse(ViewHostHitTest.inside(1f, 20f, 1, 2, 10, 20));
        assertFalse(ViewHostHitTest.inside(Float.NaN, 10f, 1, 2, 10, 20));
    }
}
