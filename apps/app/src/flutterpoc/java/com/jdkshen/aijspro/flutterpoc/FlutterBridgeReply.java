package com.jdkshen.aijspro.flutterpoc;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Admission and delivery boundaries for a single Flutter channel request. */
final class FlutterBridgeReply {
    private static final String BUSY =
            "{\"ok\":false,\"errorCode\":\"BRIDGE_BUSY\",\"retryable\":true,\"retryAfterMs\":1000,"
            + "\"message\":\"请求队列已满，请稍后重试\",\"error\":\"请求队列已满，请稍后重试\"}";

    // Only a rejected submission is safe to retry. A worker error may follow a side effect.
    static void submit(Executor reader, Runnable job, Consumer<String> reply) {
        try {
            reader.execute(job);
        } catch (RejectedExecutionException rejected) {
            reply.accept(BUSY);
        }
    }

    private boolean completed;

    /** Called on main, just before dispatch (not when the worker computes its result). */
    boolean deliver(BooleanSupplier current, Consumer<String> reply, String json) {
        if (completed) return false;
        completed = true;
        if (!current.getAsBoolean()) return false;
        reply.accept(json);
        return true;
    }
}
