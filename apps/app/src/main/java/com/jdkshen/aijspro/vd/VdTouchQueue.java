package com.jdkshen.aijspro.vd;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.Executor;

/**
 * One ordered consumer. Every event carries the complete pointer snapshot of its edge:
 * FLT-04 manual previews forward all fingers (pointer ids, coordinates and action index),
 * so the service can rebuild a multi-pointer MotionEvent like the scripted gesture path.
 */
final class VdTouchQueue {
    static final int DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3, POINTER_DOWN = 4, POINTER_UP = 5;
    static final int MAX_POINTERS = 10;

    static final class Event {
        final String owner;
        final int action, display, actionIndex;
        final int[] pointerIds, xs, ys;
        final long time;

        Event(String owner, int action, int display, int actionIndex,
              int[] pointerIds, int[] xs, int[] ys, long time) {
            this.owner = owner;
            this.action = action;
            this.display = display;
            this.actionIndex = actionIndex;
            // The caller may reuse its arrays after offer(); snapshots must stay intact while queued.
            this.pointerIds = pointerIds.clone();
            this.xs = xs.clone();
            this.ys = ys.clone();
            this.time = time;
        }

        int pointerCount() { return pointerIds.length; }
    }

    interface Sink { void inject(String owner, Event event); }

    private final Executor executor;
    private final Sink sink;
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private boolean draining, closed;

    VdTouchQueue(Executor executor, Sink sink) { this.executor = executor; this.sink = sink; }

    /** Single-pointer convenience for callers that never forward a second finger. */
    void offer(int action, int display, int x, int y, long time) { offer("", action, display, x, y, time); }
    synchronized void offer(String owner, int action, int display, int x, int y, long time) {
        offer(owner, action, display, 0, new int[]{0}, new int[]{x}, new int[]{y}, time);
    }

    /** actionIndex indexes pointerIds/xs/ys for POINTER_DOWN / POINTER_UP. */
    synchronized void offer(String owner, int action, int display, int actionIndex,
                            int[] pointerIds, int[] xs, int[] ys, long time) {
        if (closed) return;
        Event last = events.peekLast();
        // MOVE snapshots describe every pointer; only an identical pointer set may coalesce.
        if (action == MOVE && last != null && last.action == MOVE && last.display == display
                && last.owner.equals(owner) && Arrays.equals(last.pointerIds, pointerIds)) events.removeLast();
        events.addLast(new Event(owner, action, display, actionIndex, pointerIds, xs, ys, time));
        if (!draining) {
            draining = true;
            try { executor.execute(this::drain); }
            catch (RuntimeException error) { draining = false; events.clear(); throw error; }
        }
    }

    /** Already accepted edges drain in order; shutdown of the owned executor is the caller's job. */
    synchronized void close() { closed = true; }

    private void drain() {
        while (true) {
            Event event;
            synchronized (this) {
                event = events.pollFirst();
                if (event == null) { draining = false; return; }
            }
            try { sink.inject(event.owner, event); }
            catch (RuntimeException ignored) { /* An input failure must not strand later UP/CANCEL edges. */ }
        }
    }
}
