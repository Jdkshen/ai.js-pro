package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Exercise the actual planner without an Android context, running app, Shizuku or MCP server. */
class McpVdTripleTest {
    @Before fun resetLaunchGate() { McpVdScriptGate.reset() }
    private fun size(slot: Int) = ToolkitIo.json("slot" to slot, "w" to 720, "h" to 1600, "dpi" to 320)
    private fun show(vararg sizes: JsonObject) = ToolkitIo.json(
        "op" to "vdtriple", "mode" to "show", "sizes" to sizes.toList())
    private fun run() = ToolkitIo.json("op" to "vdtriple", "mode" to "run", "path" to "项目/主界面.js")
    private fun invalid(args: JsonObject) {
        assertThrows(args.toString(), IllegalArgumentException::class.java) { McpVdTriple.parse(args) }
    }

    @Test fun validSizesArePerSlotAndOmittedSlotsStayAutomatic() {
        val plan = McpVdTriple.parse(show(size(3), size(1)))
        assertEquals("show", plan.mode)
        assertNull(plan.path)
        assertEquals(setOf(1, 3), plan.sizes.keys)
        assertEquals("720x1600@320", plan.sizes.getValue(3).toString())
        val script = McpVdTriple.parse(run())
        assertEquals("run", script.mode)
        assertEquals("项目/主界面.js", script.path)
        assertTrue(script.sizes.isEmpty())
    }

    @Test fun badSizesFailBeforeAnyScreenIsOpened() {
        invalid(show(size(2), size(2)))
        invalid(show(size(0)))
        invalid(show(size(4)))
        invalid(show(size(1), size(2), size(3), size(1)))
        for (key in listOf("slot", "w", "h", "dpi")) {
            invalid(show(size(1).apply { remove(key) }))
            invalid(show(size(1).apply { addProperty(key, 1.5) }))
            invalid(show(size(1).apply { addProperty(key, 0) }))
        }
        invalid(show(size(1).apply { addProperty("w", 8193) }))
        invalid(show(size(1).apply { addProperty("h", 8193) }))
        invalid(show(size(1).apply { addProperty("dpi", 1601) }))
        invalid(show(size(1).apply { addProperty("w", 4096); addProperty("h", 4097) }))
        invalid(show(size(1).apply { addProperty("force", true) }))
        invalid(show().apply { addProperty("sizes", "invalid") })
    }

    @Test fun onlyRunAcceptsAndRequiresANonBlankStringPath() {
        invalid(show().apply { remove("mode") })
        invalid(run().apply { remove("path") })
        invalid(run().apply { addProperty("path", "  ") })
        invalid(run().apply { addProperty("path", 42) })
        invalid(run().apply { addProperty("path", "bad\u0000path") })
        invalid(run().apply { addProperty("mode", "show") })
        invalid(run().apply { addProperty("mode", "restart") })
        invalid(run().apply { addProperty("slot", 1) })
    }

    // A recreated slot gets a new ID. Never let stale IDs or slot numbers masquerade as displays.
    @Test fun duplicateInventoryRowsAreRejectedBeforeAnyMutation() {
        val result = McpVdTriple.execute(McpVdTriple.parse(show()), null, {
            assertEquals("vdlist", it["op"].asString)
            ToolkitIo.json("ok" to true, "screens" to listOf(1, 2, 3, 2).map { slot ->
                ToolkitIo.json("slot" to slot, "displayId" to -1, "active" to false)
            })
        }, { error("Unexpected lookup") }, { error("Unexpected execution") })
        assertEquals("VD_INVALID_STATE", result["code"].asString)
    }

    private class Host(vararg initial: Int) {
        private val ids = initial.toMutableList()
        private val rows = mutableMapOf<Int, JsonObject>()
        val starts = mutableListOf<Int>()
        var canLimitRefresh = true
        val rates = mutableMapOf<Int, Int>()
        val geometry = mutableMapOf<Int, List<Int?>>()
        val tiles = mutableListOf<Int>()
        val launches = mutableListOf<Int>()
        var occupied = -1
        var wrongTileId = -1
        var failTile = -1
        var failLaunch = -1
        var onLaunch: ((Int) -> Unit)? = null

        private fun screen(slot: Int, args: JsonObject = JsonObject()): JsonObject {
            val id = ids[slot - 1]
            return ToolkitIo.json("slot" to slot, "displayId" to id, "ok" to (id > 0), "active" to (id > 0),
                "width" to if (id > 0) args["w"]?.asInt ?: 1080 else -1,
                "height" to if (id > 0) args["h"]?.asInt ?: 2400 else -1,
                "dpi" to if (id > 0) args["dpi"]?.asInt ?: 440 else -1)
        }

        private fun call(args: JsonObject): JsonObject {
            val op = args["op"].asString
            if (op == "vdlist") return ToolkitIo.json("ok" to true, "refreshRateSupported" to canLimitRefresh,
                "screens" to (1..3).map { rows[it] ?: screen(it) })
            val slot = args["slot"]?.asInt ?: (ids.indexOf(args["displayId"].asInt) + 1)
            assertTrue(args.toString(), slot in 1..3)
            val id = ids[slot - 1]
            return when (op) {
                "vdstart" -> {
                    assertEquals("Do not recreate a live display", -1, id)
                    starts.add(slot)
                    geometry[slot] = listOf("w", "h", "dpi").map { args[it]?.asInt }
                    ids[slot - 1] = slot + 100
                    screen(slot, args).apply {
                        args["refreshRate"]?.asInt?.let {
                            rates[slot] = it
                            addProperty("requestedRefreshRate", it)
                            addProperty("refreshRate", it - .02)
                        }
                        rows[slot] = this
                    }
                }
                "vdstatus" -> {
                    if (args.has("displayId")) assertEquals(id, args["displayId"].asInt)
                    rows[slot] ?: screen(slot)
                }
                "vdfloat" -> {
                    assertEquals("tile", args["mode"].asString)
                    assertTrue(id > 0)
                    assertEquals(id, args["displayId"].asInt)
                    tiles.add(id)
                    if (id == failTile) return failed("VD_FLOAT_BUSY")
                    ToolkitIo.json("ok" to true, "slot" to slot, "displayId" to if (wrongTileId == id) 404 else id,
                        "previewOnly" to true, "collapsed" to false, "tiled" to true)
                }
                else -> throw AssertionError("Unexpected or destructive call: $args")
            }
        }

        private fun failed(code: String) = ToolkitIo.json("ok" to false, "code" to code, "error" to code)

        fun execute(args: JsonObject, expected: List<Int>? = null) =
            McpVdTriple.execute(McpVdTriple.parse(args), expected, ::call, { it == occupied }) { id ->
                assertTrue(id in tiles)
                launches.add(id)
                onLaunch?.invoke(id)
                if (id == failLaunch) failed("VD_SCRIPT_FAILED")
                else ToolkitIo.json("ok" to true, "displayId" to id, "status" to "ATTACHED", "runId" to "run-$id")
            }
    }

    @Test fun showTilesExistingAndNewScreensWithoutRunningScripts() {
        val host = Host(33, -1, -1)
        val result = host.execute(show(size(2)), listOf(33, -1, -1))
        assertTrue(result.toString(), result["ok"].asBoolean)
        assertEquals(3, result["count"].asInt)
        assertEquals(3, result.getAsJsonArray("screens").size())
        assertEquals(listOf(2, 3), host.starts.sorted())
        assertEquals(listOf(720, 1600, 320), host.geometry[2])
        assertEquals(listOf(null, null, null), host.geometry[3])
        assertEquals(listOf(33, 102, 103), host.tiles.sorted())
        assertTrue(host.launches.isEmpty())
    }

    @Test fun gameProfileIsIndependentOfGeometryAndRetainsTheReportedRate() {
        val host = Host(-1, -1, -1)
        val args = show(ToolkitIo.json("slot" to 1, "refreshRate" to 30),
            size(2).apply { addProperty("refreshRate", 30) })
        val result = host.execute(args)
        assertTrue(result.toString(), result["ok"].asBoolean)
        assertEquals(mapOf(1 to 30, 2 to 30), host.rates)
        assertEquals(listOf(null, null, null), host.geometry[1])
        assertEquals(listOf(720, 1600, 320), host.geometry[2])
        val rows = result.getAsJsonArray("screens")
        assertEquals(29.98, rows.first().asJsonObject["refreshRate"].asDouble, 0.001)
        assertTrue(host.execute(args)["ok"].asBoolean)
        assertEquals(3, host.starts.size)
    }

    @Test fun gameProfilePreflightRejectsConflictsAndNeverSilentlyFallsBack() {
        val game = ToolkitIo.json("slot" to 3, "refreshRate" to 30)
        invalid(show(game, size(3)))
        invalid(show(game.deepCopy().apply { addProperty("h", 1600) }))
        invalid(show(game.deepCopy().apply { addProperty("refreshRate", 30.1) }))
        invalid(show(game.deepCopy().apply { addProperty("refreshRate", "30") }))
        invalid(show(game.deepCopy().apply { addProperty("refreshRate", 60) }))
        val host = Host(-1, -1, 88)
        assertEquals("VD_EXISTS_REFRESH_RATE_MISMATCH", host.execute(show(game))["code"].asString)
        host.canLimitRefresh = false
        assertEquals("VD_REFRESH_RATE_UNSUPPORTED", host.execute(show(game))["code"].asString)
        assertTrue(host.starts.isEmpty() && host.tiles.isEmpty())
    }

    @Test fun staleThirdScreenOrSizeConflictPreventsEvenFirstScreenCreation() {
        val host = Host(-1, -1, 95)
        val stale = host.execute(run(), listOf(-1, -1, 94))
        assertFalse(stale["ok"].asBoolean)
        assertEquals("VD_DISPLAY_CHANGED", stale["code"].asString)
        val mismatch = host.execute(show(size(3)))
        assertFalse(mismatch["ok"].asBoolean)
        assertEquals("VD_EXISTS_SIZE_MISMATCH", mismatch["code"].asString)
        assertTrue(host.starts.isEmpty() && host.tiles.isEmpty() && host.launches.isEmpty())
    }

    @Test fun runsOncePerLiveDisplayAndNeverRestartsIt() {
        val host = Host(68, 41, 12)
        val result = host.execute(run())
        assertTrue(result.toString(), result["ok"].asBoolean)
        assertEquals(listOf(12, 41, 68), host.launches.sorted())
        assertTrue(host.starts.isEmpty())
    }

    @Test fun busyOrUnavailableScreenIsSkippedWithoutRepeatingAnyScript() {
        for (host in listOf(Host(11, 20, 31).apply { occupied = 20 }, Host(11, 20, 31).apply { failTile = 20 })) {
            val result = host.execute(run())
            assertFalse(result.toString(), result["ok"].asBoolean)
            assertEquals("VD_TRIPLE_PARTIAL", result["code"].asString)
            assertEquals(listOf(11, 31), host.launches.sorted())
            assertTrue(host.starts.isEmpty())
        }
    }

    @Test fun wrongFloatingDisplayReceiptNeverStartsAScriptOnThatScreen() {
        val host = Host(12, 25, 73).apply { wrongTileId = 25 }
        val result = host.execute(run())
        assertFalse(result.toString(), result["ok"].asBoolean)
        assertEquals(2, result["count"].asInt)
        assertEquals(listOf(12, 73), host.launches.sorted())
        val rows = result.getAsJsonArray("screens").map { it.asJsonObject }.associateBy { it["slot"].asInt }
        assertEquals("VD_DISPLAY_CHANGED", rows.getValue(2)["code"].asString)
        assertEquals("run-73", rows.getValue(3)["runId"].asString)
    }

    @Test fun launchFailureDoesNotStopRebuildOrRetryAnyDisplay() {
        val host = Host(54, 24, 89).apply { failLaunch = 24 }
        val result = host.execute(run())
        assertFalse(result.toString(), result["ok"].asBoolean)
        assertEquals("VD_TRIPLE_PARTIAL", result["code"].asString)
        assertEquals(2, result["count"].asInt)
        assertEquals(listOf(24, 54, 89), host.launches.sorted())
        val failure = result.getAsJsonArray("screens").map { it.asJsonObject }.single { !it["ok"].asBoolean }
        assertEquals(24, failure["displayId"].asInt)
        assertEquals("VD_SCRIPT_FAILED", failure["code"].asString)
        assertTrue(host.starts.isEmpty())
    }

    @Test fun runReservesTheScreenBeforeLaunchSoAConcurrentVdscriptGetsBusy() {
        val host = Host(11, 20, 31)
        val outcomes = mutableListOf<String>()
        host.onLaunch = { id ->
            val competitor = Thread {
                try {
                    McpVdScriptGate.launch(id, { ToolkitIo.json("ok" to true, "displayId" to id) }, {
                        outcomes.add("SUBMITTED-$id")
                        ToolkitIo.json("unexpected" to true)
                    })
                    outcomes.add("ADMITTED-$id")
                } catch (e: ToolkitException) { outcomes.add(e.code) }
            }
            competitor.start()
            competitor.join(5000)
            assertFalse("competitor did not finish", competitor.isAlive)
        }
        val result = host.execute(run())
        assertTrue(result.toString(), result["ok"].asBoolean)
        assertEquals(listOf("VD_SCRIPT_BUSY", "VD_SCRIPT_BUSY", "VD_SCRIPT_BUSY"), outcomes)
        assertEquals(listOf(11, 20, 31), host.launches)
        for (id in listOf(11, 20, 31)) assertFalse(McpVdScriptGate.busy(id))
    }

    @Test fun anAdmittedVdscriptIsBusyForTripleRunEvenBeforeItsTaskIsListed() {
        val (ticket, _) = McpVdScriptGate.launch(20, { ToolkitIo.json("ok" to true, "displayId" to 20) }, {
            ToolkitIo.json("executionId" to "mcp-local-1", "runId" to "host-1", "status" to "QUEUED")
        })
        val host = Host(11, 20, 31)
        val result = host.execute(run())
        assertFalse(result.toString(), result["ok"].asBoolean)
        assertEquals("VD_TRIPLE_PARTIAL", result["code"].asString)
        assertEquals(listOf(11, 31), host.launches.sorted())
        assertFalse(host.tiles.contains(20))
        val row = result.getAsJsonArray("screens").map { it.asJsonObject }.single { it["slot"].asInt == 2 }
        assertEquals("VD_SCRIPT_BUSY", row["code"].asString)
        McpVdScriptGate.release(ticket)
        val again = Host(11, 20, 31).execute(run())
        assertTrue(again.toString(), again["ok"].asBoolean)
    }
}
