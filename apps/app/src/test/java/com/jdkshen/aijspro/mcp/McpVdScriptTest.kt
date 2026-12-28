package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class McpVdScriptTest {
    @get:Rule val temp = TemporaryFolder()
    @Before fun resetLaunchGate() { McpVdScriptGate.reset() }
    private fun args(path: String, id: Any? = 41) = ToolkitIo.json("op" to "vdscript", "displayId" to id, "path" to path)
    private fun screen(id: Int = 41) = ToolkitIo.json("ok" to (id > 0), "displayId" to id)
    private fun record() = ToolkitIo.json("executionId" to "mcp-local-9", "runId" to "host-77",
        "status" to "QUEUED", "path" to "sample.js", "engine" to "rhino")

    @Test fun listedInCoreAndNormalWithExplicitScriptDestinationAndOwnWaitSlot() {
        assertTrue("vd_control" in McpToolDefinitions.coreEndpointToolNames)
        val schema = McpToolSchema.vdControlSchema()
        val props = schema.getAsJsonObject("properties")
        assertTrue(props["op"].asJsonObject["description"].asString.contains("vdscript"))
        assertEquals(1, props["displayId"].asJsonObject["minimum"].asInt)
        assertEquals("string", props["path"].asJsonObject["type"].asString)
        assertTrue(props["op"].asJsonObject["description"].asString.contains("vdcompare"))
        assertTrue(props["op"].asJsonObject["description"].asString.contains("vdlist"))
        assertEquals(1, props["slot"].asJsonObject["minimum"].asInt)
        assertEquals(3, props["slot"].asJsonObject["maximum"].asInt)
        assertFalse(props["slot"].asJsonObject.has("default"))
        val rules = schema["allOf"].asJsonArray.map { it.asJsonObject }.associate { rule ->
            rule["if"].asJsonObject["properties"].asJsonObject["op"].asJsonObject["const"].asString to rule["then"].asJsonObject
        }
        val required = rules.filterKeys { it != "vdtriple" }.mapValues { (_, then) ->
            assertEquals(setOf("displayId", "slot"), then["anyOf"].asJsonArray.map {
                it.asJsonObject["required"].asJsonArray.single().asString
            }.toSet())
            then.getAsJsonArray("required")?.map { it.asString }?.toSet().orEmpty()
        }
        val triple = rules.getValue("vdtriple")
        assertEquals("mode", triple.getAsJsonArray("required").single().asString)
        assertEquals("path", triple.getAsJsonObject("then").getAsJsonArray("required").single().asString)
        assertEquals(setOf("op", "mode", "path", "sizes"), triple.getAsJsonObject("properties").keySet())
        assertEquals(setOf("show", "run"), triple.getAsJsonObject("properties").getAsJsonObject("mode")
            .getAsJsonArray("enum").map { it.asString }.toSet())
        assertFalse(triple["additionalProperties"].asBoolean)
        val sizes = props.getAsJsonObject("sizes")
        assertEquals(3, sizes["maxItems"].asInt)
        val item = sizes.getAsJsonObject("items")
        assertEquals("slot", item.getAsJsonArray("required").single().asString)
        val options = item.getAsJsonArray("anyOf").map { it.asJsonObject }
        assertEquals(setOf("w", "h", "dpi"), options.first().getAsJsonArray("required").map { it.asString }.toSet())
        assertEquals("refreshRate", options.last().getAsJsonArray("required").single().asString)
        assertEquals(2, options.last()["maxProperties"].asInt)
        assertEquals(30, props["refreshRate"].asJsonObject["enum"].asJsonArray.single().asInt)
        assertEquals(props["refreshRate"], item["properties"].asJsonObject["refreshRate"])
        assertEquals(setOf("path"), required["vdscript"])
        assertEquals(emptySet<String>(), required["vdscripts"])
        assertEquals(setOf("mode"), required["vdfloat"])
        assertEquals(setOf("runId"), required["vdscriptstop"])
        assertEquals(128, props["runId"].asJsonObject["maxLength"].asInt)
        fun waits(name: String, op: String) = McpRequestWaits.mayBlock(ToolkitIo.json(
            "method" to "tools/call", "params" to ToolkitIo.json("name" to name, "arguments" to ToolkitIo.json("op" to op))))
        assertTrue(waits("vd_control", "vdscript"))
        assertTrue(waits("vd", " VDSCRIPT "))
        assertTrue(waits("vd_control", "vdcompare"))
        assertTrue(waits("vd_control", "vdtriple"))
        assertTrue(waits("vd", " VDTRIPLE "))
        assertFalse(waits("vd_control", "vdstatus"))
        assertFalse(waits("vd", "vdscriptstop"))
        val submitted = args("x.js")
        assertSame(submitted, McpVdTool.call(submitted, runScript = { it }))
        assertThrows(McpToolArgException::class.java) { McpVdTool.call(submitted) }
    }

    private fun task(id: String, display: Int = 41, at: Long = 1L) = JSONObject()
        .put("runId", id).put("displayId", display).put("token", "script:actor-$id")
        .put("kind", "script").put("path", "/scripts/demo/main.js").put("name", "main")
        .put("engine", "Rhino").put("startedAt", at)

    private fun listing() = ToolkitIo.json("op" to "vdscripts", "displayId" to 41)
    private fun stopping(id: Any?) = ToolkitIo.json("op" to "vdscriptstop", "displayId" to 41, "runId" to id)

    @Test fun onlySelectedScreenScriptsIncludingPhoneAndMcpRunsAreVisibleAndStoppable() {
        val source = JSONArray().put(task("phone")).put(task("mcp", at = 10L).put("engine", "Node"))
            .put(task("primary", 0)).put(task("other", 40)).put(task("missing").apply { remove("displayId") })
            .put(task("nonScript").put("kind", "timed")).put(task("local").put("token", "101"))
        val sent = mutableListOf<String>()
        val projected = mutableListOf<Pair<Int, String>>()
        fun call(args: JsonObject) = McpVdScript.tasks(args, {}, { true }, { screen() }, { source },
            { sent.add(it) }, { display, id -> projected.add(display to id) })
        val result = call(listing().apply { addProperty("op", " VDSCRIPTS ") })
        assertTrue(result["ok"].asBoolean)
        assertEquals(2, result["count"].asInt)
        val rows = result["scripts"].asJsonArray.map { it.asJsonObject }
        assertEquals(listOf("mcp", "phone"), rows.map { it["runId"].asString })
        assertEquals("demo", rows.first()["name"].asString)
        assertEquals("Node", rows.first()["engine"].asString)
        assertEquals(10L, rows.first()["startedAt"].asLong)
        assertFalse(result.toString().contains("script:actor"))
        assertFalse(result.toString().contains("/scripts/"))
        for (id in listOf("other", "primary", "missing", "nonScript", "local", "unknown")) {
            val rejected = call(stopping(id))
            assertTrue(McpVdTool.isFailure(rejected))
            assertFalse(rejected["stopRequested"].asBoolean)
            assertFalse(rejected.has("status"))
        }
        for (id in listOf("mcp", "phone")) {
            val accepted = call(stopping(id))
            assertTrue(accepted["stopRequested"].asBoolean)
            assertEquals(id, accepted["runId"].asString)
            assertEquals("STOPPING", accepted["status"].asString)
        }
        assertEquals(listOf("script:actor-mcp", "script:actor-phone"), sent)
        assertEquals(listOf(41 to "mcp", 41 to "phone"), projected)
    }

    @Test fun duplicateIdsUndeliveredAndAlreadyStoppingNeverIssueExtraStops() {
        val sent = mutableListOf<String>()
        val source = JSONArray().put(task("same")).put(task("same")).put(task("rejected"))
            .put(task("pending").put("state", "stopping"))
        fun call(args: JsonObject) = McpVdScript.tasks(args, {}, { true }, { screen() }, { source },
            { sent.add(it); false })
        for (id in listOf("same", "rejected")) {
            assertEquals("VD_SCRIPT_STOP_REJECTED", call(stopping(id))["code"].asString)
        }
        assertTrue(call(stopping("pending"))["stopRequested"].asBoolean)
        assertTrue(call(listing())["scripts"].asJsonArray.any { it.asJsonObject["stopping"].asBoolean })
        assertEquals(listOf("script:actor-rejected"), sent)
    }

    @Test fun displayTaskCommandsRejectMalformedArgumentsBeforeTouchingTheHost() {
        assertFalse(McpVdScript.taskOperation(args("sample.js")))
        val invalid = mutableListOf(
            listing().apply { remove("displayId") }, listing().apply { addProperty("runId", "wrong") },
            stopping("id").apply { remove("runId") }, stopping("id").apply { addProperty("executionId", "other") },
            stopping("id").apply { addProperty("token", "script:actor-1") },
            stopping("id").apply { addProperty("display", 41) })
        for (id in listOf(null, "41", 0, -1, 41.3, 4294967337L, true)) {
            invalid.add(ToolkitIo.json("op" to "vdscripts", "displayId" to id))
        }
        for (id in listOf(null, "", " ", " with-space", "x".repeat(129), 1, true)) invalid.add(stopping(id))
        for (bad in invalid) assertThrows(McpToolArgException::class.java) {
            McpVdScript.tasks(bad, { error("unexpected admission") })
        }
    }

    @Test fun admissionAuthorizationAndExactLiveScreenAreCheckedBeforeReadingTasksOrStopping() {
        for (args in listOf(listing(), stopping("id"))) {
            fun attempt(screen: JsonObject, allowed: Boolean = true, admit: () -> Unit = {}) =
                McpVdScript.tasks(args, admit, { allowed }, { screen }, { error("unexpected source") },
                    { error("unexpected stop") })
            assertEquals("SERVICE_STOPPING", assertThrows(ToolkitException::class.java) {
                attempt(screen()) { throw ToolkitException("SERVICE_STOPPING", "stopping") }
            }.code)
            assertEquals("VD_SHIZUKU_UNAVAILABLE", assertThrows(ToolkitException::class.java) {
                attempt(screen(), false)
            }.code)
            for (id in listOf(0, 42, 41.3, "41", 4294967337L)) {
                assertEquals("VD_DISPLAY_CHANGED", assertThrows(ToolkitException::class.java) {
                    attempt(ToolkitIo.json("ok" to true, "displayId" to id))
                }.code)
            }
        }
    }

    @Test fun restrictsPathAndDisplayAndNeverDefaultsToPrimary() {
        val root = temp.newFolder("scripts")
        val entry = File(root, "first.js").apply { writeText("1") }
        val module = File(root, "module.mjs").apply { writeText("2") }
        val project = File(root, "app").apply { mkdir() }
        File(project, "project.json").writeText("{}")
        for (file in listOf(entry, module, project)) {
            assertEquals(file.canonicalFile to 41, McpVdScript.parse(root, args(file.name)))
        }
        assertEquals(entry.canonicalFile to 41, McpVdScript.parse(root, args(entry.name).apply { addProperty("showPreview", true) }))
        assertThrows(McpToolArgException::class.java) {
            McpVdScript.parse(root, args(entry.name).apply { addProperty("showPreview", "true") })
        }
        val outside = temp.newFile("outside.js")
        for (path in listOf("", "  ", outside.path, "../outside.js", "..\\outside.js", "unknown.js", "app/project.json")) {
            assertThrows(IllegalArgumentException::class.java) { McpVdScript.parse(root, args(path)) }
        }
        for (id in listOf(null, 0, -1, 1.25, "41", true, 4294967337L, 2147483648L)) {
            assertThrows(McpToolArgException::class.java) { McpVdScript.parse(root, args(entry.name, id)) }
        }
        for (bad in listOf(args(entry.name).apply { remove("displayId") }, args(entry.name).apply { remove("path") },
                args(entry.name).apply { addProperty("display", 0) }, args(entry.name).apply { addProperty("source", "1") })) {
            assertThrows(McpToolArgException::class.java) { McpVdScript.parse(root, bad) }
        }
        for (id in listOf(0, -1, 42)) {
            assertThrows(ToolkitException::class.java) { McpVdScript.checkScreen(41, screen(id)) }
        }
        assertThrows(ToolkitException::class.java) { McpVdScript.checkScreen(41, ToolkitIo.json("ok" to false, "displayId" to 41)) }
        // Symlink creation is unavailable on some Windows machines. Always exercise canonical traversal above.
        val link = File(root, "link.js")
        if (runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess) {
            assertThrows(IllegalArgumentException::class.java) { McpVdScript.parse(root, args(link.name)) }
            val main = File(project, "main.js")
            Files.createSymbolicLink(main.toPath(), entry.toPath())
            assertThrows(IllegalArgumentException::class.java) { McpVdScript.ensureContained(project, main) }
        }
    }

    @Test fun engineStartupAndUiAttachmentKeepMcpIdentityAndAreNotScriptSuccess() {
        for (ui in listOf(true, false)) {
            val ack = if (ui) "ATTACHED" else "STARTED"
            val reply = McpVdScript.confirm(record(), 41, ui, { ack }, { screen() }, { "RUNNING" }, { error("unexpected stop") })
            assertTrue(reply["ok"].asBoolean)
            assertEquals(ack, reply["status"].asString)
            assertEquals("RUNNING", reply["executionStatus"].asString)
            assertEquals(41, reply["displayId"].asInt)
            assertEquals("mcp-local-9", reply["executionId"].asString)
            assertEquals("host-77", reply["runId"].asString)
        }
        val done = McpVdScript.confirm(record(), 41, false, { "STARTED" }, { screen() }, { "SUCCEEDED" }, { error("unexpected stop") })
        assertEquals("COMPLETED", done["status"].asString)
    }

    @Test fun onlyOwnExecutionIsStoppedWhenScreenChangesOrUiIsUnconfirmed() {
        val stopped = mutableListOf<String>()
        fun attempt(current: JsonObject, state: String = "RUNNING", await: () -> String) =
            McpVdScript.confirm(record(), 41, true, await, { current }, { state }, { stopped.add(it) })
        val changed = attempt(screen(42)) { "ATTACHED" }
        assertEquals("VD_DISPLAY_CHANGED", changed["code"].asString)
        val timeout = attempt(screen()) { error("timeout") }
        assertEquals("timeout", timeout["error"].asString)
        val premature = attempt(screen()) { "STARTED" }
        val failed = attempt(screen(), "FAILED") { "ATTACHED" }
        for (result in listOf(changed, timeout, premature, failed)) {
            assertTrue(McpVdTool.isFailure(result))
            assertEquals("mcp-local-9", result["executionId"].asString)
            assertFalse(result.has("status"))
        }
        assertEquals(List(4) { "mcp-local-9" }, stopped)
    }

    @Test fun vdstopWaitsForTheScreenCheckAndSubmitCriticalSection() {
        val checked = CountDownLatch(1)
        val releaseSubmit = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val stopFinished = CountDownLatch(1)
        var submitted = false
        var ticket: McpVdScriptGate.Ticket? = null
        val launch = Thread {
            try {
                ticket = McpVdScriptGate.launch(41, { screen() }, {
                    checked.countDown()
                    assertTrue(releaseSubmit.await(5, TimeUnit.SECONDS))
                    submitted = true
                    record()
                }).first
            } catch (_: Exception) { /* asserted below */ }
        }
        launch.start()
        assertTrue(checked.await(5, TimeUnit.SECONDS))
        val stop = Thread {
            stopEntered.countDown()
            McpVdTool.withDisplayLifecycle { McpVdScriptGate.stopped(41) }
            stopFinished.countDown()
        }
        stop.start()
        assertTrue(stopEntered.await(5, TimeUnit.SECONDS))
        assertFalse("vdstop must wait for an in-progress check+submit",
            stopFinished.await(250, TimeUnit.MILLISECONDS))
        releaseSubmit.countDown()
        launch.join(5000)
        stop.join(5000)
        assertTrue(submitted)
        assertTrue(stopFinished.await(5, TimeUnit.SECONDS))
        val captured = checkNotNull(ticket)
        assertFalse("a confirmed stop invalidates the submitted ticket", McpVdScriptGate.live(captured))
        McpVdScriptGate.release(captured)
    }

    @Test fun aStopThatWinsTheLifecycleLockCancelsTheLateLaunchBeforeSubmit() {
        var screenOk = true
        var submitted = false
        var code: String? = null
        val held = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val stopper = Thread {
            McpVdTool.withDisplayLifecycle {
                held.countDown()
                assertTrue(proceed.await(5, TimeUnit.SECONDS))
                screenOk = false
                McpVdScriptGate.stopped(41)
            }
        }
        stopper.start()
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val submitter = Thread {
            try {
                McpVdScriptGate.launch(41, { ToolkitIo.json("ok" to screenOk, "displayId" to 41) }, {
                    submitted = true
                    record()
                })
            } catch (e: ToolkitException) { code = e.code }
        }
        submitter.start()
        proceed.countDown()
        stopper.join(5000)
        submitter.join(5000)
        assertEquals("VD_DISPLAY_CHANGED", code)
        assertFalse(submitted)
    }

    @Test fun aConfirmedStopInvalidatesTheAttachTicketEvenIfTheDisplayIdIsLiveAgain() {
        val (ticket, record) = McpVdScriptGate.launch(41, { screen() }, { record() })
        McpVdScriptGate.stopped(41) // vdstop returned while the attach wait was pending
        val stopped = mutableListOf<String>()
        // The id is live again, so only the generation can tell this is another screen.
        val changed = McpVdScript.confirm(record, 41, true, { "ATTACHED" }, { screen() },
            { "RUNNING" }, { stopped.add(it); true }, ticket)
        assertTrue(McpVdTool.isFailure(changed))
        assertEquals("VD_DISPLAY_CHANGED", changed["code"].asString)
        assertEquals(listOf("mcp-local-9"), stopped)
        McpVdScriptGate.release(ticket)
    }

    @Test fun liveTicketsConfirmAndSerialLaunchesOnTheSameDisplayRemainAllowed() {
        for (launch in 1..2) {
            val (ticket, record) = McpVdScriptGate.launch(41, { screen() }, { record() })
            val reply = McpVdScript.confirm(record, 41, true, { "ATTACHED" }, { screen() },
                { "RUNNING" }, { error("unexpected stop") }, ticket)
            assertTrue(reply.toString(), reply["ok"].asBoolean)
            assertTrue(McpVdScriptGate.busy(41))
            McpVdScriptGate.release(ticket)
            assertFalse(McpVdScriptGate.busy(41))
        }
    }
}
