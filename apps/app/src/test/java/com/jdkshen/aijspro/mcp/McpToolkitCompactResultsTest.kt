package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolkitCompactResultsTest {
    @Test fun defaultsOnlyAffectSupportedToolsAndDoNotReplaceExplicitArguments() {
        val args = ToolkitIo.json("offset" to 123)
        for (name in listOf("apk_job_result", "apk_read_text", "file_read_text")) {
            val compact = McpToolkitCompactResults.arguments(name, args)
            assertEquals(8192, compact.get("maxChars").asInt)
            assertEquals(123, compact.get("offset").asInt)
        }
        assertFalse(args.has("maxChars"))
        assertSame(args, McpToolkitCompactResults.arguments("apk_read_bytes", args))
        val explicit = ToolkitIo.json("maxChars" to 30000)
        assertSame(explicit, McpToolkitCompactResults.arguments("apk_job_result", explicit))
        val nullValue = ToolkitIo.json("maxChars" to null)
        assertSame(nullValue, McpToolkitCompactResults.arguments("apk_job_result", nullValue))
        assertEquals(8192, McpToolkitCompactResults.arguments("file_read_text", nullValue).get("maxChars").asInt)
    }

    @Test fun apkTextContinuesByCodePointAndIncludesTheBodyOnlyOnce() {
        val firstText = "a".repeat(8191) + "\uD83D\uDE00"
        val source = firstText + "tail"
        val name = "apk_read_text"
        val firstArgs = McpToolkitCompactResults.arguments(name, JsonObject())
        val firstPage = ToolkitIo.ok(ToolkitTextWindow.read(source, firstArgs))
        val compact = McpToolkitCompactResults.deduplicate(name, firstPage).getAsJsonObject("data")
        assertEquals(firstText, compact.get("text").asString)
        assertTrue(compact.get("hasMore").asBoolean)
        val next = compact.get("nextOffset").asInt
        assertEquals(8192, next)
        val window = compact.getAsJsonObject("textWindow")
        assertEquals(next, window.get("nextOffset").asInt)
        assertFalse(window.has("text"))

        val nextArgs = McpToolkitCompactResults.arguments(name, ToolkitIo.json("offset" to next))
        val last = ToolkitTextWindow.read(source, nextArgs)
        assertEquals("tail", last.get("text").asString)
        assertFalse(last.get("hasMore").asBoolean)
    }

    @Test fun jobResultRetainsCanonicalBodyOffsetsAndDefault() {
        val payload = ToolkitIo.ok(ToolkitIo.json(
            "jobId" to "job-test", "content" to "paged body", "text" to "paged body",
            "hasMore" to true, "nextOffset" to 10, "rawNextOffset" to 15,
            "defaultMaxChars" to 1048576, "suggestedExportPath" to "result.txt",
        ))
        val compact = McpToolkitCompactResults.deduplicate("apk_job_result", payload)
        val data = compact.getAsJsonObject("data")
        assertEquals("paged body", data.get("content").asString)
        assertFalse(data.has("text"))
        assertTrue(data.get("hasMore").asBoolean)
        assertEquals(10, data.get("nextOffset").asInt)
        assertEquals(15, data.get("rawNextOffset").asInt)
        assertEquals(8192, data.get("defaultMaxChars").asInt)
        assertEquals("result.txt", data.get("suggestedExportPath").asString)
    }

    @Test fun separateTextErrorDataAndNonTextToolsArePreserved() {
        val data = ToolkitIo.json("content" to "original", "text" to "a different field")
        val separateText = ToolkitIo.ok(data)
        assertEquals(separateText.deepCopy(), McpToolkitCompactResults.deduplicate("apk_job_result", separateText))

        val failure = ToolkitIo.fail("invalidArg", "bad input", ToolkitIo.json("content" to "detail", "text" to "detail"))
        assertEquals(failure.deepCopy(), McpToolkitCompactResults.deduplicate("apk_job_result", failure))

        val bytes = ToolkitIo.ok(ToolkitIo.json("content" to "YWJj", "text" to "YWJj"))
        assertEquals(bytes.deepCopy(), McpToolkitCompactResults.deduplicate("apk_read_bytes", bytes))
    }
}
