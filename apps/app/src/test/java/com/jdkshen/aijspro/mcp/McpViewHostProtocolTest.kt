package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test

class McpViewHostProtocolTest {
    @Test fun uncertainOutcomeIsReadFromTheBridgeAndTheNestedServiceResponse() {
        assertTrue(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("ok" to false, "unknownOutcome" to true)))
        val nested = ToolkitIo.json("data" to ToolkitIo.json("unknownOutcome" to true))
        assertTrue(McpViewHostProtocol.hasUnknownOutcome(nested))
        assertFalse(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("unknownOutcome" to false)))
        assertFalse(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("data" to "unknownOutcome")))
    }

    @Test fun stateDoesNotInventSessionAndEachRequestHasIndependentIdentity() {
        val first = McpViewHostProtocol.parse(ToolkitIo.json())
        val second = McpViewHostProtocol.parse(ToolkitIo.json())
        assertEquals("state", first.action)
        assertNull(first.sessionId)
        assertFalse(first.body.has("sessionId"))
        assertNotEquals(first.body.get("requestId"), second.body.get("requestId"))
    }

    @Test fun mutationRequiresSessionAndTargetSelectionCannotUseAnActivityName() {
        for (action in McpViewHostProtocol.actions - setOf("state", "start"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to action)) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "host", "sessionId" to "own-session", "name" to "ScriptExecuteActivity")) }
        val host = McpViewHostProtocol.parse(ToolkitIo.json("action" to "host", "sessionId" to "own-session", "targetId" to "123:1:own-session"))
        assertEquals("123:1:own-session", host.body.getAsJsonObject("params").get("targetId").asString)
    }

    @Test fun resizeUsesPhysicalPixelsAndKeepsZeroAutomaticHeight() {
        val r = McpViewHostProtocol.parse(ToolkitIo.json("action" to "resize", "sessionId" to "s", "widthPx" to 720, "heightPx" to 0))
        assertEquals(720, r.body.getAsJsonObject("params").get("widthPx").asInt)
        assertEquals(0, r.body.getAsJsonObject("params").get("heightPx").asInt)
        for (width in listOf<Any>(0, -1, 16385, 1.5, "720", true))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "resize", "sessionId" to "s", "widthPx" to width)) }
    }

    @Test fun coordinatesOrTextAreExplicitAndIncompletePointsFail() {
        val base = ToolkitIo.json("action" to "tap", "sessionId" to "s", "targetId" to "t")
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("x", 1) }) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("text", "OK"); addProperty("x", 1); addProperty("y", 2) }) }
        assertEquals("OK", McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("text", "OK") }).body.getAsJsonObject("params").get("text").asString)
    }

    @Test fun setTextAllowsEmptyValueButRejectsOversizedPayloadAndStringIndexes() {
        val base = ToolkitIo.json("action" to "setText", "sessionId" to "s", "targetId" to "t", "value" to "")
        assertEquals("", McpViewHostProtocol.parse(base).body.getAsJsonObject("params").get("value").asString)
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("index", "0") }) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("value", "x".repeat(65537)) }) }
    }

    @Test fun privatePrototypeCommandsCannotBeInvokedThroughThePublicContract() {
        for (action in listOf("launch", "kill", "hostWindow", "startActivity", "banwake", "vhTestZoom"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to action)) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "state", "requestId" to "forged")) }
    }

    @Test fun fitAndTimeoutTypesMatchTheAdvertisedSchema() {
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "fit", "sessionId" to "s", "mode" to "stretch", "uni" to "true")) }
        for (timeout in listOf<Any>(0, 31, 1.5, "15"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("timeoutSeconds" to timeout)) }
        val schema = McpViewHostProtocol.schema()
        assertFalse(schema.get("additionalProperties").asBoolean)
        assertEquals("integer", schema.getAsJsonObject("properties").getAsJsonObject("widthPx").get("type").asString)
        assertEquals("overlay", McpToolCategories.categoryFor("viewhost_control").id)
        assertEquals("viewhost_control", McpToolCatalog.canonicalName("viewhostControl"))
    }
}
