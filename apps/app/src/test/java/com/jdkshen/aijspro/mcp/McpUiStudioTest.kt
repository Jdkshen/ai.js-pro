package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class McpUiStudioTest {
    private val doc = ToolkitIo.json("version" to 1, "root" to ToolkitIo.json(
        "type" to "vertical", "padding" to 16,
        "children" to listOf(ToolkitIo.json("id" to "label", "type" to "text", "text" to "示例")),
    ), "actions" to emptyList<Any>())

    private fun call(vararg props: Pair<String, Any?>): JsonObject =
        McpUiStudio.call(ToolkitIo.json(*props), { fail("read-only action attempted a write") }) { it }

    @Test fun liveEditingRequiresExecutionAndChecksEveryChange() {
        val key = "2c768f3f-b313-4e8c-a793-0d156758352b"
        var permits = 0
        fun move(vararg items: JsonObject) = McpUiStudio.call(ToolkitIo.json("action" to "runtime_move",
            "token" to key, "targetId" to "312:$key", "changes" to items.toList()), { fail() }, { permits++ }) { it }
        val ok = ToolkitIo.json("index" to 0, "dx" to 16)
        val result = move(ok).getAsJsonArray("changes")[0].asJsonObject
        assertEquals(16,result["dx"].asInt)
        assertEquals(0,result["dh"].asInt)
        assertThrows(IllegalArgumentException::class.java) { move(ok,ok) }
        assertThrows(IllegalArgumentException::class.java) { move(ok,ToolkitIo.json("dy" to 2)) }
        assertThrows(IllegalArgumentException::class.java) { move(ToolkitIo.json("index" to 2,"dx" to 0.5)) }
        assertThrows(SecurityException::class.java) { call("action" to "runtime_targets") }
        assertEquals(1,permits)
    }

    @Test fun advertisedOnceWithRealSchemaAndAliasAcceptedOnlyAtDispatch() {
        assertEquals(1, McpToolCatalog.names.count { it == "ui_studio" })
        assertFalse("uiStudio" in McpToolCatalog.names)
        assertEquals("ui_studio", McpToolCatalog.canonicalName("uiStudio"))
        assertEquals("script", McpToolCategories.categoryFor("ui_studio").id)
        assertTrue("ui_studio" in McpToolCategories.coreToolNames)
        val schema = McpToolSchema.uiStudioSchema()
        assertFalse(schema.get("additionalProperties").asBoolean)
        val properties = schema.getAsJsonObject("properties")
        assertEquals("schema", properties.getAsJsonObject("action").get("default").asString)
        assertEquals(setOf("schema", "validate", "preview", "export", "import_script", "import_stitch", "submit", "upgrade", "edit", "rewrite_script",
            "android_read", "android_preview", "android_edit", "android_apply", "android_rollback", "android_build", "android_build_status",
            "project_scan", "project_import", "project_rewrite","project_apply","project_rollback","project_preview",
            "runtime_targets","runtime_match","runtime_import","runtime_begin","runtime_move","runtime_end"),
            properties.getAsJsonObject("action").getAsJsonArray("enum").map { it.asString }.toSet())
        assertEquals(setOf("object", "string"),
            properties.getAsJsonObject("document").getAsJsonArray("anyOf").map { it.asJsonObject["type"].asString }.toSet())
        val tool = ToolkitIo.json("name" to "ui_studio", "description" to "界面工作室", "inputSchema" to schema)
        val result = ToolkitIo.json("tools" to listOf(tool))
        McpToolDefinitions.applyListing(result, null, McpDiscoveryProfile.CORE)
        val entry = result.getAsJsonArray("tools").single().asJsonObject
        assertEquals(schema, entry.getAsJsonObject("inputSchema"))
        assertEquals(1740, entry.get("sinceBuild").asInt)
    }

    @Test fun emptyArgumentsAndValidatedDocumentsAreForwardedWithoutExecution() {
        assertEquals("schema", call()["action"].asString)
        val raw = """{"version":1,"version":2}"""
        // The shared Studio parser must see duplicate keys and reject them itself.
        assertEquals(raw, call("action" to "validate", "document" to raw)["document"].asString)
        assertEquals(doc.toString(), call("action" to "preview", "document" to doc)["document"].asString)
        for (engine in listOf("nodejs", "node", "node24", "rhino", "quickjs")) {
            val request = call("action" to "export", "engine" to engine, "document" to doc, "offset" to 20, "limit" to 8192)
            assertEquals(if (engine.startsWith("node")) "node" else engine, request.get("engine").asString)
            assertEquals(20, request.get("offset").asInt)
            assertEquals(8192, request.get("limit").asInt)
        }
    }

    @Test fun importSourceIsLiteralAndUtf8Bounded() {
        val source = "<button> {{sample}} &amp; @string/app_name </button>\n"
        val request = call("action" to "import_stitch", "document" to doc, "source" to source, "includeDocument" to false)
        assertEquals(source, request.get("source").asString)
        assertFalse(request.get("includeDocument").asBoolean)
        assertEquals(doc.toString(), request.get("document").asString)
        val exact = "a".repeat(256 * 1024)
        assertEquals(exact, call("action" to "import_script", "source" to exact).get("source").asString)
        rejects("action" to "import_script", "source" to "汉".repeat(88_000))
        rejects("action" to "import_script", "source" to "a", "includeDocument" to "false")
    }

    @Test fun v2EditingAndPagingRemainStatelessAndReadOnly() {
        assertEquals(2, call("version" to 2)["version"].asInt)
        assertFalse(call("action" to "upgrade", "document" to doc, "includeDocument" to false)["includeDocument"].asBoolean)
        val op = ToolkitIo.json("op" to "update", "id" to "label", "props" to ToolkitIo.json("text" to "已更新"))
        val edited = call("action" to "edit", "operation" to op, "document" to doc)
        assertEquals(op, edited["operation"])
        val preview = call("action" to "preview", "pageId" to "detail_1", "document" to doc, "offset" to 2, "limit" to 32)
        assertEquals("detail_1", preview["pageId"].asString)
        assertEquals(2, preview["offset"].asInt)
        assertEquals(32, preview["limit"].asInt)
        rejects("version" to 3)
        rejects("version" to "2")
        assertFalse(call("action" to "validate", "document" to doc, "version" to 2, "includeDocument" to true).has("includeDocument"))
        assertEquals(1, call("action" to "upgrade", "document" to doc, "version" to 1)["version"].asInt)
        rejects("action" to "upgrade", "document" to doc, "version" to "1")
        assertEquals(com.jdkshen.aijspro.BuildConfig.VERSION_NAME, call()["build"].asString)
        assertFalse(call("action" to "preview", "document" to doc, "offset" to 1).has("build"))
        assertEquals("component",call("action" to "export", "document" to doc, "engine" to "node", "pageId" to "mine","mode" to "component")["mode"].asString)
        assertEquals("image",call("action" to "preview", "document" to doc,"clickId" to "history")["output"].asString)
        rejects("action" to "export", "mode" to "component", "engine" to "node", "document" to doc)
        rejects("action" to "preview", "document" to doc, "output" to "table", "clickId" to "go")
        rejects("action" to "preview", "document" to doc, "data" to ToolkitIo.json("x" to listOf(1)))
        rejects("action" to "validate", "document" to doc, "foo" to true)
        rejects("action" to "edit", "document" to doc)
        rejects("action" to "edit", "document" to doc, "operation" to op.toString())
        rejects("action" to "edit", "document" to doc, "operation" to op, "submit" to true)
        rejects("action" to "preview", "document" to doc, "pageId" to "0bad")
        rejects("action" to "preview", "document" to doc, "limit" to 33)
    }

    @Test fun patternsExampleIsDiscoverableAndOnlyRoutesToV2Schema() {
        val properties = McpUiStudio.schema().getAsJsonObject("properties")
        assertEquals(listOf("patterns"),
            properties.getAsJsonObject("example").getAsJsonArray("enum").map { it.asString })
        val implied = call("example" to "patterns")
        assertEquals("schema", implied["action"].asString)
        assertEquals(2, implied["version"].asInt)
        assertEquals("patterns", implied["example"].asString)
        assertEquals(implied, call("action" to "schema", "version" to 2, "example" to "patterns"))
        assertFalse(call("version" to 2).has("example"))
        rejects("version" to 1, "example" to "patterns")
        rejects("version" to 2, "example" to "unknown")
        rejects("example" to true)
        rejects("action" to "preview", "document" to doc, "example" to "patterns")
    }

    @Test fun previewStepsImplyImageAndForwardOrderedTypedValues() {
        val schema = McpUiStudio.schema().getAsJsonObject("properties").getAsJsonObject("steps")
        assertEquals("array", schema["type"].asString)
        assertEquals(1, schema["minItems"].asInt)
        assertEquals(32, schema["maxItems"].asInt)
        val item = schema.getAsJsonObject("items")
        assertFalse(item["additionalProperties"].asBoolean)
        assertEquals(setOf("op", "id"), item.getAsJsonArray("required").map { it.asString }.toSet())
        assertEquals(setOf("click", "input", "slide", "check"),
            item.getAsJsonObject("properties").getAsJsonObject("op").getAsJsonArray("enum").map { it.asString }.toSet())
        val actions = listOf(
            ToolkitIo.json("op" to "click", "id" to "settings"),
            ToolkitIo.json("op" to "input", "id" to "taskName", "value" to "测".repeat(512)),
            ToolkitIo.json("op" to "slide", "id" to "threshold", "value" to 0),
            ToolkitIo.json("op" to "slide", "id" to "threshold", "value" to 100),
            ToolkitIo.json("op" to "check", "id" to "alerts", "value" to false),
            ToolkitIo.json("op" to "input", "id" to "taskName", "value" to ""),
        )
        val request = call("action" to "preview", "document" to doc, "steps" to actions,
            "data" to ToolkitIo.json("taskName" to "old"))
        assertEquals("image", request["output"].asString)
        assertEquals(actions, request.getAsJsonArray("steps").map { it.asJsonObject })
        assertEquals("old", request.getAsJsonObject("data")["taskName"].asString)
        val limit = call("action" to "preview", "document" to doc, "output" to "image",
            "steps" to List(32) { actions.first() })
        assertEquals(32, limit.getAsJsonArray("steps").size())
    }

    @Test fun malformedOrConflictingStepsNeverReachTheRenderer() {
        val click = ToolkitIo.json("op" to "click", "id" to "run")
        val preview = arrayOf("action" to "preview", "document" to doc)
        rejects(*preview, "steps" to listOf(click), "clickId" to "run")
        rejects(*preview, "steps" to listOf(click), "output" to "table")
        rejects(*preview, "steps" to click)
        rejects(*preview, "steps" to emptyList<Any>())
        rejects(*preview, "steps" to List(33) { click })
        rejects("action" to "validate", "document" to doc, "steps" to listOf(click))
        val invalid = listOf(
            ToolkitIo.json("id" to "run"),
            ToolkitIo.json("op" to "click"),
            ToolkitIo.json("op" to "click", "id" to "bad-id"),
            ToolkitIo.json("op" to "unknown", "id" to "run"),
            ToolkitIo.json("op" to "click", "id" to "run", "extra" to "ignored"),
            ToolkitIo.json("op" to "click", "id" to "run", "value" to true),
            ToolkitIo.json("op" to "input", "id" to "name"),
            ToolkitIo.json("op" to "input", "id" to "name", "value" to 1),
            ToolkitIo.json("op" to "input", "id" to "name", "value" to "x".repeat(513)),
            ToolkitIo.json("op" to "input", "id" to "name", "value" to listOf("x")),
            ToolkitIo.json("op" to "check", "id" to "alerts", "value" to "true"),
            ToolkitIo.json("op" to "check", "id" to "alerts", "value" to 1),
        ) + listOf(-1, 101, 35.5, "20", true).map { bad ->
            ToolkitIo.json("op" to "slide", "id" to "threshold", "value" to bad)
        }
        for (step in invalid) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                McpUiStudio.call(ToolkitIo.json(*preview, "steps" to listOf(click, step)),
                    { fail("unexpected write") }) { error("unexpected dispatch") }
            }
            assertTrue(error.message, error.message.orEmpty().contains("steps[1]"))
        }
    }

    @Test fun componentActionsRequireAnExplicitBooleanAndComponentMode() {
        val properties = McpUiStudio.schema().getAsJsonObject("properties")
        assertEquals("boolean", properties.getAsJsonObject("includeActions").get("type").asString)
        for (include in listOf(false,true)) {
            val request = call("action" to "export", "mode" to "component", "document" to doc, "pageId" to "home",
                "engine" to "node", "includeActions" to include)
            assertEquals(include, request.get("includeActions").asBoolean)
        }
        rejects("action" to "export", "mode" to "component", "document" to doc, "pageId" to "home",
            "engine" to "node", "includeActions" to "true")
        rejects("action" to "export", "document" to doc, "engine" to "node", "includeActions" to true)
        rejects("action" to "preview", "document" to doc, "includeActions" to true)
    }

    @Test fun submittingScriptDraftChecksWriteAndItDoesNotImplyApplication() {
        val args = ToolkitIo.json("action" to "submit", "title" to "测试", "document" to doc)
        var called = false
        assertThrows(SecurityException::class.java) {
            McpUiStudio.call(args, { throw SecurityException("disabled") }) { called = true; it }
        }
        assertFalse(called)
        var checked = false
        val accepted = McpUiStudio.call(args, { checked = true }) { request ->
            assertTrue(checked)
            assertFalse(request.has("engine"))
            assertEquals("测试", request.getString("title"))
            JSONObject().put("status", "queued").put("id", "example")
        }
        assertEquals("queued", accepted.get("status").asString)
        assertFalse(accepted.has("applied"))
    }

    @Test fun invalidRequestsFailBeforeDispatch() {
        val old = "ui.layout(<text text='before'/>)"
        assertEquals(2,call("action" to "import_script","version" to 2,"source" to old)["version"].asInt)
        assertEquals(old,call("action" to "rewrite_script","source" to old,"document" to doc,"limit" to 32)["source"].asString)
        rejects("action" to "rewrite_script","source" to old)
        rejects("action" to "rewrite_script","document" to doc)
        rejects("action" to "rewrite_script","document" to doc,"source" to old,"engine" to "node")
        rejects("action" to "run")
        rejects("action" to "schema", "apiKey" to "x")
        rejects("action" to "validate")
        rejects("action" to "preview", "document" to listOf(1))
        rejects("action" to "preview", "document" to null)
        rejects("action" to "import_stitch", "source" to " ")
        rejects("action" to "submit", "document" to doc, "apply" to true)
        rejects("action" to "submit", "document" to doc, "title" to "t".repeat(51))
        rejects("action" to "submit", "document" to doc, "title" to "a\nb")
        rejects("action" to "export", "document" to doc)
        rejects("action" to "export", "document" to doc, "engine" to "java")
        val export = arrayOf("action" to "export", "document" to doc, "engine" to "node")
        rejects(*export, "path" to "ignored.js")
        rejects(*export, "offset" to -1)
        rejects(*export, "offset" to Long.MAX_VALUE)
        rejects(*export, "limit" to 1.9)
        rejects(*export, "limit" to "100")
        rejects(*export, "limit" to 8193)
        var nested = doc
        repeat(24) { nested = ToolkitIo.json("node" to nested) }
        rejects("action" to "submit", "document" to nested)
    }

    private fun rejects(vararg props: Pair<String, Any?>) {
        assertThrows(IllegalArgumentException::class.java) {
            McpUiStudio.call(ToolkitIo.json(*props), { fail("unexpected write") }) { error("unexpected dispatch") }
        }
    }
}
