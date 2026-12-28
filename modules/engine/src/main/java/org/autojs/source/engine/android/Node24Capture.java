// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.PowerManager;
import android.os.SystemClock;

import com.stardust.autojs.execution.ScriptUiDisplay;
import org.json.JSONException;
import org.json.JSONObject;


/** Formal observation and optional timing of the original virtual JPEG path. No default display. */
final class Node24Capture {
    interface Cancellation { boolean getAsBoolean(); }
    private Node24Capture() {}

    static JSONObject failure(String reason, JSONObject trace) throws JSONException {
        String status;
        switch (reason) {
            case "VD_FRAME_TIMEOUT": status = "timeout"; break;
            case "VD_FRAME_BUSY": status = "busy"; break;
            case "VD_NO_BOUND_DISPLAY":
            case "VD_FRAME_TOO_LARGE":
            case "VD_FRAME_REMOTE_REQUIRED": status = "unsupported"; break;
            case "VD_FRAME_INTERRUPTED": status = "cancelled"; break;
            case "VD_INDEPENDENT_FENCE_UNAVAILABLE":
            case "VD_FRAME_NO_FRAME":
            case "VD_FRAME_PREVIEW_NOT_READY": status = "noFrame"; break;
            default: status = "reset";
        }
        return new JSONObject().put("status", status).put("reason", reason).putOpt("trace", trace);
    }

    static boolean proven(JSONObject meta, int display, String id, int width, int height) {
        String source = meta.optString("source");
        return display > 0 && meta.optInt("displayId", -1) == display && id.equals(meta.opt("requestId"))
                && width > 0 && height > 0 && meta.optInt("width") == width && meta.optInt("height") == height
                && meta.opt("epoch") instanceof String && !meta.optString("epoch").isEmpty()
                && ("PIXEL_COPY_FLOATING".equals(source) || "PIXEL_COPY_PIP".equals(source))
                && Boolean.FALSE.equals(meta.opt("cached")) && Boolean.TRUE.equals(meta.opt("independent"))
                && "raw".equals(meta.opt("transport")) && "uptimeMillis".equals(meta.opt("timebase"))
                && meta.optLong("observedAt", -1) >= 0;
    }

    private static long gcCount() {
        try { return Long.parseLong(Debug.getRuntimeStat("art.gc.gc-count")); }
        catch (RuntimeException unavailable) { return -1; }
    }

    private static void thermal(Context context, JSONObject trace) throws JSONException {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                PowerManager power = context.getSystemService(PowerManager.class);
                if (power != null) trace.put("thermalStatus", power.getCurrentThermalStatus());
            } catch (RuntimeException ignored) { /* Diagnostics cannot require system privileges. */ }
        }
    }

    @SuppressWarnings("deprecation")
    static JSONObject capture(Context context, ScriptUiDisplay display, Node24Images images,
                              JSONObject request, long received, int wait, boolean raw,
                              Cancellation cancelled) throws Exception {
        String id = request.getString("requestId");
        if (!id.matches("[a-zA-Z0-9_.-]{1,96}")) throw new IllegalArgumentException("VD_INVALID_REQUEST");
        long deadline = received + wait * 1_000_000L;
        boolean tracing = request.optBoolean("trace");
        JSONObject trace = tracing ? new JSONObject().put("displayId", display.getId())
                .put("lockWaitNs", SystemClock.elapsedRealtimeNanos() - received) : null;
        long cpu = tracing ? Debug.threadCpuTimeNanos() : 0;
        long gc = tracing ? gcCount() : -1;
        Bitmap pixels = null;
        JSONObject registered = null;
        boolean committed = false;
        try {
            if (cancelled.getAsBoolean()) throw new IllegalStateException("VD_FRAME_INTERRUPTED");
            if (raw && SystemClock.elapsedRealtimeNanos() >= deadline) return failure("VD_FRAME_TIMEOUT", trace);
            Bundle reply = display.captureBound(context, raw, id, received, deadline, tracing);
            pixels = reply.getParcelable("pixels");
            if (tracing) {
                for (String key : reply.keySet()) {
                    // Whitelist relative timings and scalar counters. Never serialize pixel data, uri or runId.
                    if (!key.equals("sourceCreatedNs") && (key.endsWith("Ns") || key.equals("bufferHit")
                            || key.equals("encodedBytes") || key.equals("concurrentExports")
                            || key.equals("lateCallbacks") || key.equals("lateRequestId")
                            || key.equals("backend") || key.equals("epoch") || key.equals("source")
                            || key.equals("transport"))) trace.putOpt(key, reply.get(key));
                }
                thermal(context, trace);
            }
            String problem = reply.getString("error");
            if (problem != null) return failure(problem, trace);
            if (pixels == null) throw new IllegalStateException("VD_FRAME_NO_FRAME");
            JSONObject meta = null;
            if (raw) {
                meta = new JSONObject();
                for (String key : new String[]{"requestId", "displayId", "epoch", "source", "cached",
                        "independent", "width", "height", "observedAt", "timebase", "transport"})
                    meta.putOpt(key, reply.get(key));
                long created = reply.getLong("sourceCreatedNs");
                if (created <= 0 || created > received ||
                        !proven(meta, display.getId(), id, pixels.getWidth(), pixels.getHeight()))
                    return failure("VD_UNPROVEN_FRAME", trace);
            } else {
                long start = SystemClock.elapsedRealtimeNanos();
                Bitmap source = pixels;
                pixels = null;
                pixels = Node24AutomationBridge.scaleVirtualScreenshot(source,
                        request.optInt("maxWidth", 0), request.optInt("maxHeight", 0));
                trace.put("scaleNs", SystemClock.elapsedRealtimeNanos() - start);
            }
            if (cancelled.getAsBoolean()) throw new IllegalStateException("VD_FRAME_INTERRUPTED");
            long registering = SystemClock.elapsedRealtimeNanos();
            if (raw && registering >= deadline) return failure("VD_FRAME_TIMEOUT", trace);
            Bitmap transfer = pixels;
            pixels = null;
            try {
                registered = images.register(transfer); // consumes even if over budget
            } catch (IllegalStateException exhausted) {
                if (!raw) throw exhausted;
                return failure(cancelled.getAsBoolean() ? "VD_FRAME_INTERRUPTED" : "VD_FRAME_IMAGE_BUDGET", trace);
            }
            if (tracing) {
                trace.put("registerNs", SystemClock.elapsedRealtimeNanos() - registering);
                trace.put("hostCpuNs", Debug.threadCpuTimeNanos() - cpu);
                long after = gcCount();
                if (gc >= 0 && after >= gc) trace.put("gcDelta", after - gc);
                trace.put("hostNs", SystemClock.elapsedRealtimeNanos() - received);
            }
            JSONObject result = raw ? new JSONObject().put("status", "frame")
                    .put("image", registered).put("meta", meta) : registered;
            result.putOpt("trace", trace);
            if (raw) {
                display.checkAvailable(context);
                if (cancelled.getAsBoolean()) return failure("VD_FRAME_INTERRUPTED", trace);
                if (SystemClock.elapsedRealtimeNanos() >= deadline) return failure("VD_FRAME_TIMEOUT", trace);
            }
            committed = true;
            return result;
        } catch (RuntimeException problem) {
            if (!raw) throw problem;
            String code = problem.getMessage();
            if (problem instanceof SecurityException) code = "VD_SCRIPT_RUN_DENIED";
            if (code == null || !code.matches("VD_[A-Z0-9_]+")) code = "VD_FRAME_UNAVAILABLE";
            return failure(code, trace);
        } finally {
            if (pixels != null) pixels.recycle();
            if (!committed && registered != null) images.discardUnpublished(registered.getInt("id"));
        }
    }
}
