package com.jdkshen.aijspro.mcp

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpSkillLibraryUpdateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scripts by lazy { tmp.newFolder("scripts") }
    private val personal by lazy { tmp.newFolder("personal") }
    private val names = setOf(
        "aijs-development", "aijs-engine-selection", "aijs-ui", "aijs-automation",
        "aijs-terminal", "aijs-apk-build", "aijs-apk-analysis", "aijs-debug",
        "aijs-mcp-efficient", "aijs-code-edit", "aijs-virtual-display", "aijs-file-transfer"
    )

    private fun query(source: String, name: String? = null): JsonObject {
        val args = ToolkitIo.json("source" to source)
        if (name != null) args.addProperty("name", name)
        return McpSkillLibrary.query(scripts, personal, args, name != null)
    }

    @Test fun localAndMcpShareTheCatalogAndBuildVersion() {
        val items = query("builtin")["items"].asJsonArray.map { it.asJsonObject }
        val local = McpSkillLibrary.local(personal, JSONObject().put("action", "list")).getJSONArray("items")
        assertTrue(items.map { it["name"].asString }.containsAll(names))
        assertEquals(items.size, local.length())
        for (item in items) {
            val name = item["name"].asString
            val body = query("builtin", name)
            val localBody = McpSkillLibrary.local(personal, JSONObject()
                .put("action", "read").put("source", "builtin").put("name", name))
            val version = McpServerMetadata.toJson()["version"].asString
            assertEquals(version, item["version"].asString)
            assertEquals(version, body["version"].asString)
            assertEquals(version, localBody.getString("version"))
            assertEquals(localBody.getString("text"), body["text"].asString)
            assertEquals(item["sha256"].asString, ToolkitIo.version(body["text"].asString.toByteArray()))
            assertEquals(localBody.getString("sha256"), body["sha256"].asString)
        }
    }

    @Test fun userAndProjectVersionsRemainIndependentOfTheBuild() {
        val name = "aijs-code-edit"
        val projectBook = scripts.resolve("skills/$name/SKILL.md")
        projectBook.parentFile!!.mkdirs()
        projectBook.writeText("---\nversion: project-v2\n---\n项目规则")
        personal.resolve("$name.md").writeText("---\nversion: mine-v3\n---\n我的规则")
        assertEquals("project-v2", query("project", name)["version"].asString)
        assertEquals("mine-v3", query("personal", name)["version"].asString)
        assertEquals(McpServerMetadata.versionName(), query("builtin", name)["version"].asString)
    }

    @Test fun advertisedInsertionExampleStagesAndAppliesToAnExistingFile() {
        val guide = query("builtin", "aijs-code-edit")["text"].asString
        listOf("insert_before_line", "insert_after_line", "insert_before_match", "insert_after_match",
            "prepend", "append", "workspace_edit_file", "workspace_write_files", "file_edit_text"
        ).forEach { assertTrue(it, guide.contains(it)) }
        val example = guide.lineSequence().single { it.startsWith("{\"workspaceId\"") }
        val args = Gson().fromJson(example, JsonObject::class.java)
        val path = args["path"].asString
        val file = scripts.resolve(path).apply { writeText("\"ui\";\nmain();") }
        val store = McpWorkspaceStore.forTesting(tmp.newFolder("workspaces"), scripts)
        val ws = store.open(path)
        val (revision, bytes) = store.readSnapshot(ws.id, path)
        args.addProperty("workspaceId", ws.id)
        args.addProperty("expectedStagedRevision", revision)
        args.addProperty("expectedFileRevision", ToolkitIo.version(bytes))
        args.addProperty("op", "edit")
        val staged = store.stage(args["workspaceId"].asString, args["expectedStagedRevision"].asString,
            JsonArray().apply { add(args) })
        assertEquals("\"ui\";\nmain();", file.readText())
        val diff = store.diffPage(ws.id, staged.stagedRevision, null, true)
        store.applyAuthorized(ws.id, diff["stagedRevision"].asString)
        assertEquals("\"ui\";\nconsole.log('开始');\nmain();", file.readText())
    }

    @Test fun cleanupSkillIsSearchableAndUsesAnIsolatedSourceRun() {
        val matches = McpSkillLibrary.query(scripts, personal,
            ToolkitIo.json("source" to "builtin", "query" to "自动清理"), false)
        assertTrue(matches["items"].asJsonArray.any { it.asJsonObject["name"].asString == "aijs-debug" })
        val guide = query("builtin", "aijs-debug")["text"].asString
        val example = guide.lineSequence().single { it.startsWith("{\"name\"") }
        val call = Gson().fromJson(example, JsonObject::class.java)
        assertEquals("run_test", call["name"].asString)
        val args = call.getAsJsonObject("arguments")
        assertTrue(args["includeLogs"].asBoolean)
        assertTrue(!args.has("testMode") && !args.has("wait"))
        val input = McpRunInput(McpRunInput.testArguments(args))
        assertTrue(input.testMode && input.wait)
        assertTrue(input.source.orEmpty().contains("./probe.txt"))
        assertTrue(input.path == null && input.workingDirectory == null)
        listOf("get_execution", "testCleanup.state", "CLEANED", "RETAINED", "FAILED", "./evidence/", "evidencePath").forEach {
            assertTrue(it, guide.contains(it))
        }
        for (name in listOf("aijs-development", "aijs-debug", "aijs-mcp-efficient")) {
            val text = query("builtin", name)["text"].asString
            assertTrue(name, text.contains("run_test") && text.contains("run_script") && text.contains("testCleanup.state"))
        }
    }

    @Test fun newTopicsAreDiscoverableAndUseCurrentToolNames() {
        val topics = mapOf(
            "aijs-virtual-display" to listOf("privilege_control", "vd_control", "vdtriple", "vdscriptstop", "autoReconnect"),
            "aijs-file-transfer" to listOf("file_transfer_guide", "file_upload", "file_download", "file_resume", "sha256")
        )
        for ((name, terms) in topics) {
            val text = query("builtin", name)["text"].asString
            terms.forEach { assertTrue("$name 缺少 $it", text.contains(it)) }
        }
    }
}
