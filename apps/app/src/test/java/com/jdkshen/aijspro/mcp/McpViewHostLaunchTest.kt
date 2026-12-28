package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class McpViewHostLaunchTest {
    private val request = McpViewHostProtocol.parse(ToolkitIo.json(
        "action" to "launch", "sessionId" to "test", "path" to "dir/ui.js"))
    private val current = ToolkitIo.json("active" to true, "sessionId" to "test", "assetVersion" to "v1")
    private val sent = mutableListOf<JsonObject>()
    private val started = mutableListOf<Pair<String,String>>()
    private val stopped = mutableListOf<String>()
    private val hosted = ToolkitIo.json("ok" to true, "data" to ToolkitIo.json(
        "sessionId" to "test", "applied" to true,
        "result" to ToolkitIo.json("targetId" to "8:3:test", "hosted" to true)))
    private fun runLaunch(state: JsonObject = ToolkitIo.json("ok" to true, "data" to current),
                          budget: () -> Long = { 15000L },
                          host: () -> JsonObject = { hosted }) =
        McpViewHostLaunch.run(request, "v1", budget, { body, _ ->
            sent.add(body)
            if (sent.size == 1) state else host()
        }, { path, ticket ->
            started.add(path to ticket)
            ToolkitIo.json("executionId" to "my-id", "status" to "QUEUED", "engine" to "quickjs")
        }, { id -> stopped.add(id) })

    @Test fun rejectsUnknownOrNonUiBeforeDispatch() {
        McpViewHostLaunch.checkSource("nodejs", true)
        McpViewHostLaunch.checkSource("rhino", true)
        McpViewHostLaunch.checkSource("quickjs", true)
        assertEquals("VIEWHOST_ENGINE_UNSUPPORTED", assertThrows(ToolkitException::class.java) {
            McpViewHostLaunch.checkSource("unknown", true)
        }.code)
        assertEquals("VIEWHOST_UI_REQUIRED", assertThrows(ToolkitException::class.java) {
            McpViewHostLaunch.checkSource("rhino", false)
        }.code)
    }

    @Test fun launchesOneManagedExecutionAndBindsOnlyByPrivateTicket() {
        val out = runLaunch().getAsJsonObject("data")
        assertEquals(listOf("state","host"), sent.map { it.get("action").asString })
        assertEquals(listOf("dir/ui.js" to request.body.get("requestId").asString), started)
        val params = sent.last().getAsJsonObject("params")
        assertEquals(setOf("launchTicket", "launchEngine"), params.keySet())
        assertEquals("quickjs", params.get("launchEngine").asString)
        assertEquals(started.single().second, params.get("launchTicket").asString)
        assertTrue(stopped.isEmpty())
        assertEquals("my-id", out.get("executionId").asString)
        assertEquals("quickjs", out.get("scriptEngine").asString)
        assertEquals("8:3:test", out.get("targetId").asString)
    }

    @Test fun nodeUsesThePrivateTicketAndTheEngineChosenByTheHost() {
        val res = McpViewHostLaunch.run(request, "v1", { 15000L }, {body,_ ->
            sent.add(body)
            if (sent.size==1) ToolkitIo.json("ok" to true,"data" to current) else hosted
        }, { _, _ -> ToolkitIo.json("executionId" to "node-test","status" to "QUEUED","engine" to "nodejs") },
            { fail("unexpected stop"); false })
        val params=sent.last().getAsJsonObject("params")
        assertEquals("nodejs",params.get("launchEngine").asString)
        assertEquals(request.body.get("requestId"),params.get("launchTicket"))
        assertFalse(params.has("path"))
        assertTrue(res.get("ok").asBoolean)
    }

    @Test fun refusesStaleOrInactiveSessionAndMismatchedAssets() {
        for (field in listOf("active", "assetVersion", "sessionId")) {
            sent.clear()
            val modified = current.deepCopy()
            if (field == "active") modified.addProperty(field,false) else modified.addProperty(field,"stale")
            assertThrows(ToolkitException::class.java) {
                runLaunch(ToolkitIo.json("ok" to true,"data" to modified))
            }
        }
        assertTrue(started.isEmpty())
        assertTrue(stopped.isEmpty())
    }

    @Test fun expiredRequestNeverStartsScript() {
        assertThrows(ToolkitException::class.java) { runLaunch(budget = { 300L }) }
        assertTrue(started.isEmpty())
    }

    @Test fun onlyReadyControllersCanLaunchAndTheWholeOperationUsesOneGeneration() {
        for (phase in listOf("STARTING", "CLOSING", "CLOSED", "CLEANUP_FAILED")) {
            sent.clear()
            current.addProperty("lifecycle", phase)
            assertThrows(ToolkitException::class.java) { runLaunch() }
        }
        assertTrue(started.isEmpty())
        sent.clear()
        current.addProperty("lifecycle", "READY")
        current.addProperty("generation", "first")
        hosted.getAsJsonObject("data").addProperty("generation", "second")
        assertFalse(runLaunch().get("ok").asBoolean)
        assertEquals("first", sent.last()["generation"].asString)
        assertEquals(listOf("my-id"), stopped)
    }

    @Test fun neverTreatsUnconfirmedAttachAsSuccess() {
        hosted.getAsJsonObject("data").addProperty("unknownOutcome",true)
        val out = runLaunch()
        assertFalse(out.get("ok").asBoolean)
        assertTrue(out.get("unknownOutcome").asBoolean)
        assertEquals("my-id",out.get("executionId").asString)
        assertEquals(listOf("my-id"),stopped)
    }

    @Test fun failedOrInterruptedAttachRequestsOnlyItsOwnStop() {
        val out = runLaunch { throw ToolkitException("VIEWHOST_TIMEOUT", "late") }
        assertEquals("VIEWHOST_TIMEOUT", out.getAsJsonObject("error").get("code").asString)
        assertTrue(out.get("stopRequested").asBoolean)
        assertEquals(listOf("my-id"),stopped)
    }
}
