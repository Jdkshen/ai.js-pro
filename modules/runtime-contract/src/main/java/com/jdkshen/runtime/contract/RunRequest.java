package com.jdkshen.runtime.contract;

import java.util.UUID;

/** Internal correlation fields. Never put these in user script arguments or persist script text. */
public final class RunRequest {
    public enum Origin { MCP, EDITOR, FILE, PROJECT, SCHEDULE, INTENT, FLOATING, STANDALONE, ENGINE }

    public final String runId;
    public final String entry;
    public final Origin origin;
    public final String requestedEngine;

    public RunRequest(String entry, Origin origin, String requestedEngine) {
        this(UUID.randomUUID().toString(), entry, origin, requestedEngine);
    }

    private RunRequest(String id, String entry, Origin origin, String engine) {
        this.runId = id;
        this.entry = entry == null ? "" : entry;
        this.origin = origin == null ? Origin.ENGINE : origin;
        this.requestedEngine = engine == null ? "" : engine;
    }

    public static RunRequest fromOwner(String id, String entry, String origin, String engine) {
        if (id == null || id.isEmpty()) return new RunRequest(entry, Origin.ENGINE, engine);
        if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid runId");
        return new RunRequest(id, entry, Origin.valueOf(origin), engine);
    }
}
