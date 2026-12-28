package com.stardust.autojs.core.console;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single in-flight batch per console. The UI never waits for an engine, and
 * only the script thread serializes rows. The source list retains the tail.
 */
final class ConsoleFilterBatch {
    static final int MAX_ROWS = 96;
    static final int MAX_CHARS = 24 * 1024;
    private static final AtomicLong IDS = new AtomicLong();
    final String token = Long.toString(IDS.incrementAndGet());
    private long sequence;
    private Runnable ready;
    private ArrayList<ConsoleImpl.LogEntry> rows;
    private boolean polled;
    private String result;

    synchronized void reset() {
        rows = null;
        result = null;
        polled = false;
    }

    synchronized void listen(Runnable listener) { ready = listener; }
    synchronized boolean busy() { return rows != null; }

    synchronized Runnable notification() {
        return rows == null || polled ? null : ready;
    }

    synchronized void offer(ArrayList<ConsoleImpl.LogEntry> entries) {
        if (busy() || entries.isEmpty()) throw new IllegalStateException("Invalid console batch");
        sequence++;
        rows = entries;
    }

    String poll() {
        final ArrayList<ConsoleImpl.LogEntry> snapshot;
        final String id;
        synchronized (this) {
            if (rows == null || polled) return "";
            snapshot = rows;
            id = Long.toString(sequence);
            polled = true;
        }
        try {
            JSONArray items = new JSONArray();
            for (ConsoleImpl.LogEntry row : snapshot) {
                LogItem item = new LogItem(row);
                items.put(new JSONObject().put("level", item.level)
                        .put("content", item.content).put("time", item.time));
            }
            return new JSONObject().put("batch", id).put("items", items).toString();
        } catch (JSONException e) {
            throw new IllegalStateException("Cannot encode log filter batch", e);
        }
    }

    synchronized boolean answer(String id, String mask) {
        if (!polled || result != null || !Long.toString(sequence).equals(id) || mask == null) return false;
        if (!"!".equals(mask)) {
            if (mask.length() != rows.size()) return false;
            for (int i = 0; i < mask.length(); i++) {
                if (mask.charAt(i) != '0' && mask.charAt(i) != '1') return false;
            }
        }
        result = mask;
        return true;
    }

    /** Appends accepted rows only on the UI thread. False means a failed predicate. */
    synchronized boolean drainTo(ArrayList<ConsoleImpl.LogEntry> visible) {
        if (result == null) return true;
        boolean ok = !"!".equals(result);
        if (ok) {
            for (int i = 0; i < rows.size(); i++) {
                if (result.charAt(i) == '1') visible.add(rows.get(i));
            }
        }
        reset();
        return ok;
    }
}
