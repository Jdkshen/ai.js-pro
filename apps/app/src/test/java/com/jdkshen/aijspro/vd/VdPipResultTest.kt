package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class VdPipResultTest {
    private fun active(id: Int) = JsonObject().apply {
        addProperty("ok", true)
        addProperty("displayId", id)
        addProperty("width", 540)
        addProperty("height", 1176)
        addProperty("dpi", 280)
    }

    @Test fun sameDisplayAfterDetachReportsActualSize() {
        val result = VdPipCloseResult.build(true, 21, null, active(21))
        assertTrue(result.get("ok").asBoolean)
        assertTrue(result.get("kept").asBoolean)
        assertFalse(result.get("displayStopped").asBoolean)
        assertEquals(21, result.get("displayId").asInt)
        assertEquals(540, result.get("width").asInt)
        assertEquals(1176, result.get("height").asInt)
        assertEquals(280, result.get("dpi").asInt)
    }

    @Test fun staleDisplayIsNotAConfirmedClose() {
        val changed = VdPipCloseResult.build(true, 21, null, active(22))
        assertFalse(changed.get("ok").asBoolean)
        assertFalse(changed.has("kept"))
        assertEquals("VD_DISPLAY_CHANGED", changed.get("code").asString)
        val lost = VdPipCloseResult.build(true, 21, null, JsonObject().apply { addProperty("ok", false) })
        assertEquals("VD_PIP_DISPLAY_NOT_READY", lost.get("code").asString)
    }

    @Test fun failedDetachWinsOverUnrelatedStatus() {
        val result = VdPipCloseResult.build(true, 21, "ERR VD_SURFACE_SWITCH_FAILED: test", active(21))
        assertTrue(result.get("closed").asBoolean)
        assertFalse(result.get("ok").asBoolean)
        assertFalse(result.has("kept"))
        assertEquals("VD_SURFACE_SWITCH_FAILED", result.get("code").asString)
    }

    @Test fun alreadyClosedIsAnIdempotentNoOp() {
        val result = VdPipCloseResult.build(false, null, null, null)
        assertTrue(result.get("ok").asBoolean)
        assertFalse(result.get("closed").asBoolean)
        assertFalse(result.get("stopped").asBoolean)
        assertFalse(result.has("kept"))
    }

    @Test fun timedOutLaunchCannotBeRevivedByLateCallback() {
        val result = VdPipResult<String>()
        assertEquals("timeout", result.await(0, "timeout", "interrupted"))
        assertFalse(result.complete("attached"))
        assertEquals("timeout", result.await(0, "timeout", "interrupted"))
    }

    @Test fun closeBeatsLateAttachAndReopenUsesNewResult() {
        val old = VdPipResult<String>()
        val fresh = VdPipResult<String>()
        assertTrue(old.complete("closed"))
        assertFalse(old.complete("attached"))
        assertTrue(fresh.complete("attached"))
        assertEquals("closed", old.await(0, "timeout", "interrupted"))
        assertEquals("attached", fresh.await(0, "timeout", "interrupted"))
    }

    @Test fun waiterRestoresInterruptStatus() {
        val result = VdPipResult<String>()
        Thread.currentThread().interrupt()
        try {
            assertEquals("interrupted", result.await(100, "timeout", "interrupted"))
            assertTrue(Thread.currentThread().isInterrupted)
            assertFalse(result.complete("attached"))
        } finally {
            Thread.interrupted()
        }
    }
}
