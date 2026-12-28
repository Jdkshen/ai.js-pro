package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class McpFileTransferGuideTest {
    @Test fun availableWithCallableSchemaOnBothProfiles() {
        val guide = "file_transfer_guide"
        assertTrue(McpFileTransferGuide.HINT.contains(guide))
        for (profile in McpDiscoveryProfile.values()) {
            val tools = listOf(guide, "file_upload", "file_download", "file_resume").map { name ->
                ToolkitIo.json("name" to name, "description" to McpFileTransferGuide.HINT,
                    "inputSchema" to if (name == guide) McpToolSchema.fileTransferGuideSchema() else JsonObject())
            }
            val listing = ToolkitIo.json("tools" to tools)
            McpToolDefinitions.applyListing(listing, ToolkitIo.json("category" to "toolkit", "tier" to "core"), profile)
            val listed = listing.getAsJsonArray("tools").map { it.asJsonObject }
            assertEquals(listOf(1824, 1823, 1823, 1823), listed.map { it["sinceBuild"].asInt })
            val schema = listed.first().getAsJsonObject("inputSchema")
            assertFalse(schema["additionalProperties"].asBoolean)
            val platform = schema.getAsJsonObject("properties").getAsJsonObject("platform")
            assertEquals("generic", platform["default"].asString)
            assertEquals(listOf("generic", "powershell", "posix"), platform.getAsJsonArray("enum").map { it.asString })
        }
    }

    @Test fun localCurlTemplatesAndFinishStepsSurviveCompactTextMode() {
        for (platform in listOf("generic", "powershell", "posix")) {
            val args = if (platform == "generic") JsonObject() else ToolkitIo.json("platform" to platform)
            val data = McpFileTransferGuide.read(args)
            val frame = McpCompactResponses.frame(McpToolResultShapes.success(data))
            val text = frame.getAsJsonArray("content")[0].asJsonObject["text"].asString
            assertEquals("text-only $platform client", data.toString(), text)
            assertEquals(platform, data["platform"].asString)
            assertTrue(data["url"].asString.contains("同源 streamUrl"))
            assertTrue(data["url"].asString.contains("streamPath"))
            assertTrue(data["url"].asString.contains("/mcp/core"))
            val command = if (platform == "powershell") "curl.exe" else "curl"
            val prefix = "$command -q --globoff -fSs --noproxy '*'"
            val upload = data.getAsJsonObject("upload")
            assertEquals("$prefix -H 'Expect:' -T \"\$FILE\" \"\$URL\"", upload["put"].asString)
            assertTrue(upload["resume"].asString.contains("-C "))
            assertTrue(upload["resume"].asString.contains("offset=size"))
            val download = data.getAsJsonObject("download")
            assertEquals("$prefix -C - -o \"\$FILE\" \"\$URL\"", download["get"].asString)
            assertTrue(download["start"].asString.contains("<transferId>.part"))
            assertTrue(download["verify"].asString.contains("sha256"))
            assertTrue(data["finish"].asString.contains("file_resume({transferId,action:'finish'})"))
            assertTrue(data["finish"].asString.contains("cancel"))
        }
    }

    @Test fun rejectsNonPlatformArgumentsAndUnrecognizedValues() {
        for (args in listOf(ToolkitIo.json("path" to "local"), ToolkitIo.json("command" to "anything"),
            ToolkitIo.json("platform" to null), ToolkitIo.json("platform" to false), ToolkitIo.json("platform" to "unknown"))) {
            assertThrows(IllegalArgumentException::class.java) { McpFileTransferGuide.read(args) }
        }
    }

    @Test fun textStatusContainsResumptionFieldsEvenWithLongDevicePaths() {
        val id = "a".repeat(64)
        val fields = ToolkitIo.json("transferId" to id, "direction" to "upload", "state" to "active",
            "complete" to false, "size" to 40L, "sha256" to "b".repeat(64), "offset" to 32L,
            "streamPath" to "/mcp/transfer/$id/content", "streamUrl" to "http://localhost:8383/mcp/transfer/$id/content")
        val data = fields.deepCopy().apply { addProperty("path", "x".repeat(2000)) }
        val result = McpToolResultShapes.success(data, McpFileTransferGuide.statusText(data))
        val frame = McpCompactResponses.frame(result)
        assertEquals(fields.toString(), frame.getAsJsonArray("content")[0].asJsonObject["text"].asString)
        assertEquals(data, frame.getAsJsonObject("structuredContent")["data"])
    }
}
