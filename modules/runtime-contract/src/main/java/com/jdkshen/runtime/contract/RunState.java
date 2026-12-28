package com.jdkshen.runtime.contract;

/** One writer per execution. The list cursor, IPC delivery counter and eventSequence are independent. */
public final class RunState {
    public enum Phase {
        CREATED, QUEUED, STARTING, RUNNING, STOPPING, SUCCEEDED, FAILED, CANCELLED;
        public boolean terminal() { return this == SUCCEEDED || this == FAILED || this == CANCELLED; }
        public String legacy() {
            if (this == CANCELLED) return "STOPPED";
            if (this == STARTING || this == CREATED) return "QUEUED";
            return name();
        }
    }

    public static final class Snapshot {
        public final Phase phase;
        public final long eventSequence;
        public final String actualEngine, taskToken;
        public final int engineExecutionId;

        private Snapshot(Phase phase, long sequence, String actual, String token, int execution) {
            this.phase = phase;
            eventSequence = sequence;
            actualEngine = actual;
            taskToken = token;
            engineExecutionId = execution;
        }
    }

    public final RunRequest request;
    private final long createdNanos = System.nanoTime();
    private volatile Snapshot current = new Snapshot(Phase.CREATED, 0L, "", "", -1);
    private final boolean observe;
    private long lastReceipt;

    public RunState(RunRequest request) { this(request, true); }

    public RunState(RunRequest request, boolean observe) {
        this.request = request;
        this.observe = observe;
    }

    public Snapshot snapshot() { return current; }

    public synchronized boolean advance(Phase phase) {
        return transition(phase, "", "", -1);
    }

    public synchronized boolean queue(String token) {
        return transition(Phase.QUEUED, "", token, -1);
    }

    public synchronized boolean started(int execution, String engine) {
        return transition(Phase.RUNNING, engine, "", execution);
    }

    /** Remote sequence is meaningful only within this request. A local stop may race STARTED. */
    public synchronized boolean receipt(String runId, long sequence, Phase phase, int execution, String engine) {
        if (!request.runId.equals(runId) || sequence <= lastReceipt) return false;
        if (phase != Phase.RUNNING && !phase.terminal()) return false;
        if (!transition(phase, engine, "", execution)) return false;
        lastReceipt = sequence;
        return true;
    }

    private boolean transition(Phase phase, String actual, String token, int execution) {
        Snapshot old = current;
        if (old.phase.terminal() || phase == old.phase || phase == Phase.CREATED) return false;
        if (phase == Phase.QUEUED && old.phase != Phase.CREATED) return false;
        if (phase == Phase.STARTING && old.phase != Phase.CREATED && old.phase != Phase.QUEUED) return false;
        if (phase == Phase.RUNNING && old.phase == Phase.STOPPING) return false;
        if (old.engineExecutionId >= 0 && execution >= 0 && old.engineExecutionId != execution) return false;
        current = new Snapshot(phase, old.eventSequence + 1,
                actual == null || actual.isEmpty() ? old.actualEngine : actual,
                token == null || token.isEmpty() ? old.taskToken : token,
                execution < 0 ? old.engineExecutionId : execution);
        if (observe && phase.terminal()) RunMetrics.finished(phase, System.nanoTime() - createdNanos);
        return true;
    }
}
