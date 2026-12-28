package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class McpExecutionLifecycleTest {
    @Test fun ordinalReuseAcrossRestartDoesNotReuseThePublicId() {
        val old = McpExecutionIdentity(UUID.fromString("00000000-0000-0000-0000-000000000001"))
        val current = McpExecutionIdentity(UUID.fromString("00000000-0000-0000-0000-000000000002"))
        assertNotEquals(old.id(1), current.id(1))
        assertEquals("SERVICE_RESTARTED", current.missingCode(old.id(1)))
        assertEquals("SERVICE_RESTARTED", current.missingCode("mcp-1"))
        assertEquals("EXECUTION_NOT_FOUND", current.missingCode(current.id(1)))
        assertEquals("EXECUTION_NOT_FOUND", current.missingCode("mcp-unknown"))
    }

    @Test fun cancellingDuringStartupRejectsLateDelivery() {
        val signal = McpExecutionSignal()
        assertTrue(signal.starting())
        assertEquals("STARTING", signal.snapshot.phase.name)
        assertEquals("QUEUED", signal.state)
        assertFalse(signal.starting())
        assertEquals(2L, signal.snapshot.eventSequence)
        assertTrue(signal.requestStop {})
        assertFalse(signal.start { error("late start") })
        assertEquals("STOPPED", signal.finish("STOPPED") {})
        assertEquals("CANCELLED", signal.snapshot.phase.name)
        assertFalse(signal.starting())
        assertNull(signal.finish("SUCCEEDED") { error("duplicate delivery") })
        assertEquals(4L, signal.snapshot.eventSequence)
    }

    @Test fun stopBeforeRunnerStartCannotReturnToRunning() {
        val signal = McpExecutionSignal()
        var reason = ""
        assertTrue(signal.requestStop { reason = "service_stopped" })
        assertEquals("STOPPING", signal.state)
        assertFalse(signal.start { error("cancelled start must not run") })
        assertFalse(signal.requestStop { error("do not replace owner reason") })
        assertFalse(signal.await(0, TimeUnit.MILLISECONDS))
        assertEquals("STOPPED", signal.finish("STOPPED") { assertEquals("service_stopped", reason) })
        assertTrue(signal.await(0, TimeUnit.MILLISECONDS))
        assertNull(signal.finish("FAILED") { error("terminal state is final") })
    }

    @Test fun stopRequestDoesNotOverwriteAnInFlightTerminalReply() {
        for (outcome in listOf("FAILED", "SUCCEEDED")) {
            val signal = McpExecutionSignal()
            assertTrue(signal.start {})
            assertTrue(signal.requestStop {})
            assertEquals(outcome, signal.finish(outcome) {})
            assertEquals(outcome, signal.state)
            assertNull(signal.finish("STOPPED") { error("double finish") })
        }
    }

    @Test fun phoneStopIsVisibleInSummaryAndDetailUntilActualReceipt() {
        for (terminal in listOf("STOPPED", "FAILED", "SUCCEEDED")) {
            val signal = McpExecutionSignal()
            assertTrue(signal.start {})
            val id = signal.request.runId
            assertEquals("RUNNING", signal.observeHostStop("another-run", true).phase.legacy())
            assertEquals("RUNNING", signal.observeHostStop(id, false).phase.legacy())
            val observed = signal.observeHostStop(id, true)
            assertEquals("STOPPING", observed.phase.legacy())
            assertEquals(observed.eventSequence, signal.observeHostStop(id, true).eventSequence)
            assertFalse(signal.requestStop { error("a second stop must not be submitted") })
            assertFalse(signal.await(0, TimeUnit.MILLISECONDS))
            assertEquals(terminal, signal.finish(terminal) {})
            assertEquals(terminal, signal.observeHostStop(id, true).phase.legacy())
            assertTrue(signal.await(0, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun phoneStopDuringStartupDoesNotMakeLateStartOrFailureSuccessful() {
        val signal = McpExecutionSignal()
        assertTrue(signal.starting())
        assertEquals("STOPPING", signal.observeHostStop(signal.request.runId, true).phase.legacy())
        assertFalse(signal.start { error("late start") })
        assertEquals("FAILED", signal.finish("FAILED") {})
    }

    @Test fun completionPublishesResultBeforeWakingAnExistingWaiter() {
        val signal = McpExecutionSignal()
        var result = ""
        assertTrue(signal.start {})
        assertFalse(signal.await(1, TimeUnit.MILLISECONDS))
        assertEquals("RUNNING", signal.state)
        val waiter = FutureTask {
            assertTrue(signal.await(3, TimeUnit.SECONDS))
            signal.state to result
        }
        val thread = Thread(waiter).apply { isDaemon = true; start() }
        try {
            assertEquals("SUCCEEDED", signal.finish("SUCCEEDED") { result = "saved" })
            assertEquals("SUCCEEDED" to "saved", waiter.get(3, TimeUnit.SECONDS))
            assertFalse(signal.requestStop { error("already finished") })
        } finally {
            thread.interrupt()
        }
    }
}
