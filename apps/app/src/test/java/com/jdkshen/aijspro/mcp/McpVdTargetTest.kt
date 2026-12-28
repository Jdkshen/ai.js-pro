package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class McpVdTargetTest {
    private fun live(slot: Int, display: Int, width: Int = 1080, height: Int = 2400) =
        ToolkitIo.json("slot" to slot, "displayId" to display, "ok" to (display > 0),
            "width" to width, "height" to height, "dpi" to 440)

    @Test fun onlyInternalOperationsAcceptSlotAndAllSelectorsAreStrict() {
        for (bad in listOf("1", 0, 4, -1, 2.5, 4294967297L, true)) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTarget.read("vdstart", ToolkitIo.json("slot" to bad))
            }
        }
        for (bad in listOf("3", 0, -1, 0.3, 4294967297L, false)) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to "vdstop", "displayId" to bad))
            }
        }
        for (op in listOf("start", "tap", "vdlist", "vdcompare", "unsupported")) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "slot" to 2))
            }
        }
        for (op in listOf("vdstop", "vdtap", "vdscript", "pip", "vdkey", "vdgrab")) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "display" to 20))
            }
        }
        assertNull(McpVdTarget.read("status", JsonObject()))
        assertEquals(McpVdTarget(null, null), McpVdTarget.read("vdstatus", JsonObject()))
        for (op in listOf("vdmulti", "vdtree", "vdclick")) {
            assertEquals(McpVdTarget(null, 23), McpVdTarget.read(op, ToolkitIo.json("display" to "23")))
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "display" to 0))
            }
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "display" to 23, "displayId" to 24))
            }
        }
    }

    @Test fun tripleBadArgumentsAreRejectedBeforeOpeningWindows() {
        val sizes = JsonArray().apply { add(ToolkitIo.json("slot" to 3, "w" to 720, "h" to 1600, "dpi" to 320)) }
        for (bad in listOf(
            ToolkitIo.json("op" to "vdtriple"),
            ToolkitIo.json("op" to "vdtriple", "mode" to "run"),
            ToolkitIo.json("op" to "vdtriple", "mode" to "run", "path" to "demo.js", "force" to true),
            ToolkitIo.json("op" to "vdtriple", "mode" to "show", "path" to "demo.js"),
            ToolkitIo.json("op" to "vdtriple", "mode" to "show", "slot" to 1),
            ToolkitIo.json("op" to "vdtriple", "mode" to "show", "displayId" to 2),
            ToolkitIo.json("op" to "vdstart", "sizes" to sizes),
            ToolkitIo.json("op" to "vdfloat", "mode" to "tile", "sizes" to sizes, "slot" to 1))) {
            assertThrows(McpToolArgException::class.java) { McpVdTool.call(bad) }
        }
    }

    @Test fun staleAndMismatchedIdsNeverRebindToReplacement() {
        for (op in listOf("vdscripts", "vdscriptstop", "vdscript", "vdfloat")) {
            assertThrows(McpToolArgException::class.java) { McpVdTarget.read(op, JsonObject()) }
            val query = ToolkitIo.json("op" to op, "slot" to 3)
            val target = requireNotNull(McpVdTarget.read(op, query))
            val resolved = target.bind(query, live(3, 146))
            assertEquals(ToolkitIo.json("op" to op, "displayId" to 146), resolved)
            assertFalse(query.has("displayId"))
            assertTrue(query.has("slot"))
            query.addProperty("displayId", 146)
            val exact = requireNotNull(McpVdTarget.read(op, query))
            assertEquals(resolved, exact.bind(query, live(3, 146)))
            for (other in listOf(live(3, -1), live(2, 146), live(3, 147))) {
                assertEquals("VD_DISPLAY_CHANGED", assertThrows(ToolkitException::class.java) {
                    exact.bind(query, other)
                }.code)
            }
        }
    }

    @Test fun comparisonOrdersOnlyActiveScreensAndFitsPortraitLandscapeAndEdgeCases() {
        val list = JsonArray().apply {
            add(live(3, 119, 2400, 1080))
            add(live(2, -1))
            add(live(1, 131))
        }
        val screens = McpVdCompare.screens(ToolkitIo.json("screens" to list))
        assertEquals(listOf(1, 3), screens.map { it.slot })
        assertEquals(listOf(131, 119), screens.map { it.id })
        assertTrue(screens[0].height > screens[0].width)
        assertTrue(screens[1].width > screens[1].height)
        for (screen in screens + listOf(McpVdCompare.Screen(1, 100, 1, 8192, 200),
            McpVdCompare.Screen(2, 234, 8192, 1, 120))) {
            assertTrue(screen.width in 1..472)
            assertTrue(screen.height in 1..1024)
        }
    }

    @Test fun builtinOperationsDeclareOnlySchemaKeysAndRejectUnknownOnes() {
        val schemaProps = McpToolSchema.vdControlSchema().getAsJsonObject("properties").keySet()
        val expected = setOf("vdfps", "vdstatus", "vdstart", "vdstop", "pip", "vdmulti", "vdtree", "vdclick",
            "vdtap", "vdswipe", "vdkey", "vdgrab", "vdshot", "vdfloat", "vdscript", "vdscripts", "vdscriptstop")
        assertEquals(expected, McpVdTarget.allowedKeys.keys)
        for ((op, allowed) in McpVdTarget.allowedKeys) {
            assertTrue("$op must accept op/slot/displayId", allowed.containsAll(setOf("op", "slot", "displayId")))
            assertTrue("$op lists non-schema keys: ${allowed - schemaProps}", schemaProps.containsAll(allowed))
            assertFalse("$op must not accept a misspelled selector", "displayID" in allowed)
            val error = assertThrows(McpToolArgException::class.java) {
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to 1, "displayID" to 146))
            }
            assertTrue(error.message.orEmpty().contains("displayID"))
            assertTrue(error.message.orEmpty().contains(op))
        }
    }

    @Test fun everyDeclaredAllowedKeyIsAcceptedByItsOperation() {
        val values = mapOf(
            "port" to 17801, "slot" to 1, "displayId" to 23, "display" to 23,
            "w" to 720, "h" to 1600, "dpi" to 320, "refreshRate" to 30, "on" to true, "fullscreen" to false,
            "force" to false, "systemPip" to false, "package" to "com.android.settings",
            "component" to "com.android.settings/.Settings", "user" to 0,
            "action" to "android.intent.action.MAIN", "forceStop" to false,
            "showPreview" to false, "text" to "设置", "maxNodes" to 20, "withBounds" to true,
            "x" to 1, "y" to 2, "x1" to 1, "y1" to 2, "x2" to 3, "y2" to 4, "ms" to 200,
            "key" to "back", "outPath" to "shot.jpg", "includeFrame" to true,
            "mode" to "show", "path" to "demo.js", "runId" to "run-1",
        )
        for ((op, allowed) in McpVdTarget.allowedKeys) {
            val args = JsonObject()
            for (key in allowed) {
                val value = if (key == "op") op else values.getValue(key)
                when (value) {
                    is Boolean -> args.addProperty(key, value)
                    is Number -> args.addProperty(key, value)
                    else -> args.addProperty(key, value.toString())
                }
            }
            val target = requireNotNull(McpVdTarget.read(op, args))
            assertEquals("$op slot", 1, target.slot)
            assertEquals("$op displayId", 23, target.displayId)
        }
    }

    @Test fun rejectsInvalidRatesBeforeCreatingAScreen() {
        for (bad in listOf(0, 15, "30", 30.5, 60, false)) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to "vdstart", "slot" to 2, "refreshRate" to bad))
            }
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "pip", "refreshRate" to 30))
        }
    }

    @Test fun misspelledDisplayIdNeverFallsBackToSlotOneOrReachesVdHost() {
        // The old read() treated displayID as "no target": vdstop then stopped slot 1.
        // read() must throw before call() enters the host-facing lifecycle block.
        for (op in McpVdTarget.allowedKeys.keys) {
            val error = assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "displayID" to 146))
            }
            assertTrue("$op: ${error.message}", error.message.orEmpty().contains("displayID"))
            assertThrows(McpToolArgException::class.java) {
                McpVdTool.call(ToolkitIo.json("op" to op, "displayid" to 146))
            }
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to " VDSTOP ", "displayID" to 146))
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "vdtree", "slot" to 1, "maxNode" to 80))
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "vdmulti", "displayID" to 146, "package" to "com.android.settings"))
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "vdswipe", "slot" to 1, "x1" to 1, "y1" to 2,
                "x2" to 3, "y2" to 4, "duration" to 100))
        }
    }

    @Test fun legacyDisplaySelectorIsAllowedOnlyForItsThreeOperations() {
        for (op in listOf("vdmulti", "vdtree", "vdclick")) {
            assertEquals(McpVdTarget(null, 23), McpVdTarget.read(op, ToolkitIo.json("display" to "23")))
        }
        for (op in McpVdTarget.allowedKeys.keys - setOf("vdmulti", "vdtree", "vdclick")) {
            val error = assertThrows(McpToolArgException::class.java) {
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to 1, "display" to 23))
            }
            assertTrue("$op: ${error.message}", error.message.orEmpty().contains("display"))
        }
    }

    @Test fun schemaPortStaysACommonFieldOnlyWhereHandlersToleratedIt() {
        for (op in listOf("vdstatus", "vdstart", "vdstop", "pip", "vdmulti", "vdtree", "vdclick",
            "vdtap", "vdswipe", "vdkey", "vdgrab", "vdshot")) {
            assertNotNull("$op", McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to 1, "port" to 17802)))
        }
        for (op in listOf("vdfloat", "vdscript", "vdscripts", "vdscriptstop")) {
            assertThrows(McpToolArgException::class.java) {
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to 1, "port" to 17801))
            }
        }
    }

    @Test fun optionalSelectorsSentAsNullOrBlankAreTreatedAsNotProvided() {
        for (op in McpVdTarget.allowedKeys.keys - McpVdTarget.explicitTarget) {
            for (key in listOf("slot", "displayId")) {
                for (absent in listOf(null, "", "  ")) {
                    assertEquals("$op $key=$absent", McpVdTarget(null, null),
                        McpVdTarget.read(op, ToolkitIo.json("op" to op, key to absent)))
                }
            }
        }
        for (op in McpVdTarget.explicitTarget) {
            assertEquals(op, McpVdTarget(null, 9),
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to null, "displayId" to 9)))
            assertEquals(op, McpVdTarget(2, null),
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to 2, "displayId" to null)))
            assertThrows(McpToolArgException::class.java) {
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "slot" to null))
            }
        }
        for (op in listOf("vdmulti", "vdtree", "vdclick")) {
            assertEquals(op, McpVdTarget(null, null),
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "display" to null)))
            assertEquals(op, McpVdTarget(null, 9),
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "displayId" to 9, "display" to null)))
            assertEquals(op, McpVdTarget(null, 9),
                McpVdTarget.read(op, ToolkitIo.json("op" to op, "display" to "9", "displayId" to null)))
        }
        // A null value does not open the allowed-key whitelist to a misspelled or disallowed key.
        assertThrows(McpToolArgException::class.java) {
            McpVdTarget.read("vdstatus", ToolkitIo.json("op" to "vdstatus", "displayID" to null))
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTarget.read("vdstatus", ToolkitIo.json("op" to "vdstatus", "display" to null))
        }
        val input = ToolkitIo.json("op" to "vdstatus", "slot" to null, "displayId" to null, "display" to null)
        assertEquals(setOf("op"), withoutAbsentVdSelectors(input).keySet())
        assertEquals(setOf("op", "slot", "displayId", "display"), input.keySet())
    }

    @Test fun appTargetDoesNotReportAConflictWithANullLegacyDisplay() {
        val settings = "com.android.settings"
        assertEquals(9 to false, McpVdTool.appTarget(ToolkitIo.json(
            "displayId" to 9, "display" to null, "package" to settings)))
        assertEquals(9 to false, McpVdTool.appTarget(ToolkitIo.json(
            "displayId" to 9, "display" to " ", "package" to settings)))
        assertEquals(23 to false, McpVdTool.appTarget(ToolkitIo.json(
            "displayId" to null, "display" to 23, "package" to settings)))
        assertEquals(0 to false, McpVdTool.appTarget(ToolkitIo.json(
            "displayId" to null, "display" to null, "package" to settings)))
        assertEquals(9 to true, McpVdTool.appTarget(ToolkitIo.json(
            "displayId" to 9, "display" to null, "showPreview" to true, "package" to settings)))
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.appTarget(ToolkitIo.json("displayId" to 9, "display" to 23, "package" to settings))
        }
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.appTarget(ToolkitIo.json("displayId" to 0, "display" to null, "package" to settings))
        }
    }
}
