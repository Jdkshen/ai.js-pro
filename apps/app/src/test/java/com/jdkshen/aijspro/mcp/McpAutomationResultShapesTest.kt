package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class McpAutomationResultShapesTest {
    @Test fun reportAndStressBusinessFieldsAreInsideData() {
        for (action in listOf("report", "stress")) {
            val raw = ToolkitIo.json(
                "ok" to true, "action" to action,
                "table" to ToolkitIo.json("supported" to false),
                "counters" to ToolkitIo.json("dispatched" to 5),
                "nextActions" to JsonArray().apply { add("read report") },
            )
            val before = raw.deepCopy()
            val result = McpAutomationResultShapes.gestureProbe(raw)
            val structured = result.getAsJsonObject("structuredContent")
            assertFalse(result.has("action"))
            assertFalse(structured.has("action"))
            assertTrue(structured.get("ok").asBoolean)
            assertEquals(action, structured.getAsJsonObject("data").get("action").asString)
            assertEquals(before, structured.get("data"))
            assertEquals(before.toString(), result.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
            assertEquals("text", result.getAsJsonArray("content")[0].asJsonObject.get("type").asString)
            assertEquals("read report", structured.getAsJsonArray("nextActions")[0].asString)
            assertEquals("Framing must not mutate the probe payload", before, raw)
            assertFalse(result.has("isError"))
        }
    }

    @Test fun invalidActionAndUnavailableServiceAreStandardToolFailures() {
        for (code in listOf("INVALID_ARGUMENT", "SERVICE_UNAVAILABLE")) {
            val raw = ToolkitIo.json("ok" to false, "error" to ToolkitIo.json(
                "code" to code, "message" to "probe failure", "argument" to "action"))
            val result = McpAutomationResultShapes.gestureProbe(raw)
            val structured = result.getAsJsonObject("structuredContent")
            assertTrue(result.get("isError").asBoolean)
            assertEquals(code, result.get("errorCode").asString)
            assertEquals("action", result.get("argument").asString)
            assertFalse(structured.get("ok").asBoolean)
            assertEquals(code, structured.get("reasonCode").asString)
            assertEquals(code, structured.get("errorCode").asString)
            assertEquals("probe failure", structured.get("message").asString)
            assertEquals("probe failure", structured.get("error").asString)
            assertEquals(raw, structured.get("data"))
            assertEquals(raw.toString(), result.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
        }
    }

    @Test fun existingMcpResultsAreReturnedWithoutAnotherEnvelope() {
        for (failed in listOf(false, true)) {
            val result = JsonObject().apply {
                add("content", JsonArray().apply { add(ToolkitIo.json("type" to "image", "data" to "png", "mimeType" to "image/png")) })
                add("structuredContent", ToolkitIo.json("ok" to !failed, "data" to ToolkitIo.json("action" to "report")))
                if (failed) addProperty("isError", true)
            }
            assertSame(result, McpAutomationResultShapes.gestureProbe(result))
        }
    }

    @Test fun businessEnvelopeGetsContentWithoutDataNestingAndWrappingIsIdempotent() {
        val data = ToolkitIo.json("action" to "report")
        val envelope = ToolkitIo.ok(data)
        val result = McpAutomationResultShapes.gestureProbe(envelope)
        assertEquals(envelope, result.get("structuredContent"))
        assertEquals(data, result.getAsJsonObject("structuredContent").get("data"))
        assertSame(result, McpAutomationResultShapes.gestureProbe(result))
    }

    @Test fun transportFramesTheProbeAtTheSharedLocalAndIpcBoundary() {
        val provider = File("src/main/java/com/jdkshen/aijspro/mcp/McpAutomationProvider.kt").readText()
        assertTrue(provider.contains("return McpAutomationResultShapes.gestureProbe(McpDeviceTools.gestureProbe("))
        assertTrue(provider.contains("if (ScriptProcessIdentity.suffix(context) == \":script\") return local(name, args, compact)"))
        assertTrue(provider.contains("McpAutomationTransport.local(method,"))
        assertTrue(provider.contains("putBoolean(\"compact\", compact)"))
        assertTrue(provider.contains("compact = extras?.getBoolean(\"compact\") == true"))
    }
}
