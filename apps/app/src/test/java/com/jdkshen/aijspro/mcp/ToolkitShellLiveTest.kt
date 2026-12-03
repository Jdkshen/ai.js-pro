package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ToolkitShellLiveTest {
    @Test fun realProbeSnapshotOnlySuggestsTheEmbeddedFileRouteForJs() {
        val live = McpShellProbe.fromOutput("aijs-shell-v1\tnode\t\n", "app", 1234L, "/project", true)
        for (file in listOf("main.js", "main.JS", "main.mjs", "main.cjs", "main")) {
            val result = ToolkitShellCapabilities.nodeScriptCommand(file, emptyList(), live)
            val alternative = result.getAsJsonObject("alternative")
            assertTrue(result.get("command").isJsonNull)
            if (file.endsWith(".js", ignoreCase = true)) {
                assertEquals("run_script", alternative.tString("tool"))
                assertEquals("/project/$file", alternative.getAsJsonObject("args").tString("file"))
                assertEquals("embedded-engine", result.tString("executionRoute"))
            } else {
                assertEquals("tool_schema", alternative.tString("tool"))
                assertEquals("run_script", alternative.getAsJsonObject("args").tString("tool"))
                assertFalse(alternative.getAsJsonObject("args").has("file"))
                assertEquals("/project/$file", alternative.tString("scriptPath"))
                assertEquals("adaptation-required", result.tString("executionRoute"))
                assertTrue(alternative.tString("hint").contains("模块语义"))
            }
        }
    }

    @Test fun probeFailureKeepsUnknownAndItsDiagnosticReason() {
        val live = ToolkitIo.json("backend" to "shizuku", "source" to "runtime-probe",
            "queryError" to "Shizuku not authorized", "note" to "No fallback to app UID",
            "commands" to ToolkitIo.json("node" to ToolkitIo.json("available" to null, "status" to "probe-failed")))
        val result = ToolkitShellCapabilities.matrix(live)
        assertTrue(result.getAsJsonObject("commands").getAsJsonObject("node").get("available").isJsonNull)
        assertEquals("probe-failed", result.getAsJsonObject("commands").getAsJsonObject("node").tString("observationStatus"))
        assertEquals("Shizuku not authorized", result.getAsJsonObject("observation").tString("queryError"))
        assertEquals("No fallback to app UID", result.getAsJsonObject("observation").tString("note"))
    }

    @Test fun absentOrUntrustedObservationsStayUnknown() {
        for (live in listOf(null, ToolkitIo.json(), snapshot("app", "true", true), snapshot("other", true, true))) {
            val result = ToolkitShellCapabilities.nodeScriptCommand("main.js", emptyList(), live)
            assertTrue(result.get("cliAvailable").isJsonNull)
            assertFalse(result.get("recommended").asBoolean)
            assertTrue(result.get("command").isJsonNull)
            assertTrue(result.get("argv").isJsonNull)
        }
    }

    @Test fun embeddedEngineDoesNotMakeTheAppCliAvailable() {
        val live = snapshot("app", false, true)
        val before = live.deepCopy()
        val result = ToolkitShellCapabilities.nodeScriptCommand("main.js", listOf("a b"), live)
        assertFalse(result.get("cliAvailable").asBoolean)
        assertTrue(result.get("command").isJsonNull)
        assertFalse(result.get("recommended").asBoolean)
        assertEquals("embedded-engine", result.tString("executionRoute"))
        val alternative = result.getAsJsonObject("alternative")
        assertEquals("run_script", alternative.tString("tool"))
        assertEquals("nodejs", alternative.getAsJsonObject("args").tString("engine"))
        assertEquals("/project/main.js", alternative.getAsJsonObject("args").tString("file"))
        assertTrue(alternative.get("requiresAdaptation").asBoolean)
        assertTrue(alternative.get("cliArgsNotForwarded").asBoolean)
        assertEquals(before, live)
    }

    @Test fun availabilityBelongsToTheSelectedBackendAndQuotesTheObservedExecutable() {
        val app = snapshot("app", false, true)
        val shizuku = snapshot("shizuku", true, false).apply {
            getAsJsonObject("commands").getAsJsonObject("node").addProperty("path", "/bin with space/node")
        }
        assertFalse(ToolkitShellCapabilities.nodeScriptCommand("main.js", emptyList(), app).get("recommended").asBoolean)
        val result = ToolkitShellCapabilities.nodeScriptCommand("main.js", listOf("x'y"), shizuku)
        assertEquals("shizuku", result.tString("backend"))
        assertTrue(result.get("recommended").asBoolean)
        assertEquals("'/bin with space/node' /project/main.js 'x'\\''y'", result.tString("command"))
        assertEquals(result.get("command"), result.getAsJsonObject("alternative").get("command"))
        assertEquals("path-cli", result.tString("executionRoute"))
    }

    @Test fun historicalFlagsAndBrokenSymlinkAreNotCurrentProbeResults() {
        val matrix = ToolkitShellCapabilities.matrix(snapshot("app", false, true))
        val commands = matrix.getAsJsonObject("commands")
        val node = commands.getAsJsonObject("node")
        assertFalse(node.get("available").asBoolean)
        assertTrue(node.getAsJsonObject("historical").get("available").asBoolean)
        assertTrue(commands.getAsJsonObject("grep").get("available").isJsonNull)
        assertEquals(0, commands.getAsJsonObject("grep").getAsJsonArray("unsupported").size())
        assertEquals("unknown", commands.getAsJsonObject("python").tString("status"))
        assertEquals("broken-symlink", commands.getAsJsonObject("python").getAsJsonObject("historical").tString("status"))
        assertTrue(matrix.getAsJsonObject("embeddedEngines").getAsJsonObject("nodejs").get("available").asBoolean)
        assertFalse(matrix.getAsJsonObject("embeddedEngines").getAsJsonObject("nodejs").get("impliesPathCli").asBoolean)
        assertFalse(matrix.getAsJsonObject("embeddedEngines").getAsJsonObject("nodejs").get("executionVerified").asBoolean)
    }

    @Test fun additionalLiveCommandsAreNotDroppedOrGivenInventedHistory() {
        val live = snapshot("app", false, true).apply {
            getAsJsonObject("commands").add("python3", ToolkitIo.json("available" to false, "status" to "not_on_path"))
            getAsJsonObject("commands").add("java", ToolkitIo.json("available" to null, "status" to "unknown"))
        }
        val commands = ToolkitShellCapabilities.matrix(live).getAsJsonObject("commands")
        assertFalse(commands.getAsJsonObject("python3").get("available").asBoolean)
        assertTrue(commands.getAsJsonObject("python3").get("historical").isJsonNull)
        assertTrue(commands.getAsJsonObject("java").get("available").isJsonNull)
        assertTrue(commands.getAsJsonObject("java").get("historical").isJsonNull)
    }

    @Test fun writeTemplateUsesTheRealCreateContractAndDoesNotInventScriptContent() {
        val result = ToolkitShellCapabilities.nodeScriptCommand("scripts/main.js", emptyList(), snapshot("app", false, true))
        val write = result.getAsJsonObject("writeFirst")
        assertEquals("file_edit_text", write.tString("tool"))
        assertFalse(write.get("executable").asBoolean)
        assertFalse(write.get("recommended").asBoolean)
        assertTrue(write.getAsJsonArray("requiresInput").any { it.asString == "edits[0].writeText" })
        val args = write.getAsJsonObject("argumentsTemplate")
        assertEquals("/project/scripts/main.js", args.tString("path"))
        assertEquals("missing", args.tString("targetVersion"))
        assertEquals("utf-8", args.tString("encoding"))
        assertFalse(args.get("organize").asBoolean)
        val edits = args.getAsJsonArray("edits")
        assertEquals(1, edits.size())
        assertEquals("write_target", edits[0].asJsonObject.tString("mode"))
        assertEquals("", edits[0].asJsonObject.tString("writeText"))
        assertEquals("file_stat", write.getAsJsonObject("inspectFirst").tString("tool"))
        assertEquals("file_read_text", write.getAsJsonObject("existingFile").tString("tool"))
        assertEquals("/project/scripts/main.js", write.getAsJsonObject("existingFile").getAsJsonObject("args").tString("path"))
    }

    @Test fun failureAlternativesNeverPromoteUnknownNodeCliToAShellCommand() {
        for (command in listOf("grep -P x", "python3 main.py", "zip out.zip")) {
            val result = ToolkitShellCapabilities.classifyFailure(command, "$command: not found", snapshot("app", false, true))
            val alternatives = result.getAsJsonArray("alternatives")
            assertFalse(alternatives.any { item ->
                item.asJsonObject.get("command")?.takeIf { !it.isJsonNull }?.asString?.startsWith("node ") == true
            })
        }
    }

    @Test fun noGeneratedOutputReferencesTheRemovedWriteTool() {
        val all = listOf(
            ToolkitShellCapabilities.matrix(),
            ToolkitShellCapabilities.matrix(snapshot("app", true, true)),
            ToolkitShellCapabilities.nodeScriptCommand("main.js", emptyList()),
            ToolkitShellCapabilities.nodeScriptCommandFromRaw("main.js", JsonArray(), snapshot("app", false, true)),
            ToolkitShellCapabilities.classifyFailure("python x", "python: not found"),
        )
        all.forEach { assertFalse(it.toString().contains("file_write_text")) }
    }

    private fun snapshot(backend: String, cli: Any?, embedded: Boolean): JsonObject = ToolkitIo.json(
        "backend" to backend, "checkedAt" to 1234L, "source" to "fixture-command-v", "projectRoot" to "/project",
        "commands" to ToolkitIo.json("node" to ToolkitIo.json("available" to cli, "source" to "command-v")),
        "embeddedEngines" to ToolkitIo.json("nodejs" to ToolkitIo.json("available" to embedded, "source" to "engine-registry")),
    )
}
