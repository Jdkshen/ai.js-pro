package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import com.jdkshen.runtime.contract.RunRequest;
import com.jdkshen.runtime.contract.RunState;
import com.jdkshen.runtime.contract.RunState.Phase;
import com.stardust.autojs.execution.ExecutionConfig;

/** Shared by the native and script Messenger transports. The owning process serializes transitions. */
public final class HostRun {
    private final RunState state;
    long lastContact;
    boolean probed;
    public HostRun(RunRequest request, String token) {
        state = new RunState(request);
        state.queue(token);
    }

    public void writeTo(Bundle outgoing) {
        RunRequest request = state.request;
        outgoing.putString("runId", request.runId);
        outgoing.putString("runOrigin", request.origin.name());
        outgoing.putString("runEngine", request.requestedEngine);
    }

    public static RunRequest restored(Bundle data) {
        return RunRequest.fromOwner(data.getString("runId"), data.getString("path"),
                data.getString("runOrigin"), data.getString("runEngine"));
    }

    public static void forward(ExecutionConfig config, Bundle data, String entry) {
        config.forwardRun(RunRequest.fromOwner(data.getString("runId"), entry,
                data.getString("runOrigin"), data.getString("runEngine")));
    }

    public String id() { return state.request.runId; }
    public String origin() { return state.request.origin.name(); }
    public RunState.Snapshot snapshot() { return state.snapshot(); }
    public void submitting() { state.advance(Phase.STARTING); }
    public void stopping() { state.advance(Phase.STOPPING); }
    public void cancelPending() { state.advance(Phase.CANCELLED); }
    public void disconnected() { state.advance(Phase.FAILED); }

    public boolean accept(Bundle reply, Phase phase) {
        if (reply == null) return false;
        if (phase.terminal() && reply.getBoolean("interrupted")) {
            phase = Phase.CANCELLED;
        }
        boolean accepted = state.receipt(reply.getString("runId"), reply.getLong("eventSequence", 0L),
                phase, reply.getInt("executionId", -1), reply.getString("engine"));
        if (accepted) lastContact = android.os.SystemClock.uptimeMillis();
        return accepted;
    }
}
