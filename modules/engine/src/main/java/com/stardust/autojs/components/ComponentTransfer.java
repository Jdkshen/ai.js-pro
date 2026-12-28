package com.stardust.autojs.components;

import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

/** Bounded socket inactivity and a separate sustained-low-throughput check for mirrored files. */
public final class ComponentTransfer {
    public static final int CONNECT_MS = 5000;
    public static final int READ_MS = 8000;
    private static final long WINDOW_NS = TimeUnit.SECONDS.toNanos(12);
    private static final long MIN_PER_SECOND = 96 * 1024;
    private long start;
    private long received;

    public ComponentTransfer() {
        this(System.nanoTime());
    }

    ComponentTransfer(long now) {
        start = now;
    }

    public void progress(int count, long remaining) throws SocketTimeoutException {
        progress(count, remaining, System.nanoTime());
    }

    void progress(int count, long remaining, long now) throws SocketTimeoutException {
        received += count;
        long elapsed = now - start;
        if (elapsed < WINDOW_NS) return;
        // Avoid throwing away a nearly finished transfer. Never apply this on the last route.
        if (remaining > 512 * 1024 && received < MIN_PER_SECOND * (elapsed / 1_000_000L) / 1000L) {
            throw new SocketTimeoutException("下载线路持续低速，切换备用线路");
        }
        start = now;
        received = 0;
    }
}
