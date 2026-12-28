package com.stardust.autojs.core.accessibility;

import com.stardust.util.ScreenMetrics;

import org.json.JSONArray;
import org.junit.Test;

import static org.junit.Assert.*;

public class VirtualDisplayGesturesTest {
    @Test public void rhinoAndQuickJsShareDelayScaleAndTapDuration() throws Exception {
        ScreenMetrics metrics = new ScreenMetrics(360, 800);
        metrics.setTargetSize(720, 1200);
        JSONArray json = new JSONArray("[[120,[10,100],[20,110],[30,120]],[50,250,[50,250]]]");
        JSONArray paths = new JSONArray(VirtualDisplayGestures.fromAutoJs(json, metrics));
        assertEquals(2, paths.length());
        JSONArray first = paths.getJSONArray(0);
        assertEquals(0, first.getJSONObject(0).getInt("startTime"));
        assertEquals(40, first.getJSONObject(1).getInt("x"));
        assertEquals(165, first.getJSONObject(1).getInt("y"));
        assertEquals(60, first.getJSONObject(1).getInt("t"));
        assertEquals(120, first.getJSONObject(2).getInt("t"));
        JSONArray hold = paths.getJSONArray(1);
        assertEquals(50, hold.getJSONObject(0).getInt("startTime"));
        assertEquals(100, hold.getJSONObject(1).getInt("x"));
        assertEquals(375, hold.getJSONObject(1).getInt("y"));
        assertEquals(250, hold.getJSONObject(1).getInt("t"));
        String single = VirtualDisplayGestures.single(50, 250, new int[][]{{50,250}}, metrics);
        assertEquals(hold.toString(), new JSONArray(single).getJSONArray(0).toString());
    }

    @Test public void invalidDisplayPathsRejectedBeforeDispatch() throws Exception {
        for (String source : new String[]{"[]", "[[0,[1,1]]]", "[[10,60000,[1,1]]]",
                "[[100,[-1,1]]]", "[[100,[-1,1]],[20,[0,0]]]", "[[50]]", "[[20,[1.5,9]]]"}) {
            try {
                VirtualDisplayGestures.fromAutoJs(new JSONArray(source), null);
                fail("expected invalid path: " + source);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test public void limitsDoNotTruncatePointsOrFingers() throws Exception {
        JSONArray strokes = new JSONArray();
        JSONArray points = new JSONArray().put(60000);
        for (int i = 0; i < 1000; i++) points.put(new JSONArray().put(i).put(i));
        strokes.put(points);
        assertEquals(1000, new JSONArray(VirtualDisplayGestures.fromAutoJs(strokes, null)).getJSONArray(0).length());
        points.put(new JSONArray().put(1).put(1));
        try {
            VirtualDisplayGestures.fromAutoJs(strokes, null);
            fail("points");
        } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("1000")); }
        while (strokes.length() < 11) strokes.put(new JSONArray("[10,[1,1]]"));
        try {
            VirtualDisplayGestures.fromAutoJs(strokes, null);
            fail("fingers");
        } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("10")); }
    }
}
