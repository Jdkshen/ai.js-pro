package com.stardust.autojs.execution;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import java.io.IOException;

/** A per-call single-use receiver. Never lend a Bitmap to a second request. */
final class ScriptFrameSink extends IScriptFrameSink.Stub implements AutoCloseable {
    private final String id;
    private final boolean raw;
    private boolean sealed;
    private Bitmap bitmap;
    private ParcelFileDescriptor pipe;

    ScriptFrameSink(String id, boolean raw) {
        this.id = id;
        this.raw = raw;
    }

    private boolean accepts(String key, boolean isRaw) {
        return !sealed && raw == isRaw && id.equals(key) && Binder.getCallingUid() == Process.myUid();
    }

    @Override public synchronized void deliver(String key, Bitmap pixels) {
        if (pixels == null) return;
        if (!accepts(key, true)) { pixels.recycle(); return; }
        sealed = true;
        bitmap = pixels;
    }

    @Override public synchronized void deliverJpeg(String key, ParcelFileDescriptor input) {
        if (input == null) return;
        if (!accepts(key, false)) { closePipe(input); return; }
        sealed = true;
        pipe = input;
    }

    synchronized void commit(Bundle reply, boolean trace) {
        if (!raw && pipe != null) {
            long start = SystemClock.elapsedRealtimeNanos();
            try (ParcelFileDescriptor.AutoCloseInputStream stream =
                         new ParcelFileDescriptor.AutoCloseInputStream(pipe)) {
                pipe = null;
                bitmap = BitmapFactory.decodeStream(stream);
                if (trace) reply.putLong("pipeDecodeNs", SystemClock.elapsedRealtimeNanos() - start);
            } catch (IOException e) {
                throw new IllegalStateException("VD_FRAME_READ_FAILED", e);
            }
        }
        if (bitmap == null) throw new IllegalStateException("VD_FRAME_DECODE_FAILED");
        reply.putParcelable("pixels", bitmap);
        bitmap = null;
    }

    private static void closePipe(ParcelFileDescriptor fd) {
        try { fd.close(); } catch (IOException ignored) { }
    }

    @Override public synchronized void close() {
        sealed = true;
        if (bitmap != null) bitmap.recycle();
        if (pipe != null) closePipe(pipe);
        bitmap = null;
        pipe = null;
    }
}
