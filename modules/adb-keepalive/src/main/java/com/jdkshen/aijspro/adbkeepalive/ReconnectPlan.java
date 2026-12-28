package com.jdkshen.aijspro.adbkeepalive;

/** Retry only a failed connection. No command, payload or credentials are ever retained. */
public final class ReconnectPlan {
    private static final long[] DELAY_MS = {2_000, 5_000, 10_000, 30_000};
    private int next;
    private long generation;
    private Ticket waiting;

    public static final class Ticket {
        public final long delayMillis;
        public final int attempt;
        private final long generation;

        private Ticket(long generation, int attempt, long delayMillis) {
            this.generation = generation;
            this.attempt = attempt;
            this.delayMillis = delayMillis;
        }
    }

    /** Repeated death callbacks must not consume or duplicate a scheduled attempt. */
    public synchronized Ticket failed() {
        if (waiting != null || next >= DELAY_MS.length) return null;
        waiting = new Ticket(generation, next + 1, DELAY_MS[next]);
        return waiting;
    }

    /** A Wi-Fi return may expedite a pending retry, without increasing the budget. */
    public synchronized Ticket wifiReturned() {
        if (waiting == null || waiting.delayMillis <= 850L) return null;
        return waiting = new Ticket(generation, waiting.attempt, 850L);
    }

    public synchronized boolean begin(Ticket ticket) {
        if (ticket == null || ticket != waiting || ticket.generation != generation) return false;
        waiting = null;
        next++;
        return true;
    }

    public synchronized boolean exhausted() {
        return next == DELAY_MS.length && waiting == null;
    }

    public synchronized void reset() {
        generation++;
        next = 0;
        waiting = null;
    }
}
