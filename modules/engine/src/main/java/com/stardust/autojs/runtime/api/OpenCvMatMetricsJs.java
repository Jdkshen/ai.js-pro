package com.stardust.autojs.runtime.api;

import org.opencv.core.Mat;
import java.io.Closeable;
import java.util.Arrays;

/** One lease per script. The last close restores the default destination for new Mats. */
public final class OpenCvMatMetricsJs implements Closeable {
    static {
        OpenCvJs.initialize();
        System.loadLibrary("opencv_metrics");
    }

    private boolean leased;
    private static native boolean nativeChange(boolean enabled);
    private static native void nativeKnown(long dataAddress);
    private static native boolean nativeActive();
    private static native void nativeRead(long[] result);

    public synchronized boolean enable() {
        if (!leased) leased = nativeChange(true);
        return leased;
    }
    public synchronized boolean disable() {
        if (!leased) return !nativeActive();
        boolean active = nativeChange(false);
        leased = false;
        return !active;
    }
    public boolean active() { return nativeActive(); }
    public synchronized void observe(Mat m) {
        if (leased && m != null) nativeKnown(m.dataAddr());
    }
    public String read() {
        long[] result = new long[4];
        nativeRead(result);
        return Arrays.toString(result);
    }
    @Override public void close() { disable(); }
}
