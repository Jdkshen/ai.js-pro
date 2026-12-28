package com.jdkshen.aijspro.vd;

import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import java.util.LinkedHashMap;

/** One bounded exact-comparison baseline per source. Never lends a cached bitmap to a caller. */
final class VdStreamResult {
    static final int LIMIT = VdFramePixels.MAX_RAW_BYTES;
    private static final long IDLE_MS = 3000;
    private static final LinkedHashMap<String, Previous> cache = new LinkedHashMap<>();
    private static final class Previous implements Runnable {
        final String epoch;
        long sequence, used;
        final int x, y;
        final Bitmap image;
        Previous(String epoch, long sequence, int x, int y, Bitmap image) {
            this.epoch = epoch;
            this.sequence = sequence;
            this.x = x;
            this.y = y;
            this.image = image;
            used = SystemClock.uptimeMillis();
        }
        @Override public void run() {
            synchronized (cache) {
                if (cache.get(epoch) != this) return;
                long remaining = used + IDLE_MS - SystemClock.uptimeMillis();
                if (remaining <= 0) retire(epoch);
                else timer().postDelayed(this, remaining);
            }
        }
    }
    // Standalone shell services may have no Android main Looper.
    private static final class Timer {
        static final Handler CLEANUP = create();
        static Handler create() {
            android.os.HandlerThread thread = new android.os.HandlerThread("vd-baseline-expiry");
            thread.start();
            return new Handler(thread.getLooper());
        }
    }
    private static Handler timer() { return Timer.CLEANUP; }

    static void retire(String epoch) {
        synchronized (cache) {
            Previous old = cache.remove(epoch);
            if (old != null) {
                timer().removeCallbacks(old);
                old.image.recycle();
            }
        }
    }

    static Bundle error(String code) {
        Bundle b = new Bundle();
        b.putString("error", code);
        return b;
    }

    static void discard(Bundle b) {
        Bitmap pixels = b.getParcelable("pixels");
        if (pixels != null) pixels.recycle();
        b.remove("pixels");
    }

    // Unmapping a multi-MiB buffer can stall the synchronous reply. Share the
    // expiry worker, with at most one queued/in-progress release across all screens.
    private static final java.util.concurrent.atomic.AtomicBoolean retiring =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void sent(Bundle b) {
        Bitmap pixels = b.getParcelable("pixels");
        if (pixels == null) return;
        b.remove("pixels");
        if (retiring.compareAndSet(false, true)) {
            if (timer().post(() -> {
                try { pixels.recycle(); }
                finally { retiring.set(false); }
            })) return;
            retiring.set(false);
        }
        pixels.recycle();
    }

    private static Bundle observation(String epoch, long sequence, long time, String source) {
        Bundle b = new Bundle();
        b.putString("epoch", epoch);
        b.putString("source", source);
        b.putLong("sequence", sequence);
        b.putLong("observed", time);
        return b;
    }

    // An immutable transport may be parcelled again for identical pixels. This
    // still delivers a real frame with its own handle and current source metadata.
    static Bundle reader(VdImageSnapshotter.Raw raw, String epoch) {
        Bundle b = observation(epoch, raw.sequence, raw.observed, "IMAGE_READER");
        if (raw.bitmap != null) {
            b.putParcelable("pixels", raw.bitmap);
            if (raw.transportHit) b.putBoolean("transportHit", true);
            else b.putInt("copiedBytes", raw.bitmap.getByteCount());
        } else {
            b.putBoolean("same", true);
            b.putBoolean("cached", true);
        }
        if (raw.transportNs >= 0) b.putLong("transportNs", raw.transportNs);
        if (raw.compareNs >= 0) {
            b.putBoolean("compared", true);
            b.putLong("compareNs", raw.compareNs);
        }
        return b;
    }

    // Bitmap is itself an FD-backed Parcelable on API 31+ via asShared(). On older versions
    // let Android parcel the software bitmap. Never put raw image bytes in a Bundle array.
    static Bundle frame(Bitmap bitmap, String epoch, long sequence, long time,
                        String source, int x, int y, long after, boolean compare) {
        boolean retained = false;
        try {
            if (bitmap.getByteCount() > LIMIT) return error("VD_FRAME_TOO_LARGE");
            Bundle b = observation(epoch, sequence, time, source);
            b.putInt("copiedBytes", bitmap.getByteCount());
            if (compare) {
                synchronized (cache) {
                    Previous prev = cache.get(epoch);
                    if (prev != null && prev.sequence == after && prev.x == x && prev.y == y
                            && prev.image.getWidth() == bitmap.getWidth() && prev.image.getHeight() == bitmap.getHeight()) {
                        long start = SystemClock.elapsedRealtimeNanos();
                        boolean equal = prev.image.sameAs(bitmap);
                        b.putLong("compareNs", SystemClock.elapsedRealtimeNanos() - start);
                        b.putBoolean("compared", true);
                        if (equal) {
                            prev.sequence = sequence;
                            prev.used = SystemClock.uptimeMillis();
                            b.putBoolean("same", true);
                            return b;
                        }
                    }
                    if (prev == null || sequence >= prev.sequence) {
                        retire(epoch);
                        if (cache.size() >= 3) retire(cache.keySet().iterator().next());
                        Previous next = new Previous(epoch, sequence, x, y, bitmap);
                        cache.put(epoch, next);
                        retained = true;
                        timer().postDelayed(next, IDLE_MS);
                        // Retire may run as soon as the monitor is released.
                        Bitmap copy = Build.VERSION.SDK_INT >= 31 ? bitmap.asShared()
                                : bitmap.copy(Bitmap.Config.ARGB_8888, false);
                        if (copy == null) return error("VD_FRAME_COPY_FAILED");
                        b.putParcelable("pixels", copy);
                        return b;
                    }
                }
            }
            Bitmap transport = Build.VERSION.SDK_INT >= 31 ? bitmap.asShared() : bitmap;
            b.putParcelable("pixels", transport);
            retained = transport == bitmap;
            return b;
        } catch (RuntimeException | OutOfMemoryError failure) {
            return error("VD_FRAME_COPY_FAILED");
        } finally {
            if (!retained) bitmap.recycle();
        }
    }
}
