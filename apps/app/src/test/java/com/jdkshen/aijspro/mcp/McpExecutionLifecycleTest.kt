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

    @Test fun stopBeforeRunnerStartCannotReturnToRunning() {
        val signal = McpExecutionSignal()
        var reason = ""
        assertTrue(signal.requestStop { reason = "service_stopped" })
        assertEquals("STOPPING", signal.state)
        assertFalse(signal.start { error("cancelled start must not run") })
        assertFalse(signal.requestStop { error("do not replace owner reason") })
        assertFalse(signal.await(0, TimeUnit.MILLISECONDS))
        assertEquals("STOPPED", signal.finish("SUCCEEDED") { assertEquals("service_stopped", reason) })
        assertTrue(signal.await(0, TimeUnit.MILLISECONDS))
        assertNull(signal.finish("FAILED") { error("terminal state is final") })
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
