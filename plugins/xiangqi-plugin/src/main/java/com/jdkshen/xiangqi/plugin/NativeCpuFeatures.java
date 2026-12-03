package com.jdkshen.xiangqi.plugin;

/** Bound only to a small baseline ARMv8 probe, before any engine is loaded. */
final class NativeCpuFeatures {
    private NativeCpuFeatures() { }
    static native boolean supportsDotprod();
}
