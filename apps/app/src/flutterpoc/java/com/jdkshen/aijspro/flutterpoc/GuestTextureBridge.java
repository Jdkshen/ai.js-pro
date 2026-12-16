package com.jdkshen.aijspro.flutterpoc;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import com.jdkshen.aijspro.vm.AndroidGuestVm;
import io.flutter.view.TextureRegistry;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Main-thread Flutter texture lease. Only Binder work runs on the serial worker. */
final class GuestTextureBridge {
    interface Reply { void send(JSONObject data, Throwable error); }

    private static final String TAG = "GuestTexture";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r ->
            new Thread(r, "guest-preview-ipc"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final TextureRegistry textures;
    private Lease current;
    private final java.util.Set<Lease> retiring = new java.util.HashSet<>();
    private boolean closed;

    GuestTextureBridge(Context app, TextureRegistry textures) {
        this.app = app;
        this.textures = textures;
    }

    private final class Lease implements TextureRegistry.SurfaceProducer.Callback {
        final String key;
        final AndroidGuestVm.Target target;
        final String sink = UUID.randomUUID().toString();
        final int width, height;
        final TextureRegistry.SurfaceProducer producer;
        Surface sent;
        boolean busy;

        Lease(String key, AndroidGuestVm.Target target, int width, int height) {
            this.key = key;
            this.target = target;
            this.width = width;
            this.height = height;
            producer = textures.createSurfaceProducer();
        }

        @Override public void onSurfaceCleanup() {
            // Flutter owns the Java Surface. Invalidate the provider's Binder copy only.
            if (this == current) {
                sent = null;
                unbind(sink);
            }
        }

        @Override public void onSurfaceAvailable() {
            sent = null;
        }
    }

    void handle(JSONObject args, Reply reply) throws JSONException {
        String key = args.getString("textureKey");
        if (key.isEmpty() || key.length() > 128) throw new IllegalArgumentException("缺少预览标识");
        if ("texture_release".equals(args.optString("action"))) {
            if (current != null && key.equals(current.key)) retire();
            reply.send(new JSONObject(), null);
            return;
        }
        if (closed) throw new IllegalStateException("预览已关闭");
        AndroidGuestVm.Target target = new AndroidGuestVm.Target(
                args.getString("instanceId"), args.getString("sessionId"));
        int w = args.getInt("width"), h = args.getInt("height");
        if (w < 1 || h < 1 || w > 4096 || h > 4096 || (long)w * h > 9000000)
            throw new IllegalArgumentException("预览尺寸不正确");
        if (current != null && current.busy && key.equals(current.key))
            throw new IllegalStateException("SURFACE_BUSY");
        try {
            if (current == null || !key.equals(current.key) || !current.target.equals(target)
                    || current.width != w || current.height != h) {
                retire();
                current = new Lease(key, target, w, h);
                current.producer.setSize(w, h);
                current.producer.setCallback(current);
            }
            Lease lease = current;
            Surface surface = lease.producer.getSurface();
            if (surface == null || !surface.isValid()) throw new IllegalStateException("SURFACE_INVALID");
            boolean bind = surface != lease.sent;
            long since = bind ? -1 : args.optLong("sinceSeq", -1);
            long id = lease.producer.id();
            lease.sent = surface;
            lease.busy = true;
            WORKER.execute(() -> {
                try {
                    Bundle b = AndroidGuestVm.surfacePreview(app, target, lease.sink, w, h, since,
                            bind ? surface : null);
                    long seq = b.getLong("frameSeq", -1L);
                    if (seq < 0 || !b.containsKey("unchanged") || b.getInt("width") != w
                            || b.getInt("height") != h || (b.getBoolean("unchanged") && since != seq))
                        throw new IllegalStateException("虚拟机未确认预览帧");
                    JSONObject data = new JSONObject().put("textureId", id).put("frameSeq", seq)
                            .put("width", w).put("height", h).put("unchanged", b.getBoolean("unchanged"));
                    main.post(() -> finish(lease, surface, reply, data, null));
                } catch (Exception | LinkageError e) {
                    main.post(() -> finish(lease, surface, reply, null, e));
                }
            });
        } catch (RuntimeException | LinkageError e) {
            retire();
            throw e;
        }
    }

    private void finish(Lease lease, Surface surface, Reply reply, JSONObject data, Throwable error) {
        lease.busy = false;
        if (current != lease || surface != lease.sent) {
            reply.send(null, new IllegalStateException("SURFACE_REPLACED"));
            return;
        }
        if (error != null && !String.valueOf(error.getMessage()).endsWith("NO_FRAME")) {
            Log.w(TAG, "Guest preview unavailable", error);
            retire();
        }
        reply.send(data, error);
    }

    private void unbind(String sink) {
        WORKER.execute(() -> {
            try { AndroidGuestVm.releaseSurface(app, sink); }
            catch (Exception e) { Log.w(TAG, "Guest preview release", e); }
        });
    }

    private void retire() {
        Lease old = current;
        if (old == null) return;
        current = null;
        old.producer.setCallback(null);
        retiring.add(old);
        unbind(old.sink);
        WORKER.execute(() -> main.post(() -> {
            if (retiring.remove(old)) old.producer.release();
        }));
    }

    void close() {
        closed = true;
        retire();
        // Engine teardown cannot wait for a stalled consumer. EGL on the
        // provider thread will detect an abandoned window on swap.
        for (Lease old : retiring) old.producer.release();
        retiring.clear();
    }
}
