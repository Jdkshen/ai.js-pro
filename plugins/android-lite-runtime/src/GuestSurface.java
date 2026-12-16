// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.Surface;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One producer per provider. A Surface can block on its consumer, so never
 * call into it on the control thread or while holding the provider monitor. */
final class GuestSurface {
    interface Reader { Frame read(long since) throws IOException; }
    static final class Sink {
        final String id;
        final int width, height;
        final Surface surface;
        final Reader reader;
        final GuestBlitter blitter = new GuestBlitter();
        long submittedSeq = -1;

        void disposeOnRenderThread() {
            try { blitter.close(); }
            finally { dispose(surface); }
        }

        Sink(String id, int width, int height, Surface surface, Reader reader) {
            this.id = id;
            this.width = width;
            this.height = height;
            this.surface = surface;
            this.reader = reader;
        }
    }

    private final ExecutorService render = Executors.newSingleThreadExecutor(r -> {
        Thread worker = new Thread(r, "lite-surface");
        worker.setDaemon(true);
        return worker;
    });
    private Sink active, drawing;
    private int submitted, unchanged, failed, noFrame;
    private long readNs, drawNs, totalNs, maxNs;
    private String lastError = "", frameSource = "";

    static String id(JSONObject args) throws IOException {
        String id = args.optString("sinkId");
        try {
            if (id.length() == 36 && UUID.fromString(id).toString().equalsIgnoreCase(id)) return id;
        } catch (IllegalArgumentException ignored) { }
        throw new IOException("INVALID_SINK_ID");
    }

    // The caller owns an incoming Surface until this method succeeds. All
    // operations that change sessions detach the sink under the provider lock.
    synchronized Sink bind(String id, int width, int height, Surface incoming, Reader reader) throws IOException {
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096 || (long)width*height > 9000000)
            throw new IOException("INVALID_SURFACE_SIZE");
        if (incoming != null) {
            Sink next = new Sink(id, width, height, incoming, reader);
            detach();
            active = next;
        } else if (active == null || !active.id.equals(id)) {
            throw new IOException("SURFACE_NOT_ATTACHED");
        } else if (width != active.width || height != active.height) {
            throw new IOException("SURFACE_SIZE_CHANGED");
        }
        return active;
    }

    synchronized void check(Sink sink) throws IOException {
        if (sink != active) throw new IOException("SURFACE_REPLACED");
    }

    static void dispose(Surface surface) {
        try { surface.release(); } catch (RuntimeException ignored) { }
    }

    void release(String id) {
        Future<?> fence;
        synchronized (this) {
            if (active == null || !active.id.equals(id)) return;
            detach();
            fence = render.submit(() -> {});
        }
        // A full BufferQueue may need the consumer to disconnect. Never wait
        // indefinitely or destroy EGL objects from a Binder thread.
        try { fence.get(350, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (ExecutionException | TimeoutException ignored) { }
    }

    synchronized void detach() {
        Sink old = active;
        active = null;
        // A retained drawing sink releases itself on its render thread.
        if (old != null && old != drawing) {
            // Do not enqueue unbounded retirements behind a stalled consumer.
            // A replacement that arrived during another draw has never been locked.
            if (drawing != null) dispose(old.surface);
            else render.execute(old::disposeOnRenderThread);
        }
    }

    synchronized void reset() {
        detach();
        submitted = unchanged = failed = noFrame = 0;
        readNs = drawNs = totalNs = maxNs = 0;
        lastError = frameSource = "";
    }

    synchronized JSONObject status() throws JSONException {
        return new JSONObject().put("active", active != null).put("inFlight", drawing != null)
                .put("submitted", submitted).put("unchanged", unchanged).put("failed", failed)
                .put("noFrame", noFrame).put("lastError", lastError)
                .put("composition", submitted > 0 ? "egl" : "none").put("frameSource", frameSource)
                .put("readMs", readNs / 1000000.0).put("drawMs", drawNs / 1000000.0)
                .put("lastMs", (readNs + drawNs) / 1000000.0).put("maxMs", maxNs / 1000000.0)
                .put("averageMs", submitted == 0 ? 0 : totalNs / (1000000.0 * submitted));
    }

    private synchronized void failure(Sink sink, String reason) {
        if (active != sink) return;
        if ("NO_FRAME".equals(reason)) {
            ++noFrame;
        } else {
            ++failed;
            lastError = reason;
            detach();
        }
    }

    Bundle present(Sink sink, long since) throws IOException {
        Future<Bundle> work;
        synchronized (this) {
            check(sink);
            if (drawing != null) throw new IOException("SURFACE_BUSY");
            drawing = sink;
            long acknowledged = since == sink.submittedSeq ? since : -1;
            work = render.submit(() -> {
                try { return draw(sink, acknowledged); }
                catch (Exception | LinkageError | OutOfMemoryError e) {
                    failure(sink, e.getMessage() == null ? e.toString() : e.getMessage());
                    throw e;
                } finally {
                    boolean retired;
                    synchronized (GuestSurface.this) {
                        drawing = null;
                        retired = active != sink;
                    }
                    if (retired) sink.disposeOnRenderThread();
                }
            });
        }
        try {
            return work.get(800, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            // Don't release a native window from underneath an in-flight draw.
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            String reason = e instanceof InterruptedException ? "SURFACE_INTERRUPTED" : "SURFACE_TIMEOUT";
            failure(sink, reason);
            throw new IOException(reason, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException)cause;
            throw new IOException("SURFACE_DRAW_FAILED " + cause, cause);
        }
    }

    private Bundle draw(Sink sink, long since) throws IOException {
        check(sink);
        if (!sink.surface.isValid()) throw new IOException("SURFACE_INVALID");
        long start = System.nanoTime();
        Frame frame = sink.reader.read(since);
        long ready = System.nanoTime();
        long seq = Integer.toUnsignedLong(frame.token.seq);
        Bitmap bitmap = frame.image;
        try {
            check(sink);
            if (frame.token.width != sink.width || frame.token.height != sink.height)
                throw new IOException("SURFACE_SIZE_CHANGED");
            if (bitmap != null) {
                if (bitmap.getRowBytes() != sink.width * 4) throw new IOException("SURFACE_STRIDE");
                sink.blitter.draw(sink.surface, bitmap);
                check(sink);
                sink.blitter.post();
            } else if (since != seq) {
                throw new IOException("NO_FRAME");
            }
            synchronized (this) {
                check(sink);
                if (bitmap == null) ++unchanged;
                else {
                    long posted = System.nanoTime();
                    ++submitted;
                    sink.submittedSeq = seq;
                    frameSource = frame.token.resource == 0 ? "cpu" : "gfxstream";
                    readNs = ready - start;
                    drawNs = posted - ready;
                    totalNs += posted - start;
                    maxNs = Math.max(maxNs, posted - start);
                }
            }
            Bundle out = new Bundle();
            out.putLong("frameSeq", seq);
            out.putBoolean("unchanged", bitmap == null);
            out.putInt("width", sink.width);
            out.putInt("height", sink.height);
            out.putString("json", "{}");
            return out;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }
}
