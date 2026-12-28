package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test
import com.google.gson.JsonObject

class McpVdPipOptionsTest {
    @Test fun scopedAppLaunchRejectsConflictingScreensAndGlobalStop() {
        fun request() = ToolkitIo.json("op" to "vdmulti", "package" to "test.app", "displayId" to 34, "showPreview" to true)
        assertEquals(34 to true, McpVdTool.appTarget(request()))
        assertEquals(34 to false, McpVdTool.appTarget(ToolkitIo.json("display" to "34")))
        for (bad in listOf(request().apply { addProperty("display", 35) }, request().apply { remove("displayId") },
                request().apply { addProperty("displayId", 0) }, request().apply { addProperty("forceStop", true) },
                request().apply { addProperty("showPreview", 1) })) {
            assertThrows(McpToolArgException::class.java) { McpVdTool.appTarget(bad) }
        }
    }

    @Test fun threeOverlaysCoexistButSystemPreviewCannotDisplaceOtherDisplays() {
        val ids = listOf(10, 22, 35)
        for (id in ids) {
            assertNull(McpVdTool.previewConflict(id, false, null, ids))
            assertNull(McpVdTool.previewConflict(id, true, null, listOf(id)))
            val busy = checkNotNull(McpVdTool.previewConflict(id, true, null, ids))
            assertEquals("VD_PREVIEW_IN_USE", busy["code"].asString)
            assertTrue(busy["previewDisplayId"].asInt in ids - id)
        }
        // Reject before creating a screen, and protect a system PiP owned by a different display.
        assertNotNull(McpVdTool.previewConflict(-1, true, null, ids))
        assertNull(McpVdTool.previewConflict(-1, false, null, ids))
        for (system in listOf(false, true)) {
            assertEquals(22, McpVdTool.previewConflict(10, system, 22, emptyList())?.get("previewDisplayId")?.asInt)
        }
    }

    @Test fun floatCommandsRequireAnExplicitScreenAndKnownMode() {
        val args = JsonObject().apply { addProperty("op", "vdfloat") }
        args.addProperty("mode", "small")
        assertThrows(McpToolArgException::class.java) { McpVdTool.floatRequest(args) }
        args.addProperty("displayId", 0)
        assertThrows(McpToolArgException::class.java) { McpVdTool.floatRequest(args) }
        args.addProperty("displayId", 55)
        assertEquals(55 to "small", McpVdTool.floatRequest(args))
        val schema = McpToolSchema.vdControlSchema()
        val modes = schema["allOf"].asJsonArray.map { it.asJsonObject }.single {
            it["if"].asJsonObject["properties"].asJsonObject["op"].asJsonObject["const"].asString == "vdfloat"
        }["then"].asJsonObject["properties"].asJsonObject["mode"].asJsonObject["enum"].asJsonArray.map { it.asString }
        assertTrue("tile" in modes)
        assertFalse("run" in modes)
        for (mode in modes) {
            args.addProperty("mode", mode)
            assertEquals(55 to mode, McpVdTool.floatRequest(args))
        }
        args.addProperty("mode", "stop")
        assertThrows(McpToolArgException::class.java) { McpVdTool.floatRequest(args) }
        args.addProperty("mode", "hide")
        args.addProperty("force", true)
        assertThrows(McpToolArgException::class.java) { McpVdTool.floatRequest(args) }
    }

    @Test fun excludeNewSecondaryTasksOnlyAndPreserveCommandQuoting() {
        val component = "sample/.Main"
        assertEquals("am start --user 0 -n 'sample/.Main'",
            McpVdTool.multiStartCommand(0, null, "", component))
        assertEquals("am start --user 0 --display 0 -a 'android.intent.action.MAIN' -n 'sample/.Main'",
            McpVdTool.multiStartCommand(0, 0, "android.intent.action.MAIN", component))
        assertEquals("am start --user 999 --display 23 --activity-exclude-from-recents --activity-multiple-task -n 'sample/.Main'",
            McpVdTool.multiStartCommand(999, 23, "", component))
        assertEquals("am start --user 0 --display 7 --activity-exclude-from-recents --activity-multiple-task -a 'it'\\''s' -n 'sample/.Main'",
            McpVdTool.multiStartCommand(0, 7, "it's", component))
    }

    @Test fun fitOwnedScreenOnBothFirstLaunchAndReuseWithoutResizingTheMainWindow() {
        val component = "sample/.Main"
        val prefix = "am start --user 0 --display 4 --activity-exclude-from-recents --windowingMode 1 -W"
        assertEquals("$prefix --activity-multiple-task -n 'sample/.Main'",
            McpVdTool.multiStartCommand(0, 4, "", component, fitScreen = true))
        assertEquals("$prefix --task 35 -n 'sample/.Main'",
            McpVdTool.multiStartCommand(0, 4, "", component, 35, fitScreen = true))
        for (display in listOf(null, 0)) {
            assertFalse(McpVdTool.multiStartCommand(0, display, "", component, fitScreen = true)
                .contains("--windowingMode"))
        }
    }

    @Test fun noAnimationIsLimitedToNewMainLaunchesOnOurOwnSecondaryDisplay() {
        val action = "android.intent.action.MAIN"
        val component = "sample/.Main"
        val cmd = McpVdTool.multiStartCommand(0, 4, action, component, fitScreen = true)
        assertEquals("am start --user 0 --display 4 --activity-exclude-from-recents --windowingMode 1 -W " +
            "--activity-no-animation --activity-multiple-task -a '$action' -n 'sample/.Main'", cmd)
        for (other in listOf(
            McpVdTool.multiStartCommand(0, null, action, component, fitScreen = true),
            McpVdTool.multiStartCommand(0, 0, action, component, fitScreen = true),
            McpVdTool.multiStartCommand(0, 4, action, component),
            McpVdTool.multiStartCommand(0, 4, action, component, 35, fitScreen = true),
            McpVdTool.multiStartCommand(0, 4, "android.intent.action.VIEW", component, fitScreen = true),
        )) assertFalse(other.contains("--activity-no-animation"))
    }

    @Test fun actualVisiblePlacementDistinguishesPermissionFallbackAndConcurrentMainTask() {
        val dump = """
            RootTask id=11 bounds=[] displayId=0 userId=0
              taskId=11: foo/foo.Entry bounds=[] userId=0 visible=true topActivity=ComponentInfo{android/Permission}
            RootTask id=20 bounds=[] displayId=19 userId=0
              taskId=20: foo/foo.Entry bounds=[] userId=0 visible=false
              taskId=21: foo/foo.Entry bounds=[] userId=999 visible=true
              taskId=22: myfoo/myfoo.Entry bounds=[] userId=0 visible=true
        """.trimIndent()
        fun find(stack: String) = VdLaunchTasks.placement(stack, "foo/.Entry", 0, 19)
        assertEquals(VdLaunchTasks.Placement(11, 0), find(dump))
        assertNull(find(dump.substringAfter("topActivity")))
        assertEquals(VdLaunchTasks.Placement(20, 19), find(dump.replace("visible=false", "visible=true")))
        assertEquals(VdLaunchTasks.Placement(24, 19), find(dump +
            "\n  taskId=24: entry/entry.Main bounds=[] userId=0 visible=true topActivity=ComponentInfo{foo/foo.Detail}"))
    }

    @Test fun reuseOnlyMatchingComponentsOnTheSameDisplayAndProfile() {
        val dump = """
            launchMode=LAUNCH_SINGLE_TASK flags=0x10200
            RootTask id=24 bounds=[0,0][720,1591] displayId=0 userId=0
              taskId=24: foo/foo.Main bounds=[] userId=0 visible=true
            RootTask id=28 bounds=[] displayId=19 userId=999
              taskId=28: foo/foo.Main bounds=[] userId=999 visible=true
            RootTask id=30 bounds=[] displayId=19 userId=0
              taskId=30: foo/foo.MainExtra bounds=[] userId=0 visible=true
        """.trimIndent()
        assertTrue(VdLaunchTasks.plan(dump, "foo/.Main", 0, 19).conflict)
        assertFalse(VdLaunchTasks.plan(dump.replace("SINGLE_TASK", "MULTIPLE"), "foo/.Main", 0, 19).conflict)
        assertEquals(28, VdLaunchTasks.plan(dump, "foo/.Main", 999, 19).reuse)
        assertNull(VdLaunchTasks.plan("unknown format", "foo/.Main", 0, 19).reuse)
        assertTrue(VdLaunchTasks.plan("launchMode=LAUNCH_SINGLE_INSTANCE", "foo/.Main", 0, 19).unavailable)
        assertFalse(VdLaunchTasks.plan(dump, "foo/.Main", 999, 19).unavailable)
        assertEquals("am start --user 999 --display 19 --activity-exclude-from-recents --task 28 -n 'foo/.Main'",
            McpVdTool.multiStartCommand(999, 19, "", "foo/.Main", 28))
    }

    @Test fun defaultsAndFullscreenHaveTheSameMeaningAsActivityExtras() {
        val defaults=McpVdPipOptions.parse(ToolkitIo.json())
        assertTrue(defaults.on);assertTrue(defaults.enterPip)
        assertEquals(0, defaults.width)
        assertEquals(0, defaults.height)
        assertEquals(0, defaults.dpi)
        val changed = McpVdPipOptions.parse(ToolkitIo.json("w" to 600, "force" to true))
        assertTrue(changed.force)
        assertEquals(600, changed.width)
        assertEquals(0, changed.height)
        assertEquals(0, changed.dpi)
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
        for (key in listOf("w", "h", "dpi", "user")) assertFalse(vd.getAsJsonObject(key).has("default"))
        assertEquals("boolean", vd.getAsJsonObject("force").get("type").asString)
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
