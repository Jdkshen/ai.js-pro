package com.jdkshen.aijspro.mcp

import com.google.gson.JsonNull
import org.junit.Assert.*
import org.junit.Test

class McpViewHostHistoryTest {
    private val runs = mutableMapOf<String, String>()
    private val history = McpViewHostHistory(runs::get)

    private fun launch(id: String, generation: String = "g", session: String = "s", target: String = "tab") {
        val request = McpViewHostProtocol.parse(ToolkitIo.json(
            "action" to "launch", "sessionId" to session, "path" to "private.js"))
        val data = ToolkitIo.json("sessionId" to session, "generation" to generation,
            "hosted" to true, "executionId" to id, "targetId" to target)
        history.record(request, generation, ToolkitIo.json("ok" to true, "data" to data))
    }

    private fun inactive() = ToolkitIo.json("active" to false, "status" to "inactive",
        "generation" to JsonNull.INSTANCE, "sessionId" to JsonNull.INSTANCE)

    private fun state(session: String? = "s", generation: String? = "g") = inactive().also { data ->
        val args = ToolkitIo.json("action" to "state")
        session?.let { args.addProperty("sessionId", it) }
        generation?.let { args.addProperty("generation", it) }
        history.annotate(McpViewHostProtocol.parse(args), ToolkitIo.json("ok" to true).apply { add("data", data) })
    }

    @Test fun closeReceiptsOnlyListOutstandingIdsInScope() {
        runs.putAll(mapOf("a" to "STOPPING", "b" to "RUNNING", "c" to "STOPPED", "old" to "RUNNING"))
        launch("a")
        launch("b", target = "other")
        launch("c")
        launch("old", generation = "old")
        fun outstanding(action: String): List<String> {
            val args = ToolkitIo.json("action" to action, "sessionId" to "s", "generation" to "g")
            if (action == "closeTarget") args.addProperty("targetId", "tab")
            val reply = ToolkitIo.json("ok" to true, "data" to ToolkitIo.json())
            history.annotate(McpViewHostProtocol.parse(args), reply)
            return reply.getAsJsonObject("data").getAsJsonArray("stillRunningExecutionIds").map { it.asString }
        }
        assertEquals(listOf("a"), outstanding("closeTarget"))
        assertEquals(listOf("b", "a"), outstanding("close"))
        runs["a"] = "STOPPED"
        assertEquals(emptyList<String>(), outstanding("closeTarget"))
        assertEquals(listOf("b"), outstanding("reset"))
    }

    @Test fun inactiveControllerRetainsOnlyScopedLaunchesAndReadsActualStatus() {
        runs.putAll(mapOf("a" to "RUNNING", "b" to "RUNNING", "c" to "RUNNING"))
        launch("a")
        launch("b", generation = "other")
        launch("c", session = "other")
        launch("foreign")
        for (status in listOf("RUNNING", "STOPPING", "STOPPED")) {
            runs["a"] = status
            val row = state().getAsJsonArray("launchHistory").single().asJsonObject
            assertEquals("a", row.get("executionId").asString)
            assertEquals("tab", row.get("targetId").asString)
            assertEquals(status, row.get("status").asString)
            assertFalse(row.has("path"))
        }
        // An unscoped inactive lookup only needs still-active orphans.
        assertEquals(setOf("b", "c"), state(null, null).getAsJsonArray("launchHistory")
            .map { it.asJsonObject.get("executionId").asString }.toSet())
        runs.remove("a")
        assertFalse(state().has("launchHistory"))
    }

    @Test fun unknownWriteCarriesIdsWithoutEchoingValueOrRepeatingTheWrite() {
        runs["a"] = "RUNNING"
        launch("a")
        runs["b"] = "RUNNING"
        launch("b", target = "another-tab")
        val command = McpViewHostProtocol.parse(ToolkitIo.json("action" to "setText", "targetId" to "tab",
            "sessionId" to "s", "generation" to "g", "value" to "secret"))
        val response = ToolkitIo.json("ok" to false, "unknownOutcome" to true)
        history.annotate(command, response)
        assertFalse(response.get("retrySameArguments").asBoolean)
        assertFalse(response.toString().contains("secret"))
        assertEquals("tab", response.get("targetId").asString)
        assertEquals("a", response.getAsJsonArray("launchHistory").single().asJsonObject.get("executionId").asString)
    }

    @Test fun hostFailureDoesNotInventATargetOrPretendThatStopIsConfirmed() {
        runs["a"] = "STOPPING"
        val request = McpViewHostProtocol.parse(ToolkitIo.json("action" to "launch",
            "sessionId" to "s", "path" to "private.js"))
        history.record(request, "g", ToolkitIo.json("ok" to false, "executionId" to "a", "sessionId" to "s",
            "stopRequested" to true, "unknownOutcome" to true, "data" to JsonNull.INSTANCE))
        val row = state().getAsJsonArray("launchHistory").single().asJsonObject
        assertFalse(row.has("targetId"))
        assertEquals("STOPPING", row.get("status").asString)
    }

    @Test fun retainingOnlyRecentTerminalLaunchesNeverHidesActiveOnes() {
        runs["old"] = "RUNNING"
        launch("old")
        repeat(12) {
            runs["id$it"] = "STOPPED"
            launch("id$it")
        }
        val result = state()
        assertTrue(result.get("launchHistoryTruncated").asBoolean)
        val list = result.getAsJsonArray("launchHistory")
        assertEquals(9, list.size())
        assertEquals("old", list[0].asJsonObject.get("executionId").asString)
    }
}
