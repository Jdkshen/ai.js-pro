package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

class McpWorkspaceFusionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scripts by lazy { tmp.newFolder("scripts") }
    private val storage by lazy { tmp.newFolder("workspaces") }
    private val store by lazy { McpWorkspaceStore.forTesting(storage,scripts) }
    private fun fixture(name: String, text: String) = File(scripts,name).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun entry(path: String, file: File?, new: String) = ToolkitIo.json("path" to path,
        "expectedFileRevision" to (file?.readBytes()?.let { ToolkitIo.version(it) } ?: "<missing>"), "content" to new)
    private fun many(vararg ops: JsonObject) = JsonArray().apply { ops.forEach { add(it) } }

    @Test fun findsLateEditAndRejectsStaleApply() {
        val body = (1..1600).joinToString("\n") { "// L$it" }
        val target = fixture("main.js",body)
        val ws = store.open("main.js")
        val a = store.write(ws.id,"main.js",body.replace("L1500","new").toByteArray(),ws.stagedRevision)
        val page = store.diffPage(ws.id,a.stagedRevision,null,true)
        val f = page["files"].asJsonArray[0].asJsonObject
        assertEquals(1,f["additions"].asInt); assertEquals(1,f["deletions"].asInt)
        assertTrue(page.toString().contains("\"newLine\":1500"))
        assertTrue(store.diff(ws.id).contains("+// new"))
        val b = store.write(ws.id,"main.js","B".toByteArray(),a.stagedRevision)
        assertTrue(runCatching { store.applyAuthorized(ws.id,a.stagedRevision) }.exceptionOrNull()!!.message!!.contains("STAGED_REVISION_CONFLICT"))
        assertEquals(body,target.readText())
        val request = store.requestApply(ws.id,b.stagedRevision)
        val cancelled = store.cancelChecked(ws.id,request.stagedRevision)
        assertTrue(runCatching { store.cancelChecked(ws.id,request.stagedRevision) }.isFailure)
        assertEquals("OPEN",cancelled.state)
        store.review(ws.id,cancelled.stagedRevision,"apply")
        assertEquals("B",target.readText())
    }
    @Test fun paginatesLongLinesAndChecksCursor() {
        val text = "a😀中".repeat(25000)
        fixture("a.js","old")
        val ws = store.open("a.js")
        store.write(ws.id,"a.js",text.toByteArray())
        var cursor: String? = null
        var old = ""
        val result = StringBuilder()
        do {
            val page = store.diffPage(ws.id,null,cursor,true)
            val rows = page["files"].asJsonArray[0].asJsonObject["lines"].asJsonArray
            for (r in rows) if (r.asJsonObject["kind"].asString=="add") {
                val part = r.asJsonObject["text"].asString
                assertEquals(part,part.toByteArray().decodeToString()); result.append(part)
            }
            cursor = page["nextCursor"]?.asString
            if (cursor != null) old = cursor
        } while (cursor != null)
        assertEquals(text,result.toString()); assertTrue(old.isNotEmpty())
        store.write(ws.id,"a.js","z".toByteArray())
        assertTrue(runCatching { store.diffPage(ws.id,null,old,true) }.isFailure)
    }

    @Test fun batchRejectsDuplicateAndStaleFileAndOnlyCommitsChanges() {
        val a = fixture("project/a.js","A")
        val b = fixture("project/b.js","B")
        val untouched = fixture("project/c.js","C")
        val ws = store.open("project")
        val op = entry("a.js",a,"new")
        for (bad in listOf(entry("./a.js",a,"oops"),entry("b.js",null,"oops"),entry("../d.js",null,"oops"))) {
            val err = runCatching { store.stage(ws.id,ws.stagedRevision,many(op,bad)) }.exceptionOrNull()
            assertTrue(err is McpWorkspaceStore.BatchConflict)
            assertEquals(ws.stagedRevision,store.readSnapshot(ws.id,"a.js").first)
            assertEquals("A",String(store.read(ws.id,"a.js")))
        }
        val next = store.stage(ws.id,ws.stagedRevision,many(op,entry("b.js",b,"").apply { addProperty("op","delete") },
            entry("new.js",null,""),entry("dir/new.json",null,"{}")))
        assertEquals(4,next.changedFiles)
        untouched.writeText("manual")
        untouched.setLastModified(1234567800000L)
        val mtime = untouched.lastModified()
        store.applyAuthorized(ws.id,next.stagedRevision)
        assertEquals("new",a.readText()); assertFalse(b.exists()); assertTrue(File(scripts,"project/new.js").isFile)
        store.rollbackConfirmed(ws.id)
        assertEquals("A",a.readText()); assertEquals("B",b.readText()); assertFalse(File(scripts,"project/new.js").exists())
        assertEquals("manual",untouched.readText()); assertEquals(mtime,untouched.lastModified())
    }

    @Test fun utf8PatchesAndBoundedResnapshot() {
        val orig = "\uFEFF"+"🦊中文\r\n".repeat(30000)+"一\r\n二\r\n三"
        val target = fixture("main.js",orig)
        val ws = store.open("main.js")
        val op = entry("main.js",target,"").apply {
            addProperty("op","edit"); addProperty("mode","replace_lines"); addProperty("startLine",30001)
            addProperty("endLine",30003); addProperty("writeText","a\nb\nc")
        }
        store.stage(ws.id,ws.stagedRevision,many(op))
        assertEquals(orig.substringBeforeLast("一")+"a\r\nb\r\nc",String(store.read(ws.id,"main.js")))
        val edit = ToolkitIo.json("mode" to "replace_regex","matchText" to "二\\r?\\n三$","writeText" to "乙")
        assertEquals(orig.substringBeforeLast("二")+"乙",String(McpWorkspaceEdits.patch(orig.toByteArray(),edit)))
        edit.addProperty("matchText","中文")
        assertTrue(runCatching { McpWorkspaceEdits.patch(orig.toByteArray(),edit) }.isFailure)
        val root = fixture("next.js","small")
        val res = store.open("next.js")
        root.writeBytes(ByteArray(4194305))
        assertTrue(runCatching { store.open("next.js") }.isFailure)
        assertEquals("small",String(store.read(res.id,"next.js")))
    }

    @Test fun interruptedApplyRollsBackAndDoesNotOverwriteLaterSave() {
        val file = fixture("file.js","orig")
        val ws = store.open("file.js")
        store.write(ws.id,"file.js","after".toByteArray())
        store.applyAuthorized(ws.id)
        val metadata = File(storage,"${ws.id}/workspace.json")
        val m = JSONObject(metadata.readText()).put("state","OPEN")
        m.put("transaction", JSONObject().put("before",m.getJSONObject("originalHashes"))
            .put("after",m.getJSONObject("appliedHashes")).put("rollback",false))
        metadata.writeText(m.toString())
        assertEquals("OPEN",store.list().single().state); assertEquals("orig",file.readText())
        metadata.writeText(m.toString()); file.writeText("manual")
        assertEquals("RECOVERY_REQUIRED",store.list().single().state)
        assertEquals("manual",file.readText())
        assertEquals(0,store.purge(applied=true))
    }
    @Test fun serializationAndOperationRootIsolation() {
        fixture("main.js","x")
        val ws = store.open("main.js")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map { n -> pool.submit<Boolean> { runCatching {
                McpWorkspaceStore.forTesting(storage,scripts).write(ws.id,"main.js","$n".toByteArray(),ws.stagedRevision)
            }.isSuccess } }
            assertEquals(1,futures.count { it.get() })
        } finally { pool.shutdownNow() }
        val other = McpWorkspaceStore.forTesting(storage,tmp.newFolder("other"))
        assertTrue(other.list().isEmpty())
        assertTrue(runCatching { other.read(ws.id,"main.js") }.isFailure)
    }

    @Test fun missingStagedFileIsNotADeleteRequest() {
        val file = fixture("file.js","original")
        val ws = store.open("file.js")
        val draft = store.write(ws.id,"file.js","draft".toByteArray())
        val dir = File(storage,ws.id)
        val meta = JSONObject(File(dir,"workspace.json").readText())
        assertTrue(File(dir,meta.getString("workDir") + "/file.js").delete())
        assertTrue(runCatching { store.applyAuthorized(ws.id,draft.stagedRevision) }.isFailure)
        assertEquals("original",file.readText())
    }

    @Test fun libraryPrioritiesContinuationAndInstallIdentity() {
        val personal = tmp.newFolder("personal")
        val name = "aijs-ui"
        val q = ToolkitIo.json("name" to name)
        fun read() = McpSkillLibrary.query(scripts,personal,q,true)
        assertEquals("builtin",read()["source"].asString)
        val create = JSONObject().put("action","save").put("name",name).put("text","个人经验")
        McpSkillLibrary.local(personal,create)
        assertEquals("personal",read()["source"].asString)
        assertTrue(runCatching { McpSkillLibrary.local(personal,create) }.isFailure)
        val source = fixture("skills/$name/SKILL.md","a😀bc")
        fixture("docs/ignore.md","ignore")
        fixture("docs/hint.md","---\nname: hint\nskill: true\n---\n# hint")
        q.addProperty("maxChars",2)
        val first = read()
        assertEquals("project",first["source"].asString)
        q.add("expectedProjectId",first["projectId"]); q.add("source",first["source"])
        q.add("expectedSha256",first["sha256"]); q.add("offset",first["nextOffset"])
        assertEquals("😀",read()["text"].asString)
        source.writeText("x")
        assertTrue(runCatching { read() }.isFailure)
        assertEquals(2,McpSkillLibrary.query(scripts,personal,ToolkitIo.json("source" to "project"),false)["total"].asInt)
        assertEquals(McpDeviceIdentity.load(storage),McpDeviceIdentity.load(storage))
        assertNotEquals(McpDeviceIdentity.load(storage),McpDeviceIdentity.load(personal))
    }
}
