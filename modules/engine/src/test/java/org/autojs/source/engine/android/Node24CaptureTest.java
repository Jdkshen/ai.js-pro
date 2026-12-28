package org.autojs.source.engine.android;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class Node24CaptureTest {
    private JSONObject metadata() throws Exception {
        return new JSONObject().put("requestId","n3").put("displayId",19).put("source","PIXEL_COPY_FLOATING")
                .put("width",87).put("height",74).put("epoch","surface").put("transport","raw")
                .put("cached",false).put("independent",true).put("observedAt",601).put("timebase","uptimeMillis");
    }

    @Test public void rejectsMisroutedAndUnprovenObservations() throws Exception {
        JSONObject good = metadata();
        assertTrue(Node24Capture.proven(good,19,"n3",87,74));
        assertTrue(Node24Capture.proven(metadata().put("source","PIXEL_COPY_PIP"),19,"n3",87,74));
        assertFalse(Node24Capture.proven(good,20,"n3",87,74));
        assertFalse(Node24Capture.proven(good,19,"n2",87,74));
        assertFalse(Node24Capture.proven(good,19,"n3",74,87));
        for (java.util.Iterator<String> keys = good.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONObject missing = metadata();
            missing.remove(key);
            assertFalse(key, Node24Capture.proven(missing,19,"n3",87,74));
        }
        for (Object[] change : new Object[][]{{"cached",true},{"independent","true"},{"epoch",""},
                {"source","IMAGE_READER"},{"transport","jpegPipe"},{"observedAt",-1},{"timebase","wall"}}) {
            assertFalse(Node24Capture.proven(metadata().put((String)change[0],change[1]),19,"n3",87,74));
        }
    }

    @Test public void failuresGiveNoHandle() throws Exception {
        for (String[] pair : new String[][]{{"VD_FRAME_TIMEOUT","timeout"},{"VD_FRAME_BUSY","busy"},
                {"VD_FRAME_SOURCE_CHANGED","reset"},{"VD_SCRIPT_RUN_DENIED","reset"},{"VD_FRAME_INTERRUPTED","cancelled"},
                {"VD_INDEPENDENT_FENCE_UNAVAILABLE","noFrame"},{"VD_NO_BOUND_DISPLAY","unsupported"}}) {
            JSONObject value = Node24Capture.failure(pair[0],null);
            assertEquals(pair[1],value.getString("status"));
            assertFalse(value.has("image"));
        }
    }
}
