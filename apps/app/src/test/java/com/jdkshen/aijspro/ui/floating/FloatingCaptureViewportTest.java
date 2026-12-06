package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FloatingCaptureViewportTest {
    @Test public void portraitFrameMapsThroughHorizontalLetterbox() {
        FloatingCaptureViewport viewport = new FloatingCaptureViewport(1080, 2160, 1080, 1080);
        assertFalse(viewport.contains(269, 540));
        assertTrue(viewport.contains(270, 540));
        assertEquals(540, viewport.imageX(540));
        assertEquals(1080, viewport.imageY(540));
        assertEquals(270.25f, viewport.viewX(.5f), .001f);
    }

    @Test public void landscapeFrameMapsThroughVerticalLetterbox() {
        FloatingCaptureViewport viewport = new FloatingCaptureViewport(2160, 1080, 1080, 1080);
        assertFalse(viewport.contains(540, 269));
        assertTrue(viewport.contains(540, 270));
        assertEquals(1080, viewport.imageX(540));
        assertEquals(540, viewport.imageY(540));
        assertEquals(810f, viewport.viewY(1080), .001f);
    }

    @Test public void regionDragAndExactEdgesClampToValidSourcePixels() {
        FloatingCaptureViewport viewport = new FloatingCaptureViewport(8, 6, 320, 240);
        assertEquals(0, viewport.imageX(-5));
        assertEquals(7, viewport.imageX(320));
        assertEquals(0, viewport.imageY(-100));
        assertEquals(5, viewport.imageY(241));
        assertEquals(5, viewport.imageX(239.9f));
        assertEquals(6, viewport.imageX(240f));
    }
}
