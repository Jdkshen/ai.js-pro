package org.autojs.source.engine.android;

import android.app.ApplicationExitInfo;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class NodeProcessExitTest {
    @Test public void waitsForSystemPublicationOnlyIfNeeded() {
        java.util.List<Long> pauses = new java.util.ArrayList<>();
        assertEquals("now",NodeProcessExit.awaitRecord(last -> "now",pauses::add));
        assertTrue(pauses.isEmpty());
        assertEquals("late",NodeProcessExit.awaitRecord(last -> pauses.size()==2?"late":null,pauses::add));
        assertEquals(java.util.Arrays.asList(40L,100L),pauses);
        pauses.clear();
        assertNull(NodeProcessExit.awaitRecord(last -> null,pauses::add));
        assertEquals(4,pauses.size());
        assertTrue(pauses.stream().mapToLong(Long::longValue).sum()<800);
    }

    @Test public void preliminaryUnknownCanSettleOrStayUnknown() {
        int[] attempt = {0};
        assertEquals("signal 9",NodeProcessExit.awaitRecord(last -> {
            if (++attempt[0] < 3) return last ? "unknown" : null;
            return "signal 9";
        }, ms -> {}));
        assertEquals(3,attempt[0]);
        assertEquals("unknown",NodeProcessExit.awaitRecord(last -> last ? "unknown" : null,ms -> {}));
    }

    @Test public void interruptedLookupPreservesCancellation() {
        try {
            assertNull(NodeProcessExit.awaitRecord(last -> null,ms -> { throw new InterruptedException(); }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test public void samePidMustAlsoMatchSlotAndJobStart() {
        String slot = "app:node24_2";
        assertTrue(NodeProcessExit.matches(81,slot,100,81,slot,100));
        assertFalse(NodeProcessExit.matches(81,slot,100,81,slot,99));
        assertFalse(NodeProcessExit.matches(81,slot,100,81,"app:node24_1",101));
        assertFalse(NodeProcessExit.matches(81,slot,100,82,slot,101));
        assertFalse(NodeProcessExit.matches(0,slot,100,0,slot,101));
        assertFalse(NodeProcessExit.matches(81,"",100,81,"",101));
    }

    @Test public void watchdogStopAndCleanupFailureAreDistinct() throws Exception {
        for (boolean cancelled : new boolean[] {true, false}) {
            JSONObject reply = NodeProcessExit.retirement(cancelled, "清理超时");
            assertTrue(reply.getBoolean("slotRetired"));
            assertFalse(reply.getBoolean("success"));
            assertEquals(cancelled, reply.getBoolean("cancelled"));
            assertEquals(cancelled ? "CANCELLED" : "ENGINE_ERROR", reply.getString("status"));
            assertTrue(reply.getString("message").contains("清理超时"));
        }
    }

    @Test public void aSignalAloneDoesNotProveLowMemory() {
        assertEquals("系统低内存回收", NodeProcessExit.reason(ApplicationExitInfo.REASON_LOW_MEMORY));
        assertEquals("进程因信号退出", NodeProcessExit.reason(ApplicationExitInfo.REASON_SIGNALED));
        assertEquals("原生进程崩溃", NodeProcessExit.reason(ApplicationExitInfo.REASON_CRASH_NATIVE));
        assertEquals("进程退出", NodeProcessExit.reason(-1));
    }
}
