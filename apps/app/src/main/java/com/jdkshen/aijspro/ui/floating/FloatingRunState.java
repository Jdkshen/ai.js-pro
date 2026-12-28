package com.jdkshen.aijspro.ui.floating;

/** Presentation state for both floating launchers; live task snapshots remain authoritative. */
public final class FloatingRunState {
    private enum Phase { IDLE, STARTING, RUNNING, STOPPING }
    private Phase phase = Phase.IDLE;
    private long actionAfter;
    private long pendingUntil;

    public void update(boolean tasksRunning, long now) {
        // A launch admission is pending until the caller reports its synchronous return/failure.
        // Never infer launch failure from an arbitrary cold-start/authentication timeout.
        if (phase == Phase.STARTING && !tasksRunning) return;
        if (phase == Phase.STOPPING && tasksRunning && now < pendingUntil) return;
        phase = tasksRunning ? Phase.RUNNING : Phase.IDLE;
    }

    public boolean beginStart(long now) {
        if (phase != Phase.IDLE || !enabled(now)) return false;
        phase = Phase.STARTING;
        actionAfter = now + 500L;
        return true;
    }

    /** Share the button debounce, but let ViewHost own its asynchronous launch and close. */
    public boolean beginHosted(long now) {
        if (phase == Phase.STARTING || !enabled(now)) return false;
        actionAfter = now + 500L;
        return true;
    }

    /** Launch routes register queued tasks before returning; false also covers an already finished task. */
    public void launchReturned(boolean tasksRegistered) {
        phase = tasksRegistered ? Phase.RUNNING : Phase.IDLE;
    }

    public boolean beginStop(long now) {
        if ((phase != Phase.RUNNING && phase != Phase.STARTING) || !enabled(now)) return false;
        phase = Phase.STOPPING;
        actionAfter = now + 500L;
        pendingUntil = now + 2000L;
        return true;
    }

    public void startFailed() { phase = Phase.IDLE; }
    public boolean stopAction() { return phase != Phase.IDLE; }
    public boolean enabled(long now) {
        return now >= actionAfter && phase != Phase.STOPPING;
    }

    /** Wake at the debounce/retry boundary even when it falls between normal status ticks. */
    public long nextRefreshDelay(long now) {
        if (now < actionAfter) return Math.min(1000L, actionAfter - now);
        if (phase == Phase.STOPPING && now < pendingUntil) return Math.min(1000L, pendingUntil - now);
        return 1000L;
    }
}
