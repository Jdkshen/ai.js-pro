package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpCompactResponsesTest {
    @Test
    fun coreDefaultsPreserveExplicitArgumentsAndMatchDiscovery() {
        val args = ToolkitIo.json("id" to "api-71", "maxChars" to 16000)
        val compact = McpCompactResponses.arguments("read_api_doc", args)
        assertEquals(16000, compact.get("maxChars").asInt)
        assertFalse(compact.get("includeExamples").asBoolean)
        assertFalse(args.has("includeExamples"))
        val schema = McpToolSchema.readApiDocSchema()
        McpCompactResponses.describeSchema("read_api_doc", schema)
        assertEquals(4000, schema.getAsJsonObject("properties").getAsJsonObject("maxChars").get("default").asInt)
    }

    @Test
    fun coreLayoutAndTerminalLimitsPreserveOverrides() {
        val tree = McpCompactResponses.arguments("get_ui_layout", JsonObject())
        assertEquals(80, tree.get("maxNodes").asInt)
        assertEquals(24576, tree.get("maxBytes").asInt)
        val schema = McpToolSchema.uiLayoutSchema()
        McpCompactResponses.describeSchema("get_ui_layout", schema)
        val fields = schema.getAsJsonObject("properties")
        assertEquals(tree.get("maxNodes"), fields.getAsJsonObject("maxNodes").get("default"))
        assertEquals(tree.get("maxBytes"), fields.getAsJsonObject("maxBytes").get("default"))

        val larger = McpCompactResponses.arguments("get_ui_layout", ToolkitIo.json("maxNodes" to 300, "maxBytes" to 65536))
        assertEquals(300, larger.get("maxNodes").asInt)
        assertEquals(65536, larger.get("maxBytes").asInt)
        assertEquals(8192, McpCompactResponses.arguments("terminal_read", JsonObject()).get("maxChars").asInt)
        assertEquals(16384, McpCompactResponses.arguments("terminal_read", ToolkitIo.json("maxChars" to 16384)).get("maxChars").asInt)
    }

    @Test fun testReceiptSurvivesLargeLogCompactionWithoutClaimingSuccess() {
        val cleanup = ToolkitIo.json("state" to "RETAINED", "reason" to "未确认")
        val body = ToolkitIo.json("executionId" to "mcp-10", "status" to "FAILED",
            "testCleanup" to cleanup, "logs" to listOf("x".repeat(2048)))
        val result = ToolkitIo.json("structuredContent" to body, "content" to listOf(
            ToolkitIo.json("type" to "text", "text" to body.toString())))
        McpCompactResponses.frame(result)
        val brief = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        assertTrue("RETAINED" in brief && "FAILED" in brief && "mcp-10" in brief)
        assertFalse("调用成功" in brief || "logs" in brief)
        assertEquals(body, result["structuredContent"])
    }

    @Test
    fun compactResponseKeepsOnlyOneCopyOfLongBody() {
        val text = "日志📄".repeat(600)
        val textResult = McpToolResultShapes.textResult("text", text)
        McpCompactResponses.frame(textResult)
        assertEquals(text, textResult.getAsJsonObject("structuredContent").getAsJsonObject("data").get("text").asString)
        assertFalse(textResult.getAsJsonArray("content")[0].asJsonObject.get("text").asString.contains(text))

        val body = ToolkitIo.json("items" to listOf(text), "nextAfterId" to 5)
        val legacyText = body.toString()
        val result = JsonObject().apply {
            add("structuredContent", McpToolResultShapes.flatWithDataMirror(body))
            add("content", JsonArray().apply { add(ToolkitIo.json("type" to "text", "text" to legacyText)) })
        }
        McpCompactResponses.frame(result)
        val structured = result.getAsJsonObject("structuredContent")
        assertFalse(structured.has("items"))
        assertEquals(5, structured.getAsJsonObject("data").get("nextAfterId").asInt)
        assertEquals(text, structured.getAsJsonObject("data").getAsJsonArray("items")[0].asString)
    }

    @Test
    fun verifiedTerminalMirrorKeepsOneEnvelopeAcrossTextThreshold() {
        val emptyPage = ToolkitIo.json("jobId" to "terminal-1", "nextOffset" to 2048, "output" to "")
        val emptyPageChars = emptyPage.toString().length
        for (textLength in listOf(1023, 1024, 1025)) {
            val page = emptyPage.deepCopy().apply { addProperty("output", "x".repeat(textLength - emptyPageChars)) }
            val oldText = page.toString()
            assertEquals(textLength, oldText.length)
            val result = JsonObject().apply {
                add("structuredContent", McpToolResultShapes.flatWithDataMirror(page.deepCopy()))
                add("content", JsonArray().apply { add(ToolkitIo.json("type" to "text", "text" to oldText)) })
            }

            McpCompactResponses.frame(result)

            val structured = result.getAsJsonObject("structuredContent")
            assertEquals(ToolkitIo.ok(page), structured)
            val newText = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
            if (textLength < 1024) assertEquals(oldText, newText) else assertTrue(newText.length < oldText.length)
        }
    }

    @Test
    fun compactResponseDoesNotNormalizeAMirrorThatIsMissingFields() {
        val structured = ToolkitIo.json("jobId" to "terminal-1", "nextOffset" to 75,
            "data" to ToolkitIo.json("jobId" to "terminal-1"))
        val result = JsonObject().apply {
            add("structuredContent", structured.deepCopy())
            add("content", JsonArray().apply { add(ToolkitIo.json("type" to "text", "text" to structured.toString())) })
        }

        McpCompactResponses.frame(result)

        assertEquals(structured, result.getAsJsonObject("structuredContent"))
    }

    @Test
    fun logPageContinuesAfterAUnicodeSafeOversizedRow() {
        val rows = listOf(
            ToolkitIo.json("id" to 7, "content" to "a"),
            ToolkitIo.json("id" to 8, "content" to "abc📄more"),
            ToolkitIo.json("id" to 9, "content" to "ok"),
        )
        val first = McpLogPage(rows, -1, 30, 4)
        assertEquals(7, first.oldestId)
        assertEquals(7, first.nextAfterId)
        assertTrue(first.hasMore)
        val second = McpLogPage(rows, first.nextAfterId, 30, 4)
        assertEquals(8, second.nextAfterId)
        assertEquals("abc", second.items[0].get("content").asString)
        assertEquals(1, second.truncatedRows)
        assertTrue(second.hasMore)
        val third = McpLogPage(rows, second.nextAfterId, 30, 4)
        assertEquals(9, third.nextAfterId)
        assertEquals(0, third.truncatedRows)
        assertFalse(third.hasMore)
        assertEquals("abc📄more", rows[1].get("content").asString)
    }
}
