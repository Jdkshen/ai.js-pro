package com.jdkshen.aijspro.vd;

import android.os.Bundle;
import org.junit.Test;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

/** FLT-05: display bounds are checked before tap/swipe/touch can reach input injection. */
public class VdInputBoundsServiceTest {
    private final VdVirtualDisplayService service = new VdVirtualDisplayService(null, new Bundle());
    private final VdSize size = VdSize.resolve(720, 1591, 320, -1, -1, -1);

    /** A DisplayLease whose display id is fixed, so no Android display is allocated on the JVM. */
    private class FakeLease extends VdVirtualDisplayService.DisplayLease {
        FakeLease() { service.super(); }
        @Override int id() { return 42; }
        @Override boolean valid() { return true; }
    }

    private void attachFakeDisplay() throws Exception {
        set("vd", new FakeLease());
        set("attachedSize", size);
        Field running = VdVirtualDisplayService.class.getDeclaredField("running");
        running.setAccessible(true);
        running.setBoolean(service, true);
    }

    private void set(String name, Object value) throws Exception {
        Field field = VdVirtualDisplayService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private int intField(String name) throws Exception {
        Field field = VdVirtualDisplayService.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(service);
    }

    @Test public void outOfBoundsTapAndSwipeAreRejectedBeforeAnyShellCommand() throws Exception {
        attachFakeDisplay();
        assertEquals("ERR VD_INVALID_COORDINATE", service.tapOnDisplay(-1, 0, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.tapOnDisplay(720, 0, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.tapOnDisplay(0, -1, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.tapOnDisplay(0, 1591, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.tapOnDisplay(Integer.MIN_VALUE, 0, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.swipeOnDisplay(-1, 0, 10, 10, 100, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.swipeOnDisplay(0, 0, 720, 10, 100, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.swipeOnDisplay(0, 0, 10, 1591, 100, 42));
        assertEquals("ERR VD_INVALID_COORDINATE", service.swipeOnDisplay(10, 10, 10, -1, 100, 42));
        assertEquals("the rejected tap must not claim the command slot", -1, intField("commandDisplay"));
        assertEquals("the rejected swipe must not start a touch stream", -1, intField("touchDisplay"));
    }

    @Test public void outOfBoundsTouchBeginMoveAndEndAreRejected() throws Exception {
        attachFakeDisplay();
        assertEquals("ERR VD_INVALID_COORDINATE", service.touchBegin(42, -1, 0, 100));
        assertEquals("ERR VD_INVALID_COORDINATE", service.touchBegin(42, 0, 1591, 100));
        assertEquals("a rejected DOWN must not leave a touch stream active", -1, intField("touchDisplay"));
        Field display = VdVirtualDisplayService.class.getDeclaredField("touchDisplay");
        display.setAccessible(true);
        display.setInt(service, 42);
        Field downTime = VdVirtualDisplayService.class.getDeclaredField("touchDownTime");
        downTime.setAccessible(true);
        downTime.setLong(service, 100L);
        assertEquals("ERR VD_INVALID_COORDINATE", service.touchMove(42, 720, 0, 110));
        assertEquals("ERR VD_INVALID_COORDINATE", service.touchEnd(42, 0, -1, 120));
        assertTrue("rejected moves must not end the stream early", downTime.getLong(service) != 0L);
    }

    @Test public void otherDisplaysStillReportDisplayChangedBeforeCoordinateErrors() throws Exception {
        attachFakeDisplay();
        assertEquals("ERR VD_DISPLAY_CHANGED", service.tapOnDisplay(-1, 0, 7));
        assertEquals("ERR VD_DISPLAY_CHANGED", service.swipeOnDisplay(-1, 0, 1, 1, 100, 7));
        assertEquals("ERR display-not-owned", service.touchBegin(7, -1, 0, 100));
    }

    @Test public void everyShellAndTouchEntrypointGoesThroughTheSharedBoundsRules() throws Exception {
        String source = new String(Files.readAllBytes(
                locate("src/main/java/com/jdkshen/aijspro/vd/VdVirtualDisplayService.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue("tap/swipe must validate inside pointerCommand's monitor",
                source.contains("String invalid = VdTouchRules.coordinateError(attachedSize, xy);"));
        assertTrue("touchBegin must validate its point",
                source.contains("String invalid = VdTouchRules.coordinateError(attachedSize, x, y);"));
        assertTrue("touchMove/touchEnd must validate their point",
                source.contains("if (action != MotionEvent.ACTION_CANCEL) {\n            String invalid = VdTouchRules.coordinateError(attachedSize, x, y);"));
        assertTrue("multi-touch snapshots must validate every pointer",
                source.contains("VdTouchRules.snapshotError(attachedSize, action, actionIndex, pointerIds, xs, ys)"));
        assertTrue(source.contains("return pointerCommand(displayId, \"tap \" + x + \" \" + y, x, y);"));
        assertTrue(source.contains("return pointerCommand(-1, \"tap \" + x + \" \" + y, x, y);"));
        assertTrue(source.contains("x1, y1, x2, y2);"));
        assertTrue("the error code stays readable for MCP and script callers",
                VdTouchRules.coordinateError(size, -1, 0).contains("VD_INVALID_COORDINATE"));
    }

    private File locate(String relative) {
        File direct = new File(relative);
        if (direct.isFile()) return direct;
        File fallback = new File("apps/app/" + relative);
        if (fallback.isFile()) return fallback;
        throw new AssertionError("missing test input: " + relative);
    }
}
