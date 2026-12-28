package com.stardust.autojs.core.accessibility;

import com.stardust.util.ScreenMetrics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** Converts script gestures to physical display pixels and per-finger time offsets. */
public final class VirtualDisplayGestures {
    private VirtualDisplayGestures() {}

    public static String single(long start, long duration, int[][] points, ScreenMetrics metrics)
            throws JSONException {
        checkCount(points.length);
        JSONArray stroke = new JSONArray().put(start).put(duration);
        for (int[] point : points) {
            if (point == null || point.length < 2) throw new IllegalArgumentException("手势需要 [x, y] 点");
            stroke.put(new JSONArray().put(point[0]).put(point[1]));
        }
        return fromAutoJs(new JSONArray().put(stroke), metrics);
    }

    /** Each stroke is [duration, [x,y], ...] or [delay, duration, [x,y], ...]. */
    public static String fromAutoJs(JSONArray strokes, ScreenMetrics metrics) throws JSONException {
        checkFingers(strokes);
        JSONArray result = new JSONArray();
        for (int i = 0; i < strokes.length(); i++) {
            JSONArray stroke = strokes.getJSONArray(i);
            int first = stroke.opt(1) instanceof Number ? 2 : 1;
            int count = stroke.length() - first;
            checkCount(count);
            int start = first == 2 ? integer(stroke.get(0), "startTime") : 0;
            int duration = integer(stroke.get(first - 1), "duration");
            if (duration == 0 || duration > 60000 - start) {
                throw new IllegalArgumentException("手势持续时间必须大于 0，结束时间不能超过 60000ms");
            }
            JSONArray points = new JSONArray();
            for (int j = 0; j < Math.max(2, count); j++) {
                JSONArray p = stroke.getJSONArray(first + Math.min(j, count - 1));
                int x = integer(p.get(0), "x");
                int y = integer(p.get(1), "y");
                int t = Math.round((float) duration * j / Math.max(1, count - 1));
                JSONObject point = new JSONObject()
                        .put("x", metrics == null ? x : metrics.scaleX(x))
                        .put("y", metrics == null ? y : metrics.scaleY(y))
                        .put("t", t);
                if (j == 0) point.put("startTime", start);
                points.put(point);
            }
            result.put(points);
        }
        return checkedWire(result);
    }

    /** Node supplies physical pixels and possibly non-uniform timing after normalizeStrokes(). */
    public static String checkedWire(JSONArray strokes) throws JSONException {
        checkFingers(strokes);
        for (int i = 0; i < strokes.length(); i++) {
            JSONArray points = strokes.getJSONArray(i);
            checkCount(points.length());
            int start = integer(points.getJSONObject(0).get("startTime"), "startTime");
            int previous = 0;
            for (int j = 0; j < points.length(); j++) {
                JSONObject p = points.getJSONObject(j);
                integer(p.get("x"), "x");
                integer(p.get("y"), "y");
                int t = integer(p.get("t"), "t");
                if ((j == 0 && t != 0) || t < previous || t > 60000 - start)
                    throw new IllegalArgumentException("手势时间必须从 0 开始、单调不减且总计不超过 60000ms");
                previous = t;
            }
            if (previous <= 0) throw new IllegalArgumentException("手势需要明确的正数持续时间");
        }
        String wire = strokes.toString();
        if (wire.getBytes(StandardCharsets.UTF_8).length > 512 * 1024)
            throw new IllegalArgumentException("手势数据超过 512 KiB");
        return wire;
    }

    private static void checkFingers(JSONArray strokes) {
        if (strokes.length() < 1 || strokes.length() > 10)
            throw new IllegalArgumentException("手势需要 1 到 10 条轨迹");
    }

    private static void checkCount(int count) {
        if (count < 1 || count > 1000)
            throw new IllegalArgumentException("手势每条轨迹需要 1 到 1000 个点");
    }

    private static int integer(Object value, String field) {
        if (value instanceof Number) {
            Number number = (Number) value;
            int n = number.intValue();
            if (n >= 0 && n == number.doubleValue()) return n;
        }
        throw new IllegalArgumentException("手势 " + field + " 必须是非负整数");
    }
}
