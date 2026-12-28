package com.jdkshen.aijspro.vd;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Validated, display-pixel touch timeline. The whole request is checked before the first DOWN. */
final class VdGesturePlan {
    enum Edge { DOWN, MOVE, UP }

    interface Sink {
        void waitUntil(int ms) throws InterruptedException;
        void send(Edge edge, int index, List<Finger> active);
    }

    static final class Finger {
        final int id, start, end;
        final int[] xs, ys, times;
        private int segment;
        float x, y;

        Finger(int id, JSONArray points, VdSize size, TreeSet<Integer> timeline) throws JSONException {
            this.id = id;
            int n = points.length();
            if (n < 2 || n > 1000) throw invalid();
            JSONObject first = points.getJSONObject(0);
            start = first.has("startTime") ? integer(first, "startTime", 59999) : 0;
            times = new int[n];
            xs = new int[n];
            ys = new int[n];
            for (int i = 0; i < n; i++) {
                JSONObject p = points.getJSONObject(i);
                int t = start + integer(p, "t", 60000 - start);
                if (i == 0 ? t != start : t < times[i - 1]) throw invalid();
                times[i] = t;
                xs[i] = integer(p, "x", size.getWidth() - 1);
                ys[i] = integer(p, "y", size.getHeight() - 1);
                timeline.add(t);
            }
            end = times[n - 1];
            if (start == end) throw invalid();
            x = xs[0];
            y = ys[0];
        }

        void at(int time) {
            while (segment + 1 < times.length && times[segment + 1] <= time) segment++;
            int next = Math.min(segment + 1, times.length - 1);
            float k = next == segment ? 0f : (time - times[segment]) / (float) (times[next] - times[segment]);
            x = xs[segment] + (xs[next] - xs[segment]) * k;
            y = ys[segment] + (ys[next] - ys[segment]) * k;
        }
    }

    private final List<Finger> fingers = new ArrayList<>();
    private final TreeSet<Integer> timeline = new TreeSet<>();

    VdGesturePlan(String source, VdSize size) throws JSONException {
        JSONTokener tokenizer = new JSONTokener(source);
        Object root = tokenizer.nextValue();
        if (!(root instanceof JSONArray) || tokenizer.nextClean() != 0) throw invalid();
        JSONArray strokes = (JSONArray) root;
        if (strokes.length() < 1 || strokes.length() > 10) throw invalid();
        for (int i = 0; i < strokes.length(); i++) {
            fingers.add(new Finger(i, strokes.getJSONArray(i), size, timeline));
        }
    }

    private static int integer(JSONObject item, String key, int max) throws JSONException {
        Object value = item.get(key);
        if (!(value instanceof Number)) throw invalid();
        int i = ((Number)value).intValue();
        if (i < 0 || i > max || ((Number)value).doubleValue() != i) throw invalid();
        return i;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("VD_INVALID_GESTURE"); }

    /** Release ending pointers before adding new ones. A gap starts a new Android downTime. */
    void play(Sink sink) throws InterruptedException {
        ArrayList<Finger> active = new ArrayList<>(fingers.size());
        int previous = 0;
        for (int t : timeline) {
            if (!active.isEmpty()) {
                for (int tick = previous + 16; tick < t; tick += 16) {
                    sink.waitUntil(tick);
                    move(active, tick, sink);
                }
            }
            sink.waitUntil(t);
            if (!active.isEmpty()) move(active, t, sink);
            for (int i = active.size() - 1; i >= 0; i--) {
                if (active.get(i).end != t) continue;
                sink.send(Edge.UP, i, active);
                active.remove(i);
            }
            for (Finger finger : fingers) {
                if (finger.start != t) continue;
                active.add(finger);
                sink.send(Edge.DOWN, active.size() - 1, active);
            }
            previous = t;
        }
    }

    private static void move(List<Finger> active, int t, Sink sink) {
        for (Finger f : active) f.at(t);
        sink.send(Edge.MOVE, 0, active);
    }
}
