package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class McpStudioProjectTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "示例/main.js"
    private val id = "l_" + "ab".repeat(32)

    private fun args(action: String, vararg fields: Pair<String,Any?>) =
        ToolkitIo.json("action" to action, "path" to path, *fields)

    private fun call(args: JsonObject, bridge: (JSONObject) -> JSONObject = { it }) =
        McpUiStudio.call(args, { fail("unexpected write") }, { fail("unexpected execution") }, bridge)

    private fun rejects(args: JsonObject) {
        assertThrows(IllegalArgumentException::class.java) {
            call(args) { error("invalid project arguments reached dispatcher") }
        }
    }

    @Test fun bothSchemasDescribeProjectActionsAndVersionDefaults() {
        val reply = call(JsonObject()) { JSONObject().put("actions", JSONArray()) }
        val props = McpUiStudio.schema().getAsJsonObject("properties")
        val names = reply.getAsJsonArray("actions").map { it.asString }
        assertTrue(reply["projectRules"].asString.contains("project_import"))
        assertTrue(reply["projectRules"].asString.contains("project_apply"))
        assertTrue(reply["projectRules"].asString.contains("project_rollback"))
        for ((action, fields) in McpStudioProject.actions) {
            assertEquals(1, names.count { it == action })
            for (name in fields) assertTrue(name, props.has(name))
        }
        val item = args("project_import", "layoutId" to id, "includeDocument" to false)
        val draft = call(item)
        assertEquals(2, draft["version"].asInt)
        assertFalse(draft["includeDocument"].asBoolean)
        item.addProperty("version", 1)
        assertEquals(1, call(item)["version"].asInt)
        val paged = call(args("project_scan", "limit" to 64, "offset" to 24))
        assertEquals(64, paged["limit"].asInt)
        assertEquals(24, paged["offset"].asInt)
        val raw = """{"version":1,"version":2}"""
        val copy = call(args("project_rewrite", "layoutId" to id, "document" to raw, "limit" to 8192))
        assertEquals(raw, copy["document"].asString)
        assertEquals(8192, copy["limit"].asInt)
    }

    @Test fun previewAcceptsOneStaticInputAndKeepsModulePathSeparateFromPngPath() {
        val source = """ui.layout(<vertical><text id="title" text="本地预览"/></vertical>);"""
        val inline = ToolkitIo.json("action" to "project_preview", "source" to source, "output" to "table")
        val preview = call(inline) { McpStudioProject.execute(temp.root, it) }
        assertEquals("本地预览",preview.getAsJsonArray("preview").single().asJsonObject["text"].asString)
        assertFalse(preview.has("modulePath"))
        assertFalse(preview["executed"].asBoolean)
        assertFalse(preview["written"].asBoolean)
        val file = File(temp.root,path)
        file.parentFile!!.mkdirs()
        file.writeText(source)
        val args = args("project_preview", "output" to "table", "widthDp" to 310)
        val page = call(args) { McpStudioProject.execute(temp.root,it) }
        assertEquals(path,page["modulePath"].asString)
        assertEquals(310,page["widthDp"].asInt)
        assertFalse(page.has("path"))
        assertTrue(McpStudioProject.layoutId.matches(page["layoutId"].asString))
        assertEquals(source,file.readText())
    }

    @Test fun staleModuleAndLayoutHandleAreRejectedBeforeWriting() {
        val file = File(temp.root,path)
        file.parentFile!!.mkdirs()
        val source = """ui.layout(<vertical><text id="title" text="原稿"/></vertical>);"""
        file.writeText(source)
        val preview = call(args("project_preview", "output" to "table")) { McpStudioProject.execute(temp.root,it) }
        val layout = preview["layoutId"].asString
        val draft = call(args("project_import","layoutId" to layout)) { McpStudioProject.execute(temp.root,it) }
        for (layoutId in listOf(layout, id)) {
            val write = args("project_apply","layoutId" to layoutId,
                "document" to draft["document"],"expectedSha256" to "0".repeat(64))
            val conflict = assertThrows(ToolkitException::class.java) {
                McpUiStudio.call(write,{}) { McpStudioProject.execute(temp.root,it) }
            }
            assertEquals("VERSION_CONFLICT", conflict.code)
            assertFalse(conflict.retrySameArguments)
            assertEquals(source,file.readText())
        }
    }

    @Test fun applyAndRollbackRequireWriteOnceAndNeverExecuteTheScript() {
        val sha = "e9".repeat(32)
        val apply = args("project_apply","layoutId" to id,"document" to "{}","expectedSha256" to sha)
        val rollback = args("project_rollback","expectedSha256" to sha)
        for (operation in listOf(apply,rollback)) {
            var writes = 0
            val result = McpUiStudio.call(operation,{ writes++ },{ fail("unexpected execution") }) {
                assertEquals(1,writes)
                it
            }
            assertEquals(1,writes)
            assertEquals(sha,result["expectedSha256"].asString)
            assertEquals(path,result["path"].asString)
            assertThrows(SecurityException::class.java) {
                McpUiStudio.call(operation,{ throw SecurityException("denied") }) { error("permission check too late") }
            }
        }
    }

    @Test fun invalidPathsIdsOrArgumentsNeverReachFileAccess() {
        for (p in listOf("", "x/../main.js", "..\\bad.js", "bad\u0000.js", "x".repeat(4097))) {
            rejects(args("project_scan").apply { addProperty("path", p) })
        }
        rejects(args("project_scan").apply { remove("path") })
        rejects(args("project_scan", "limit" to 65))
        rejects(args("project_scan", "allowedRoot" to "/"))
        rejects(args("project_import"))
        rejects(args("project_import", "layoutId" to "../main.js"))
        rejects(args("project_import", "layoutId" to id, "source" to "fake"))
        rejects(args("project_rewrite", "layoutId" to id))
        rejects(args("project_rewrite", "layoutId" to id, "document" to "{}", "apply" to true))
        rejects(args("project_preview", "source" to "ui.layout(...)"))
        rejects(args("project_preview").apply { remove("path") })
        rejects(args("project_preview", "output" to "invalid"))
        rejects(args("project_apply", "layoutId" to id, "document" to "{}"))
        rejects(args("project_rollback", "expectedSha256" to "f"))
        val outside = temp.newFile("outside.js")
        val root = temp.newFolder("scripts")
        val request = args("project_scan").apply { addProperty("path", outside.absolutePath) }
        assertThrows(IllegalArgumentException::class.java) {
            call(request) { McpStudioProject.execute(root, it) }
        }
    }

    @Test fun moduleRoundTripNeverExecutesWritesOrReplacesEntry() {
        val entry = File(temp.root,path)
        val module = File(entry.parentFile,"parts/panel.js")
        module.parentFile!!.mkdirs()
        val main = """require("./parts/panel"); throw Error("not invoked")"""
        val source = """ui.layout(<vertical><text id="title" text="原文"/></vertical>);
            ui.title.on("click", onTitle);"""
        entry.writeText(main)
        module.writeText(source)
        fun execute(request: JsonObject) = call(request) { McpStudioProject.execute(temp.root, it) }
        val scan = execute(args("project_scan"))
        assertFalse(scan["executed"].asBoolean)
        val item = scan.getAsJsonArray("layouts").single().asJsonObject
        assertTrue(item["path"].asString.endsWith("panel.js"))
        val layoutId = item["layoutId"].asString
        val draft = execute(args("project_import", "layoutId" to layoutId))
        assertEquals(com.jdkshen.aijspro.ui.editor.NativeLayoutFiles.sha(source),draft["sha256"].asString)
        val document = draft.getAsJsonObject("document")
        assertEquals(2, document["version"].asInt)
        assertTrue(document.toString().contains("原文"))
        val update = args("project_rewrite", "layoutId" to layoutId,
            "document" to document.toString().replace("原文","新文"), "limit" to 32)
        val copy = StringBuilder()
        while (true) {
            val page = execute(update)
            assertEquals(draft["sha256"], page["sha256"])
            assertFalse(page["written"].asBoolean)
            val part = page["code"].asString
            assertTrue(part.isNotEmpty())
            copy.append(part)
            assertTrue(copy.length <= source.length)
            if (page["nextOffset"].isJsonNull) break
            assertEquals(copy.length, page["nextOffset"].asInt)
            update.addProperty("offset", copy.length)
        }
        assertEquals(source.replace("原文","新文"), copy.toString())
        assertEquals(main, entry.readText())
        assertEquals(source, module.readText())
        module.appendText("\n// 外部编辑")
        assertThrows(IllegalArgumentException::class.java) { execute(update) }
        assertEquals(source + "\n// 外部编辑", module.readText())
    }
}
