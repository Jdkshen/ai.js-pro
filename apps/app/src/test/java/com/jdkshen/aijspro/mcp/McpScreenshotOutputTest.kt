package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream

class McpScreenshotOutputTest {
    @Test fun explicitRepresentationsNeverDuplicateEncodedBytes() {
        for (name in listOf("image", "dataUri", "file")) {
            val plan = McpScreenshotOutput.select(JsonPrimitive(name), legacyDataUri = true,
                hasSavePath = name == "file", hasSaveFormat = false, compact = false)
            val payload = if (name == "file") null else "aW1hZ2UtcGF5bG9hZA=="
            val metadata = JsonObject().apply {
                if (name == "file") addProperty("path", "/test/capture.jpg")
            }
            val result = McpScreenshotOutput.response(plan, metadata, null, "image/jpeg", payload)
            val content = result.getAsJsonArray("content")
            assertEquals(name, metadata.get("output").asString)
            assertEquals(if (name == "image") 2 else 1, content.size())
            if (name == "image") assertEquals(payload, content[0].asJsonObject.get("data").asString)
            if (name == "dataUri") assertEquals("data:image/jpeg;base64,$payload", metadata.get("dataUri").asString)
            else assertFalse(metadata.has("dataUri"))
            if (name == "file") assertEquals("/test/capture.jpg", metadata.get("path").asString)
            assertEquals(if (payload == null) 0 else 1, occurrences(result.toString(), "aW1hZ2UtcGF5bG9hZA=="))
        }
    }

    @Test fun coreUsesExactlyOneRepresentationAndFullPreservesLegacyImageAndDataUri() {
        val plainCore = McpScreenshotOutput.select(null, false, false, false, compact = true)
        val uriCore = McpScreenshotOutput.select(null, true, false, false, compact = true)
        val fileCore = McpScreenshotOutput.select(null, true, true, true, compact = true)
        assertEquals("image", plainCore.name)
        assertEquals("dataUri", uriCore.name)
        assertEquals("file", fileCore.name)
        assertFalse(fileCore.inline)

        val full = McpScreenshotOutput.select(null, true, true, true, compact = false)
        val metadata = JsonObject().apply { addProperty("path", "/test/legacy.jpg") }
        val result = McpScreenshotOutput.response(full, metadata, null, "image/jpeg", "aW1hZ2UtcGF5bG9hZA==")
        assertEquals(2, occurrences(result.toString(), "aW1hZ2UtcGF5bG9hZA=="))
        assertTrue(result.getAsJsonArray("content")[1].asJsonObject.get("text").asString.length < 100)
        assertFalse(metadata.has("output"))
    }

    @Test fun returnedFormatDescribesTheActualPayloadAndRawStaysOnDisk() {
        val file = McpScreenshotOutput.select(JsonPrimitive("file"), false, true, true, compact = true)
        val dual = McpScreenshotOutput.select(null, true, true, true, compact = false)
        assertEquals("png", file.responseFormat("jpg", true, "png"))
        assertEquals("raw", file.responseFormat("jpg", false, "raw"))
        assertEquals("jpg", dual.responseFormat("jpeg", true, "png"))
        assertEquals("png", dual.responseFormat("jpg", false, "png"))
        assertEquals("jpg", dual.responseFormat("jpg", false, "raw"))
    }

    @Test fun invalidModesAndFileArgumentsAreRejectedBeforeCapture() {
        for (bad in listOf(JsonPrimitive(1), JsonPrimitive(""), JsonPrimitive("invalid"),
            JsonPrimitive("file"))) {
            assertThrows(McpToolArgException::class.java) {
                McpScreenshotOutput.select(bad, false, false, false, compact = false)
            }
        }
        for (mode in listOf("image", "dataUri")) {
            assertThrows(McpToolArgException::class.java) {
                McpScreenshotOutput.select(JsonPrimitive(mode), false, true, false, compact = true)
            }
            assertThrows(McpToolArgException::class.java) {
                McpScreenshotOutput.select(JsonPrimitive(mode), false, false, true, compact = true)
            }
        }
    }

    @Test fun oversizedOutputNeverReachesTheDestination() {
        val discarded = object : OutputStream() {
            var received = 0
            override fun write(value: Int) { received++ }
            override fun write(bytes: ByteArray, offset: Int, length: Int) { received += length }
        }
        val sink = McpScreenshotOutput.LimitedStream(discarded)
        val buffer = ByteArray(1024)
        repeat(16 * 1024) { sink.write(buffer) }
        assertThrows(McpToolArgException::class.java) { sink.write(0) }
        assertEquals(16 * 1024 * 1024, discarded.received)
        assertEquals(discarded.received, sink.size)
    }

    private fun occurrences(text: String, needle: String) = text.windowed(needle.length).count { it == needle }
}
