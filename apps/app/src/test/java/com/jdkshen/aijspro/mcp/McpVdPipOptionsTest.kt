package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test

class McpVdPipOptionsTest {
    @Test fun defaultsAndFullscreenHaveTheSameMeaningAsActivityExtras() {
        val defaults=McpVdPipOptions.parse(ToolkitIo.json())
        assertTrue(defaults.on);assertTrue(defaults.enterPip)
        assertEquals(1200,defaults.width);assertEquals(2652,defaults.height);assertEquals(520,defaults.dpi)
        val full=McpVdPipOptions.parse(ToolkitIo.json("w" to 540,"h" to 1200,"dpi" to 320,"fullscreen" to true))
        assertFalse(full.enterPip);assertEquals(540,full.width);assertEquals(1200,full.height)
        assertFalse(McpVdPipOptions.parse(ToolkitIo.json("on" to false)).on)
        assertFalse(McpVdPipOptions.parse(ToolkitIo.json("on" to "false")).on)
    }

    @Test fun invalidSizesAndFlagsFailBeforeAnyActivityOrDisplayIsCreated() {
        for(args in listOf(ToolkitIo.json("w" to 0),ToolkitIo.json("h" to -1),
            ToolkitIo.json("w" to 8192,"h" to 8192),ToolkitIo.json("w" to 1.5),
            ToolkitIo.json("dpi" to 1601),ToolkitIo.json("on" to "not-false"),ToolkitIo.json("fullscreen" to 1)))
            assertThrows(IllegalArgumentException::class.java){McpVdPipOptions.parse(args)}
    }

    @Test fun publicPipAndGestureSchemasDeclareActualTypesAndBounds() {
        val vd=McpToolSchema.vdControlSchema().getAsJsonObject("properties")
        assertEquals("boolean",vd.getAsJsonObject("on").get("type").asString)
        assertEquals("boolean",vd.getAsJsonObject("fullscreen").get("type").asString)
        for(key in listOf("w","h","dpi"))assertEquals("integer",vd.getAsJsonObject(key).get("type").asString)
        assertEquals(McpVdPipOptions.DEFAULT_WIDTH,vd.getAsJsonObject("w").get("default").asInt)
        assertEquals(McpVdPipOptions.MAX_SIDE,vd.getAsJsonObject("w").get("maximum").asInt)
        for (key in listOf("user", "display", "ms", "port")) {
            assertEquals("integer", vd.getAsJsonObject(key).get("type").asString)
        }
        assertEquals("boolean", vd.getAsJsonObject("forceStop").get("type").asString)
        val probe=McpToolSchema.gestureProbeSchema().getAsJsonObject("properties")
        for(key in listOf("count","timeoutSeconds","intervalMs"))assertEquals("integer",probe.getAsJsonObject(key).get("type").asString)
        for(key in listOf("reset","withCallback"))assertEquals("boolean",probe.getAsJsonObject(key).get("type").asString)
    }

    @Test fun malformedInputIsRejectedBeforeSendingToTheDisplay() {
        val invalid = listOf(
            ToolkitIo.json("op" to "vdtap", "x" to 1.5, "y" to 4),
            ToolkitIo.json("op" to "vdtap", "x" to 4294967296L, "y" to 4),
            ToolkitIo.json("op" to "status", "port" to 0),
            ToolkitIo.json("op" to "status", "port" to 65536),
            ToolkitIo.json("op" to "vdgrab", "includeFrame" to 1),
            ToolkitIo.json("op" to "vdshot", "includeFrame" to "maybe"),
            ToolkitIo.json("op" to "vdmulti", "package" to "test.app", "user" to 999.5),
            ToolkitIo.json("op" to "vdmulti", "package" to "test.app", "display" to -1),
            ToolkitIo.json("op" to "vdmulti", "package" to "test.app", "forceStop" to "maybe")
        )
        for (args in invalid) assertThrows(McpToolArgException::class.java) { McpVdTool.call(args) }
    }

    @Test fun jpegSavePreservesSpecificErrorsAndRequiresAnActualFileResult() {
        val lost = McpVdTool.savedJpegResult(ToolkitIo.json("ok" to false, "error" to "VD_FRAME_SURFACE_LOST"), "VD_SAVE_FAILED")
        assertEquals("VD_FRAME_SURFACE_LOST", lost.get("error").asString)
        assertTrue(McpVdTool.isFailure(lost))
        assertTrue(McpVdTool.isFailure(ToolkitIo.json("httpStatus" to 503)))
        for (raw in listOf("OK", "OK nope /tmp/f.jpg", "OK 0 /tmp/f.jpg", "OK 3")) {
            val result = McpVdTool.savedJpegResult(ToolkitIo.json("ok" to true, "result" to raw), "VD_SAVE_FAILED")
            assertEquals("VD_SAVE_FAILED", result.get("error").asString)
            assertTrue(McpVdTool.isFailure(result))
        }
        val saved = McpVdTool.savedJpegResult(ToolkitIo.json("ok" to true, "result" to "OK 5 /tmp/my frame.jpg"), "VD_SAVE_FAILED")
        assertFalse(McpVdTool.isFailure(saved))
        assertEquals(5, saved.get("bytes").asInt)
        assertEquals("/tmp/my frame.jpg", saved.get("path").asString)
        assertFalse(saved.has("frame"))
    }

    @Test fun jpegSavePreservesFrameMetadataWithoutChangingItsPath() {
        val frame = ToolkitIo.json("frameId" to "epoch:7", "displayId" to 15, "cached" to true)
        val response = ToolkitIo.json("ok" to true, "result" to "OK 5 /tmp/my frame.jpg")
        response.add("frame", frame)
        val saved = McpVdTool.savedJpegResult(response, "VD_SAVE_FAILED")
        assertEquals("/tmp/my frame.jpg", saved.get("path").asString)
        assertEquals(frame, saved.getAsJsonObject("frame"))

        response.addProperty("ok", false)
        response.addProperty("error", "VD_FRAME_SOURCE_CHANGED")
        val failed = McpVdTool.savedJpegResult(response, "VD_SAVE_FAILED")
        assertTrue(McpVdTool.isFailure(failed))
        assertFalse(failed.has("frame"))
    }

    @Test fun advertisedVdAliasUsesTheSameInputSchemaAndHandler() {
        assertEquals("vd_control",McpToolCatalog.canonicalName("vd"))
        val source=java.io.File("src/main/java/com/jdkshen/aijspro/mcp/McpTools.kt").readText()
        assertTrue(source.contains("McpToolSchema.vdControlSchema()"))
        val backend=java.io.File("src/main/java/com/jdkshen/aijspro/mcp/McpVdTool.kt").readText()
        assertTrue(backend.contains("EXTRA_ENTER_PIP, options.enterPip"))
        assertFalse(backend.contains("vdStr(\"fullscreen\", \"false\") != \"true\""))
    }
}
