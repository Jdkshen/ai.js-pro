package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpUiDiscoveryTest {
    private fun metadata(scanned: Int, extraMatch: Boolean = false, scanLimit: Boolean = false,
                         unreadable: Int = 0): JsonObject =
        JsonObject().also { McpUiFindPage(emptyList(), scanned, extraMatch, scanLimit, unreadable).addMetadata(it) }

    @Test
    fun completedScanDistinguishesExactlyTheLimitFromAnExtraMatch() {
        val complete = metadata(scanned = 80)
        assertEquals(80, complete.get("scannedNodeCount").asInt)
        assertFalse(complete.get("truncated").asBoolean)
        assertFalse(complete.get("hasMore").asBoolean)
        assertFalse(complete.has("truncationReason"))

        val limited = metadata(scanned = 81, extraMatch = true, scanLimit = true)
        assertTrue(limited.get("truncated").asBoolean)
        assertTrue(limited.get("hasMore").asBoolean)
        assertEquals("limit", limited.get("truncationReason").asString)
    }

    @Test
    fun hittingScanCapOrAReadErrorLeavesAdditionalMatchesUnknown() {
        val capped = metadata(scanned = 5000, scanLimit = true)
        assertTrue(capped.get("truncated").asBoolean)
        assertTrue(capped.get("hasMore").isJsonNull)
        assertEquals("maxScanNodes", capped.get("truncationReason").asString)

        val incomplete = metadata(scanned = 40, unreadable = 2)
        assertTrue(incomplete.get("truncated").asBoolean)
        assertTrue(incomplete.get("hasMore").isJsonNull)
        assertEquals(2, incomplete.get("unreadableNodeCount").asInt)
        assertEquals("nodeReadError", incomplete.get("truncationReason").asString)
    }

    @Test
    fun windowsOnlyRejectsNonBooleanValuesBeforeAccessibilityLookup() {
        for (value in listOf(null, "true", 1)) {
            val args = JsonObject().apply {
                when (value) {
                    is String -> addProperty("windowsOnly", value)
                    is Int -> addProperty("windowsOnly", value)
                    else -> add("windowsOnly", null)
                }
            }
            val response = McpAutomationTransport.local("get_ui_layout", args)
            assertTrue(response.get("isError").asBoolean)
            assertEquals("INVALID_TOOL_ARGS", response.getAsJsonObject("structuredContent").get("code").asString)
        }
    }
}
