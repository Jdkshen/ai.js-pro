// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.content.Context;
import android.graphics.Bitmap;

import com.stardust.autojs.execution.ScriptFrameStream;
import com.stardust.autojs.execution.ScriptUiDisplay;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One registry per Node execution. Neither the V8 thread nor the image registry waits for pixels. */
final class Node24FrameStreams implements AutoCloseable {
    private static final int MAX_STREAMS = 4;
    private final Context context;
    private final ScriptUiDisplay display;
    private final Node24Images images;
    private final Consumer<JSONObject> complete;
    private final Map<Integer, Slot> slots = new HashMap<>();
    // No queue of stale previews. Independent streams can coalesce at the display owner.
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, MAX_STREAMS, 15L,
            TimeUnit.SECONDS, new SynchronousQueue<>(), work -> {
        Thread thread = new Thread(work, "node24-vd-read");
        thread.setDaemon(true);
        return thread;
    });
    private int nextId;
    private boolean closed;

    private static final class Slot {
        final ScriptFrameStream stream;
        int pending;
        Bitmap ready;

        Slot(ScriptFrameStream stream) { this.stream = stream; }

        void close() {
            stream.close();
            if (ready != null) ready.recycle();
            ready = null;
        }
    }

    Node24FrameStreams(Context context, ScriptUiDisplay display, Node24Images images,
                       Consumer<JSONObject> complete) {
        this.context = context;
        this.display = display;
        this.images = images;
        this.complete = complete;
    }

    Object handle(JSONObject request) throws Exception {
        String op = request.getString("action");
        int streamId = request.optInt("streamId");
        int id = request.optInt("id");
        Slot slot;
        Bitmap frame;
        synchronized (this) {
            if ("close".equals(op)) {
                slot = slots.remove(streamId);
                if (slot != null) slot.close();
                return true;
            }
            if (closed) throw new IllegalStateException("VD_FRAME_CLOSED");
            if (display == null) throw new IllegalStateException("VD_MISSING_DISPLAY");
            if ("open".equals(op)) {
                if (slots.size() >= MAX_STREAMS) throw new IllegalStateException("VD_FRAME_BUSY");
                slot = new Slot(new ScriptFrameStream(context, display, request.getInt("displayId")));
                slots.put(++nextId, slot);
                return nextId;
            }
            slot = slots.get(streamId);
            if (slot == null) throw new IllegalStateException("VD_FRAME_CLOSED");
            if ("stats".equals(op)) return slot.stream.stats();
            if (id <= 0) throw new IllegalArgumentException("VD_FRAME_REQUEST_ID");
            if ("read".equals(op)) {
                if (slot.pending != 0) throw new IllegalStateException("VD_FRAME_BUSY");
                JSONObject options = request.getJSONObject("options");
                slot.pending = id;
                try {
                    workers.execute(() -> read(streamId, slot, id, options));
                } catch (RuntimeException rejected) {
                    slot.pending = 0;
                    throw rejected;
                }
                return true;
            }
            // Only register on delivery. Close/cancellation before this hand-off owns and
            // releases the Bitmap, even if JS never drains the queued completion.
            if (!"take".equals(op) || slot.pending != id || slot.ready == null)
                throw new IllegalStateException("VD_FRAME_NOT_READY");
            frame = slot.ready;
            slot.ready = null;
            slot.pending = 0;
        }
        // The display may have closed between the worker's reply and JS delivery.
        try {
            display.checkAvailable(context);
        } catch (IllegalStateException gone) {
            frame.recycle();
            return null;
        } catch (RuntimeException | Error failure) {
            frame.recycle();
            throw failure;
        }
        return images.register(frame); // consumes even on failure
    }

    private void read(int streamId, Slot slot, int id, JSONObject options) {
        Bitmap frame = null;
        JSONObject reply = new JSONObject();
        try {
            reply.put("id", id);
            ScriptFrameStream.Result result = slot.stream.read(options);
            frame = result.bitmap;
            reply.put("value", result.json);
        } catch (Exception | OutOfMemoryError failure) {
            if (frame != null) frame.recycle();
            frame = null;
            try {
                reply.put("error", failure.toString());
            } catch (JSONException impossible) { throw new AssertionError(impossible); }
        }
        synchronized (this) {
            if (slots.get(streamId) != slot) {
                if (frame != null) frame.recycle();
                // JS close settles its pending read synchronously, even when the worker is blocked.
                return;
            } else if (frame != null) {
                slot.ready = frame;
            } else {
                slot.pending = 0;
            }
        }
        complete.accept(reply);
    }

    @Override public void close() {
        ArrayList<Slot> released;
        synchronized (this) {
            if (closed) return;
            closed = true;
            released = new ArrayList<>(slots.values());
            slots.clear();
        }
        workers.shutdownNow();
        for (Slot slot : released) slot.close();
    }
}
