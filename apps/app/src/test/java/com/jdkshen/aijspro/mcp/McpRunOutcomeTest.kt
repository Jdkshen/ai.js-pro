package com.jdkshen.aijspro.mcp

import com.stardust.autojs.runtime.exception.ScriptInterruptedException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpRunOutcomeTest {

    @Test
    fun treatsScriptInterruptedAsNormalStop() {
        assertTrue(McpRunOutcome.isInterrupt(ScriptInterruptedException()))
        assertTrue(McpRunOutcome.isInterrupt(ScriptInterruptedException(InterruptedException())))
        assertTrue(McpRunOutcome.isInterrupt(IllegalStateException("boom", InterruptedException())))
    }

    @Test
    fun treatsQuickJsInterruptMessageAsNormalStop() {
        val oldSignals = listOf(RuntimeException("Script execution interrupted"),
            IllegalStateException("JS execution Interrupted by user"))
        for (signal in oldSignals) {
            assertTrue(McpRunOutcome.isInterrupt(signal, legacyQuickJs = true))
            assertFalse(McpRunOutcome.isInterrupt(signal))
        }
    }

    @Test
    fun arbitraryScriptMessagesDoNotCancelRuns() {
        for (msg in listOf("QA_UNINTERRUPTED_FAILURE", "uninterrupted operation failed",
                "interrupted", "Error: Script execution interrupted", "InternalError: interrupted")) {
            assertFalse(McpRunOutcome.isInterrupt(IllegalStateException(msg)))
            assertFalse(McpRunOutcome.isInterrupt(RuntimeException(msg), legacyQuickJs = true))
        }
        val signal = McpExecutionSignal()
        assertTrue(signal.start {})
        assertTrue(signal.requestStop {})
        val error = IllegalStateException("JS execution Interrupted by user")
        val outcome = if (McpRunOutcome.isInterrupt(error)) "STOPPED" else "FAILED"
        org.junit.Assert.assertEquals("FAILED", signal.finish(outcome) {})
    }

    @Test
    fun keepsRealErrorsAsErrors() {
        assertFalse(McpRunOutcome.isInterrupt(RuntimeException("TypeError: x is not a function")))
        assertFalse(McpRunOutcome.isInterrupt(IllegalArgumentException("找不到脚本")))
        assertFalse(McpRunOutcome.isInterrupt(RuntimeException("boom", IllegalArgumentException("cause"))))
    }
}
