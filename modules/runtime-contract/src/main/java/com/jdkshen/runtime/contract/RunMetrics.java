package com.jdkshen.runtime.contract;

/** Bounded, process-local totals only. No retention of IDs, paths, script text or errors. */
public final class RunMetrics {
    private RunMetrics() {}
    private static long succeeded, failed, cancelled, elapsedMillis, maxMillis;

    static synchronized void finished(RunState.Phase phase, long nanos) {
        if (phase == RunState.Phase.SUCCEEDED) succeeded++;
        else if (phase == RunState.Phase.CANCELLED) cancelled++;
        else failed++;
        long ms = Math.max(0, nanos / 1_000_000);
        elapsedMillis += ms;
        maxMillis = Math.max(maxMillis, ms);
    }

    public static synchronized java.util.Map<String, Long> snapshot() {
        java.util.Map<String, Long> totals = new java.util.LinkedHashMap<>();
        totals.put("succeeded", succeeded);
        totals.put("failed", failed);
        totals.put("cancelled", cancelled);
        totals.put("totalDurationMs", elapsedMillis);
        totals.put("maxDurationMs", maxMillis);
        return totals;
    }
}
