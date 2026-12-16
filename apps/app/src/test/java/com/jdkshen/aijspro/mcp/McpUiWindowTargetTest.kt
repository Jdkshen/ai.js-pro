package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpUiWindowTargetTest {
    private fun json(source: String): JsonObject = JsonParser().parse(source).asJsonObject

    private fun rejects(code: String, action: () -> Unit) {
        try {
            action()
            fail("Expected $code")
        } catch (error: McpUiWindowException) {
            assertEquals(code, error.code)
        }
    }

    @Test
    fun targetFieldsAreOptionalAndOnlyAcceptedAtTheTopLevel() {
        assertNull(McpUiWindowTarget.parse(json("""{"selector":{"text":"Run"}}""")))
        assertEquals(McpUiWindowTarget(12, 8, "com.example.app"),
            McpUiWindowTarget.parse(json("""{"windowId":12,"displayId":8,"packageName":"com.example.app"}""")))
        for (source in listOf("""{"displayId":8}""", """{"packageName":"com.example.app"}""",
            """{"windowId":"12"}""", """{"windowId":-1}""", """{"windowId":12.5}""",
            """{"windowId":2147483648}""", """{"windowId":12,"displayId":null}""",
            """{"windowId":12,"packageName":" "}""", """{"selector":{"windowId":12,"text":"Run"}}""",
            """{"windowId":12,"selector":{"displayId":8,"text":"Run"}}""")) {
            rejects("INVALID_WINDOW_TARGET") { McpUiWindowTarget.parse(json(source)) }
        }
    }

    @Test
    fun explicitSelectionChecksActualWindowDisplayAndPackage() {
        val windows = listOf(McpUiWindowAddress(12, 0), McpUiWindowAddress(12, 8), McpUiWindowAddress(20, 8))
        val target = McpUiWindowTarget(12, 8, "com.example.app")
        assertEquals(1, target.indexIn(windows))
        assertTrue(target.matchesNode(12, "com.example.app"))
        assertFalse(target.matchesNode(20, "com.example.app"))
        assertFalse(target.matchesNode(12, "com.other.app"))
        rejects("WINDOW_TARGET_MISMATCH") { target.requireRoot(12, "com.other.app") }
        rejects("WINDOW_TARGET_MISMATCH") { target.requireRoot(20, "com.example.app") }
        rejects("WINDOW_TARGET_MISMATCH") { target.copy(displayId = 6).indexIn(windows) }
        rejects("WINDOW_NOT_FOUND") { target.copy(windowId = 45).indexIn(windows) }
        rejects("WINDOW_TARGET_AMBIGUOUS") { target.copy(displayId = null).indexIn(windows) }
    }

    @Test
    fun transportRejectsUnsafeTargetsBeforeDispatch() {
        fun code(tool: String, arguments: String): String {
            val response = McpAutomationTransport.local(tool, json(arguments))
            assertTrue(response.get("isError").asBoolean)
            val data = response.getAsJsonObject("structuredContent")
            assertFalse(data.get("success").asBoolean)
            return data.get("code").asString
        }

        assertEquals("WINDOW_TARGET_UNSUPPORTED", code("ui_click", """{"windowId":12,"x":80,"y":40}"""))
        assertEquals("WINDOW_TARGET_UNSUPPORTED", code("ui_long_click", """{"windowId":12,"x":80,"y":40}"""))
        assertEquals("WINDOW_TARGET_UNSUPPORTED", code("ui_scroll", """{"windowId":12,"direction":"up"}"""))
        assertEquals("WINDOW_TARGET_UNSUPPORTED", code("ui_swipe", """{"windowId":12,"x1":1,"y1":1,"x2":2,"y2":2}"""))
        assertEquals("WINDOW_TARGET_UNSUPPORTED", code("ui_global", """{"windowId":12,"action":"back"}"""))
        assertEquals("INVALID_WINDOW_TARGET", code("ui_click", """{"selector":{"windowId":12,"text":"Run"}}"""))
        assertEquals("INVALID_TOOL_ARGS", code("ui_input", """{"windowId":12,"text":null,"resourceId":"field"}"""))
        for (arguments in listOf("""{"selector":{"text":"search"}}""", """{"text":null}""",
            """{"text":false}""", """{"text":3}""", """{"text":{}}""", """{"text":[]}""")) {
            assertEquals("INVALID_TOOL_ARGS", code("ui_input", arguments))
        }
    }

    @Test
    fun explicitEmptyInputIsValidButMissingSelectorsReportUnscopedActionErrors() {
        for ((name, args) in listOf("ui_input" to """{"text":""}""", "ui_click" to "{}")) {
            val response = McpAutomationTransport.local(name, json(args))
            assertTrue(response.get("isError").asBoolean)
            val data = response.getAsJsonObject("structuredContent")
            assertFalse(data.get("success").asBoolean)
            assertTrue(data.get("error").asString.contains("选择器"))
        }
    }

    @Test
    fun onlyNodeToolsAndLayoutPublishExplicitWindowArguments() {
        val supported = listOf(McpToolSchema.uiLayoutSchema(), McpToolSchema.uiFindSchema(),
            McpToolSchema.uiClickSchema(), McpToolSchema.uiLongClickSchema(), McpToolSchema.uiNodeActionSchema(),
            McpToolSchema.uiInputSchema(), McpToolSchema.uiWaitSchema())
        val fields = listOf("windowId", "displayId", "packageName")
        for (schema in supported) {
            val properties = schema.getAsJsonObject("properties")
            assertTrue(fields.all(properties::has))
            properties.getAsJsonObject("selector")?.getAsJsonObject("properties")?.let { nested ->
                assertTrue(fields.none(nested::has))
            }
        }
        for (schema in listOf(McpToolSchema.uiScrollSchema(), McpToolSchema.uiSwipeSchema(), McpToolSchema.uiGlobalSchema())) {
            assertTrue(fields.none(schema.getAsJsonObject("properties")::has))
        }
    }
}
