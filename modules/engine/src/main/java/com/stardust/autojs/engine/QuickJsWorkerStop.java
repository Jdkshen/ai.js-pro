package com.stardust.autojs.engine;

/**
 * The worker handle may be returned before the script thread has an engine.
 * Deliver a stop once, on whichever side arrives second. Never hold the
 * monitor while interrupting the engine or retain it in the result table.
 */
final class QuickJsWorkerStop {
    private boolean started;
    private boolean requested;

    void onStart(Runnable stop) {
        synchronized (this) {
            if (started) return;
            started = true;
            if (!requested) return;
        }
        stop.run();
    }

    void request(Runnable stop) {
        synchronized (this) {
            if (requested) return;
            requested = true;
            if (!started) return;
        }
        stop.run();
    }
}
