package com.jdkshen.aijspro.vd;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;

/** One ordered consumer, with only the latest unsent MOVE retained between gesture edges. */
final class VdTouchQueue {
    static final int DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3;
    interface Sink { void inject(String owner, int action, int display, int x, int y, long time); }
    private static final class Event {
        final String owner;
        final int action, display, x, y;
        final long time;
        Event(String owner, int action, int display, int x, int y, long time) {
            this.owner=owner;
            this.action = action; this.display = display; this.x = x; this.y = y; this.time = time;
        }
    }
    private final Executor executor;
    private final Sink sink;
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private boolean draining, closed;

    VdTouchQueue(Executor executor, Sink sink) { this.executor = executor; this.sink = sink; }

    void offer(int action,int display,int x,int y,long time) { offer("",action,display,x,y,time); }
    synchronized void offer(String owner, int action, int display, int x, int y, long time) {
        if (closed) return;
        Event last = events.peekLast();
        if (action == MOVE && last != null && last.action == MOVE && last.display == display && last.owner.equals(owner)) events.removeLast();
        events.addLast(new Event(owner, action, display, x, y, time));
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
            try { sink.inject(event.owner, event.action, event.display, event.x, event.y, event.time); }
            catch (RuntimeException ignored) { /* An input failure must not strand later UP/CANCEL edges. */ }
        }
    }
}
