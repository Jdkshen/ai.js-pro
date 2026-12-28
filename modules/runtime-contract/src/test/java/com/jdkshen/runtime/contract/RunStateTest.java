package com.jdkshen.runtime.contract;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static com.jdkshen.runtime.contract.RunState.Phase.*;
import static org.junit.Assert.*;

public class RunStateTest {
    private RunRequest request() {
        return new RunRequest("project/src/main.js", RunRequest.Origin.MCP, "nodejs");
    }

    @Test public void twoJobsAndLateOrReorderedReceipts() {
        RunRequest one = request(), two = request();
        RunState a = new RunState(one), b = new RunState(two);
        assertNotEquals(one.runId, two.runId);
        assertTrue(a.queue("a")); assertTrue(b.queue("b"));
        assertTrue(a.advance(STARTING)); assertTrue(b.advance(STARTING));
        assertFalse(b.receipt(one.runId, 1, RUNNING, 7, "node24"));
        assertTrue(b.receipt(two.runId, 3, RUNNING, 7, "node24"));
        assertFalse(b.receipt(two.runId, 3, SUCCEEDED, 7, ""));
        assertFalse(b.receipt(two.runId, 1, FAILED, 7, ""));
        assertFalse(b.receipt(two.runId, 4, FAILED, 9, ""));
        assertTrue(a.advance(STOPPING));
        assertFalse(a.receipt(one.runId, 1, RUNNING, 6, "rhino"));
        assertTrue(a.receipt(one.runId, 2, CANCELLED, 6, "rhino"));
        assertFalse(a.receipt(one.runId, 3, SUCCEEDED, 6, ""));
        assertEquals("STOPPED", a.snapshot().phase.legacy());
        assertEquals(4, a.snapshot().eventSequence);
        assertEquals(RUNNING, b.snapshot().phase);
        assertTrue(b.receipt(two.runId, 4, SUCCEEDED, 7, ""));
        assertEquals("node24", b.snapshot().actualEngine);
        assertEquals("b", b.snapshot().taskToken);
    }

    @Test public void forwardingAndEarlyFailureNeedNoEngine() {
        RunRequest a = request();
        RunRequest b = RunRequest.fromOwner(a.runId, "staged", a.origin.name(), a.requestedEngine);
        assertEquals(a.runId, b.runId);
        assertEquals(a.origin, b.origin);
        RunState state = new RunState(b);
        assertTrue(state.advance(STARTING));
        assertEquals("QUEUED", state.snapshot().phase.legacy());
        assertTrue(state.advance(FAILED));
        assertFalse(state.started(33, "rhino"));
        assertEquals(-1, state.snapshot().engineExecutionId);
    }

    @Test public void samePathCannotReviveOldSession() {
        RunRequest previous = request(), next = request();
        RunState current = new RunState(next);
        assertTrue(current.queue("script:1"));
        assertFalse(current.receipt(previous.runId, 100, FAILED, 2, ""));
        assertTrue(current.receipt(next.runId, 1, RUNNING, 2, "node24"));
        assertFalse(current.advance(STARTING));
        assertTrue(current.advance(STOPPING));
        assertEquals(STOPPING, current.snapshot().phase);
        assertTrue(current.advance(FAILED));
        assertFalse(current.advance(CANCELLED));
    }

    @Test public void concurrentTerminalsAreReportedExactlyOnce() throws Exception {
        RunState state = new RunState(request());
        assertTrue(state.started(1, "node24"));
        Map<String, Long> old = RunMetrics.snapshot();
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        Thread[] threads = new Thread[12];
        for (int i=0; i<threads.length; i++) {
            RunState.Phase phase = i%2==0 ? SUCCEEDED : CANCELLED;
            threads[i] = new Thread(() -> {
                try { start.await(); } catch (InterruptedException ex) { throw new AssertionError(ex); }
                if (state.advance(phase)) count.incrementAndGet();
            });
            threads[i].start();
        }
        start.countDown();
        for (Thread thread: threads) thread.join(3000);
        assertEquals(1, count.get());
        assertEquals(2, state.snapshot().eventSequence);
        Map<String, Long> current = RunMetrics.snapshot();
        assertEquals(1L, current.get("succeeded") + current.get("cancelled")
                - old.get("succeeded") - old.get("cancelled"));
        assertFalse(current.toString().contains("main.js"));
    }
}
