package com.stardust.autojs.engine.node24;

import org.junit.Test;

import static org.junit.Assert.*;

public class NodeHostedWindowTest {
    @Test public void noIndependentOverlayFallbackWhenHostSurfaceIsMissingOrIncomplete() {
        Object token = new Object(), receiver = new Object();
        for (int sdk : new int[] {30, 31, 34, 35, 37}) {
            assertTrue(NodeHostedWindow.missingEndpoint(sdk, null, null));
            assertTrue(NodeHostedWindow.missingEndpoint(sdk, token, null));
            assertTrue(NodeHostedWindow.missingEndpoint(sdk, null, receiver));
            assertFalse(NodeHostedWindow.missingEndpoint(sdk, token, receiver));
        }
        assertFalse(NodeHostedWindow.missingEndpoint(29, null, null));
    }

    @Test public void staleTicketRejectedBeforeUiOrJsonDispatch() {
        assertNull(NodeHostedWindow.ticket());
        assertTrue(NodeHostedWindow.command("stale", "not-json", 9000).contains("TARGET_GONE"));
        NodeHostedWindow.end("stale");
        assertNull(NodeHostedWindow.ticket());
    }

    @Test(expected = IllegalArgumentException.class)
    public void missingTicketCannotReserveSlot() {
        NodeHostedWindow.begin(" ");
    }

    @Test public void restorationMustConfirmOriginalParentIndexAndLayoutBeforeRelease() {
        Object parent = new Object(), params = new Object();
        // A headless Activity has a real parent hierarchy, but no visible system Window.
        NodeHostedWindow.checkOriginal(parent, parent, 2, 2, params, params);
        rejectRestore(null, parent, -1, -1, params, params);
        rejectRestore(null, parent, -1, 2, params, params);
        rejectRestore(new Object(), parent, 2, 2, params, params);
        rejectRestore(parent, parent, -1, -1, params, params);
        rejectRestore(parent, parent, 0, 2, params, params);
        rejectRestore(parent, parent, 2, 2, new Object(), params);
        // A retry using the original objects can be confirmed after an earlier rejection.
        NodeHostedWindow.checkOriginal(parent, parent, 0, 0, params, params);
    }

    private static void rejectRestore(Object current, Object expected, int index, int targetIndex,
                                      Object params, Object targetParams) {
        try {
            NodeHostedWindow.checkOriginal(current, expected, index, targetIndex, params, targetParams);
            fail("Restore without confirmation must not release the panel");
        } catch (IllegalStateException expectedFailure) {
            assertTrue(expectedFailure.getMessage().contains("未恢复"));
        }
    }

    @Test public void automaticHeightPreservesNaturalAspectAndClampsToScreen() {
        assertArrayEquals(new int[]{450,900}, NodeHostedWindow.bounds(1080,2160,1080,2100,450,0,"scale"));
        assertArrayEquals(new int[]{400,800}, NodeHostedWindow.bounds(1080,2160,1080,800,700,0,"scale"));
        assertArrayEquals(new int[]{400,800}, NodeHostedWindow.bounds(1080,2160,1080,800,700,0,"stretch"));
        assertArrayEquals(new int[]{900,450}, NodeHostedWindow.bounds(2000,1000,900,600,1200,0,"scale"));
    }

    @Test public void explicitBoxSupportsScaleOrStretchButNeverExceedsAvailableArea() {
        assertArrayEquals(new int[]{180,360}, NodeHostedWindow.bounds(1080,2160,1080,2100,450,360,"scale"));
        assertArrayEquals(new int[]{450,360}, NodeHostedWindow.bounds(1080,2160,1080,2100,450,360,"stretch"));
        assertArrayEquals(new int[]{1080,2100}, NodeHostedWindow.bounds(1080,2160,1080,2100,16384,16384,"stretch"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidMode() {
        NodeHostedWindow.bounds(1000,1600,500,600,350,0,"unknown");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsEmptyNaturalDimensions() {
        NodeHostedWindow.bounds(1000,0,500,600,350,0,"scale");
    }
}
