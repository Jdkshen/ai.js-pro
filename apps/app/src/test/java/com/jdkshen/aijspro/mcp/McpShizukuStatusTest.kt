package com.jdkshen.aijspro.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpShizukuStatusTest {
    @Test fun dormantShellIsNotPresentedAsConnected() {
        val state = McpShizukuStatus.internalSnapshot(JSONObject()
            .put("selected", true).put("backendOnDemand", true).put("idleTimeoutMs", 30_000L)
            .put("available", false).put("permissionGranted", false)
            .put("backendUid", JSONObject.NULL).put("pid", JSONObject.NULL)
            .put("connectionDetails", "private"))
        assertEquals("internal-adb", state["provider"].asString)
        assertTrue(state["backendOnDemand"].asBoolean)
        assertEquals(30_000L, state["idleTimeoutMs"].asLong)
        assertFalse(state["available"].asBoolean)
        assertFalse(state["permissionGranted"].asBoolean)
        assertTrue(state["backendUid"].isJsonNull)
        assertTrue(state["pid"].isJsonNull)
        assertFalse(state.has("connectionDetails"))
    }

    @Test fun connectionAndReconnectChoiceAreIndependent() {
        val state = McpShizukuStatus.internalSnapshot(JSONObject()
            .put("available", true).put("backendUid", 2000).put("backendOnDemand", false))
        assertTrue(state["available"].asBoolean)
        assertEquals(2000, state["backendUid"].asInt)
        assertFalse(state["backendOnDemand"].asBoolean)
    }
}
