package com.stardust.autojs.execution;

import android.content.Context;
import android.content.ContentProviderClient;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Latest-only virtual-display preview. The caller acknowledges a delivery with its cursor. */
public final class ScriptFrameStream implements AutoCloseable {
    public static final int DEFAULT_WAIT_MS = 1500;
    public static final int MAX_WAIT_MS = 5000;
    public static final class Result {
        public final JSONObject json;
        public final Bitmap bitmap;
        Result(JSONObject json, Bitmap bitmap) { this.json = json; this.bitmap = bitmap; }
    }

    private final ScriptUiDisplay display;
    private final Context context;
    private final Display screen;
    private final DisplayMetrics size = new DisplayMetrics();
    // Only the reader that holds busy may acquire, call or release this client.
    private ContentProviderClient client;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final String prefix = UUID.randomUUID().toString();
    private volatile boolean closed;
    private String epoch = "", cursor = "", ref;
    private Rect lastRegion;
    private long sequence, serial, contentTime;
    private int rotation = -1;
    private volatile long reads, frames, reused, copies, merged, compared, bytes, copiedBytes, hostNs, compareNs, errors, transportHits;
    private volatile String source = "";
    private volatile long transportNs;

    public ScriptFrameStream(Context context, ScriptUiDisplay display, int displayId) {
        if (display == null || displayId != 0 && displayId != display.getId())
            throw new IllegalArgumentException("VD_MISSING_DISPLAY");
        this.display = display;
        this.context = context;
        this.screen = display.display(context);
    }

    @Override public void close() {
        closed = true;
        if (busy.compareAndSet(false, true)) {
            try { disconnect(); } finally { busy.set(false); }
        }
    }

    private void disconnect() {
        ContentProviderClient owned = client;
        client = null;
        if (owned != null) owned.close();
    }

    public JSONObject stats() throws JSONException {
        return new JSONObject().put("displayId", display.getId()).put("source", source)
            .put("requests", reads).put("frames", frames).put("unchanged", reused)
            .put("copies", copies).put("merged", merged).put("comparisons", compared)
            .put("transportHits", transportHits).put("transportCompareMs", transportNs / 1e6)
            .put("pixelBytes", bytes).put("copiedBytes", copiedBytes).put("hostMs", hostNs / 1e6)
            .put("compareMs", compareNs / 1e6).put("errors", errors).put("closed", closed);
    }

    private static int number(Object value, int max) {
        if (!(value instanceof Number)) throw new IllegalArgumentException();
        double d = ((Number) value).doubleValue();
        if (!(d >= 0 && d <= max && d == (int) d)) throw new IllegalArgumentException();
        return (int)d;
    }

    private static Rect area(Object region, int width, int height) throws JSONException {
        if (region == null || region == JSONObject.NULL) return new Rect(0, 0, width, height);
        int x,y,w,h;
        if (region instanceof JSONArray) {
            JSONArray r = (JSONArray)region;
            if (r.length() != 4) throw new IllegalArgumentException();
            x = number(r.get(0), width); y = number(r.get(1), height);
            w = number(r.get(2), width - x); h = number(r.get(3), height - y);
        } else if (region instanceof JSONObject) {
            JSONObject r = (JSONObject)region;
            x = number(r.opt("x"), width); y = number(r.opt("y"), height);
            w = number(r.opt("width"), width - x); h = number(r.opt("height"), height - y);
        } else throw new IllegalArgumentException();
        if (w == 0 || h == 0) throw new IllegalArgumentException();
        return new Rect(x,y,x+w,y+h);
    }

    private Result failure(String status, String reason) throws JSONException {
        if ("reset".equals(status)) {
            cursor = epoch = "";
            lastRegion = null;
            rotation = -1;
        }
        errors++;
        return new Result(new JSONObject().put("status", status).put("reason", reason), null);
    }

    private Result error(String code) throws JSONException {
        switch (code) {
            case "VD_FRAME_TIMEOUT": return failure("timeout", code);
            case "VD_FRAME_NO_FRAME":
            case "VD_FRAME_RAW_NOT_AVAILABLE": return failure("noFrame", code);
            case "VD_DISPLAY_CHANGED":
            case "VD_FRAME_SURFACE_LOST":
            case "VD_FRAME_SOURCE_CHANGED": return failure("reset", code);
            case "VD_FRAME_UNAVAILABLE":
            case "VD_FRAME_PREVIEW_NOT_READY": return failure("unavailable", code);
            default: return failure("error", code);
        }
    }

    @SuppressWarnings("deprecation")
    public Result read(JSONObject options) throws JSONException {
        if (closed) return failure("unavailable", "VD_FRAME_CLOSED");
        if (Looper.myLooper() == Looper.getMainLooper()) return error("VD_FRAME_MAIN_THREAD_WAIT");
        if (!busy.compareAndSet(false, true)) return error("VD_FRAME_BUSY");
        Bitmap bitmap = null;
        try {
            if (closed) return failure("unavailable", "VD_FRAME_CLOSED");
            reads++;
            long start = SystemClock.uptimeMillis();
            if (!"latest".equals(options.optString("mode", "latest"))) return error("VD_FRAME_INVALID_MODE");
            String comparison = options.optString("compare", "exact");
            if (!"exact".equals(comparison) && !"off".equals(comparison)) return error("VD_FRAME_INVALID_COMPARE");
            int wait = options.has("waitMs") ? number(options.opt("waitMs"), MAX_WAIT_MS) : DEFAULT_WAIT_MS;
            int maxAge = options.has("maxAgeMs") ? number(options.opt("maxAgeMs"), Integer.MAX_VALUE) : Integer.MAX_VALUE;
            if (!screen.isValid()) return error("VD_DISPLAY_CHANGED");
            screen.getRealMetrics(size);
            int orientation = screen.getRotation();
            if (rotation >= 0 && rotation != orientation) return error("VD_FRAME_SOURCE_CHANGED");
            Rect r;
            try { r = area(options.opt("region"), size.widthPixels, size.heightPixels); }
            catch (IllegalArgumentException invalid) { return error("VD_FRAME_INVALID_REGION"); }
            if ((long)r.width() * r.height() > 4194304) return error("VD_FRAME_TOO_LARGE");
            boolean ack = !cursor.isEmpty() && cursor.equals(options.optString("after")) && r.equals(lastRegion);
            Bundle request = new Bundle();
            request.putInt("x", r.left); request.putInt("y", r.top);
            request.putInt("width", r.width()); request.putInt("height", r.height());
            request.putInt("waitMs", wait);
            request.putString("epoch", epoch);
            request.putLong("after", ack ? sequence : 0L);
            request.putBoolean("compare", "exact".equals(comparison));
            if (client == null) client = display.openReader(context);
            if (client == null) return error("VD_FRAME_UNAVAILABLE");
            Bundle b = display.readStreamFrame(client, request, screen);
            bitmap = b.getParcelable("pixels");
            if (closed || Thread.currentThread().isInterrupted()) return failure("unavailable","VD_FRAME_CLOSED");
            hostNs += b.getLong("hostNs");
            if (b.containsKey("error")) return error(b.getString("error", "VD_FRAME_UNAVAILABLE"));
            if (!screen.isValid() || screen.getRotation() != orientation) return error("VD_FRAME_SOURCE_CHANGED");
            String generation = b.getString("epoch", "");
            long seq = b.getLong("sequence");
            long observed = b.getLong("observed");
            if (generation.isEmpty() || seq <= 0 || (!epoch.isEmpty() && !epoch.equals(generation)))
                return error("VD_FRAME_SOURCE_CHANGED");
            source = b.getString("source", "");
            boolean reader = "IMAGE_READER".equals(source);
            boolean same = b.getBoolean("same");
            boolean cached = b.getBoolean("cached");
            boolean shared = b.getBoolean("merged");
            if (shared) merged++;
            else {
                if (b.getBoolean("transportHit")) transportHits++;
                else if (!cached) copies++;
                transportNs += b.getLong("transportNs");
                copiedBytes += b.getInt("copiedBytes");
                if (b.getBoolean("compared")) compared++;
                compareNs += b.getLong("compareNs");
            }
            if (bitmap != null) bytes += bitmap.getByteCount();
            if (same ? (!ack || bitmap != null) : (bitmap == null || bitmap.getWidth() != r.width()
                    || bitmap.getHeight() != r.height() || bitmap.getConfig() != Bitmap.Config.ARGB_8888))
                return error("VD_FRAME_INVALID_RESULT");
            long now = SystemClock.uptimeMillis();
            if (now - start > wait) return error("VD_FRAME_TIMEOUT");
            if (observed <= 0 || observed > now || now - observed > maxAge)
                return failure("noFrame", "STALE");
            String next = prefix + "-" + (++serial);
            String nextRef = same ? ref : next;
            long original = same ? contentTime : observed;
            JSONObject meta = new JSONObject().put("displayId", display.getId()).put("epoch", generation)
                .put("sequence", seq).put("sourceSeq", reader ? seq : JSONObject.NULL)
                .put("sampleId", generation + "/" + seq).put("source", source)
                .put("observation", reader ? "IMAGE_ACQUIRED" : "PIXEL_COPY_CALLBACK")
                .put("observedUptimeMs", observed).put("contentObservedUptimeMs", original)
                .put("contentVersion", nextRef).put("cached", cached).put("merged", shared)
                .put("changed", same ? Boolean.FALSE : b.getBoolean("compared") ? Boolean.TRUE : "unknown")
                .put("region", new JSONArray().put(r.left).put(r.top).put(r.width()).put(r.height()))
                .put("width", r.width()).put("height", r.height()).put("format", "ARGB_8888")
                .put("rowBytes", bitmap == null ? r.width()*4 : bitmap.getRowBytes());
            JSONObject json = new JSONObject().put("status", same ? "unchanged" : "frame")
                .put("cursor", next).put("ref", nextRef).put("meta", meta);
            if (closed) return failure("unavailable","VD_FRAME_CLOSED");
            epoch = generation; sequence = seq; rotation = orientation; lastRegion = r;
            cursor = next; ref = nextRef; contentTime = original;
            if (same) reused++; else frames++;
            Result result = new Result(json, bitmap);
            bitmap = null;
            return result;
        } catch (android.os.RemoteException lost) {
            disconnect();
            return error("VD_FRAME_UNAVAILABLE");
        } catch (SecurityException denied) {
            return failure("unavailable","VD_SCRIPT_RUN_DENIED");
        } catch (IllegalArgumentException invalid) {
            return error("VD_FRAME_INVALID_ARGUMENT");
        } catch (IllegalStateException gone) {
            return error("VD_DISPLAY_CHANGED");
        } catch (RuntimeException | OutOfMemoryError failure) {
            return error("VD_FRAME_READ_FAILED");
        } finally {
            if (bitmap != null) bitmap.recycle();
            busy.set(false);
            // Pair with close() after publishing idle so neither side misses a
            // concurrent close, without blocking a cancellation behind IPC.
            if (closed) close();
        }
    }
}
