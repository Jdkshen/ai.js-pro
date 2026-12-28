package com.jdkshen.aijspro.adbkeepalive;

import java.util.function.LongSupplier;

/** Usage by commands and displays is authoritative in all modes. Only smart mode
 * additionally bridges the gaps between commands of a running script. */
public final class IdlePolicy {
    private final LongSupplier clock;
    private KeepAliveMode mode = KeepAliveMode.ECO;
    private int users;
    private boolean task, closed;
    private long idleSince;

    public IdlePolicy(LongSupplier clock) {
        this.clock = clock;
        idleSince = clock.getAsLong();
    }

    public synchronized void configure(KeepAliveMode value, boolean taskActive) {
        if (closed) throw new IllegalStateException("内置 ADB 正在释放");
        boolean hold = value == KeepAliveMode.SMART && taskActive;
        if (mode != value || task != hold) idleSince = clock.getAsLong();
        mode = value;
        task = hold;
    }

    public synchronized boolean acquire() {
        if (closed) return false;
        users++;
        return true;
    }

    public synchronized void release() {
        if (users <= 0) throw new IllegalStateException("unbalanced service lease");
        if (--users == 0) idleSince = clock.getAsLong();
    }

    public synchronized boolean retireIfIdle() {
        if (closed || users != 0 || task || mode == KeepAliveMode.CONTINUOUS ||
                clock.getAsLong() - idleSince < mode.idleMillis) return false;
        return closed = true;
    }
}
