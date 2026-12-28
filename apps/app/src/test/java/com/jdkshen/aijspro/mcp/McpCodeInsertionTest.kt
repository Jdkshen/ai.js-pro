package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpCodeInsertionTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun patch(original: String, mode: String, line: Int?, write: String): String {
        val args = ToolkitIo.json("mode" to mode, "writeText" to write)
        line?.let { args.addProperty("startLine", it) }
        return McpWorkspaceEdits.patch(original.encodeToByteArray(), args).decodeToString()
    }

    @Test fun preservesBomAndMixedEndingsAndDoesNotDuplicateTheDelimiter() {
        val original = "\uFEFF\"quickjs\";\r\n中文\n😀"
        assertEquals("\uFEFF\"quickjs\";\r\n1\r\n2\r\n中文\n😀",
            patch(original, "insert_after_line", 1, "1\n2\n"))
        assertEquals("\uFEFF\"quickjs\";\r\n1\n2\n中文\n😀",
            patch(original, "insert_before_line", 2, "1\r\n2"))
        assertEquals(original + "\n结束", patch(original, "insert_after_line", 3, "结束\r\n"))
        assertEquals("A\rB\rC\r", patch("A\rC\r", "insert_after_line", 1, "B"))
        assertEquals("A\r\nB\r\n", patch("A\r\n", "insert_after_line", 1, "B"))
        assertEquals("\uFEFF一", patch("\uFEFF", "insert_before_line", 1, "一"))
        assertEquals("a\n\nb", patch("a\nb", "insert_before_line", 2, "\n"))
    }

    @Test fun literalEndsAndExistingAnchorInserts() {
        assertEquals("\uFEFF前\n原\r\n", patch("\uFEFF原\r\n", "prepend", null, "前\n"))
        assertEquals("原\r\n后", patch("原\r\n", "append", null, "后"))
        assertEquals("x", patch("", "append", null, "x"))
        val change = ToolkitIo.json("mode" to "insert_after_match", "matchText" to "ab\ncd","writeText" to "\n新")
        assertEquals("ab\r\ncd\r\n新", McpWorkspaceEdits.patch("ab\r\ncd".encodeToByteArray(),change).decodeToString())
    }

    @Test fun rejectsAmbiguousAndMissingPositions() {
        val base = ToolkitIo.json("mode" to "insert_after_line", "writeText" to "test", "startLine" to 1)
        for (bad in listOf(0, -1, 2, 1.2, "1", true)) {
            val change = ToolkitIo.json("mode" to "insert_after_line","startLine" to bad,"writeText" to "test")
            assertThrows(IllegalArgumentException::class.java) { McpWorkspaceEdits.patch("abc\n".encodeToByteArray(), change) }
        }
        for (bad in listOf(base.deepCopy().apply { remove("startLine") },base.deepCopy().apply { addProperty("endLine",1) },
            base.deepCopy().apply { addProperty("mode","append") },base.deepCopy().apply { addProperty("matchText","abc") },
            base.deepCopy().apply { addProperty("writeText","") })) {
            assertThrows(IllegalArgumentException::class.java) { McpWorkspaceEdits.patch("abc".encodeToByteArray(), bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { McpWorkspaceEdits.patch(byteArrayOf(),base) }
    }

    @Test fun nodeModulesStageTogetherAndStaleBatchNeverAppliesPartially() {
        val root = tmp.newFolder("root")
        val module = root.resolve("lib").apply { mkdir() }
        val store = McpWorkspaceStore.forTesting(tmp.newFolder("workspace"),root)
        val files = listOf("a.mjs","b.cjs").map { module.resolve(it).apply { writeText("start\nend") } }
        val ws = store.open("lib")
        val changes = JsonArray()
        files.forEach {
            changes.add(ToolkitIo.json("op" to "edit","path" to it.name,"mode" to "insert_before_line",
                "startLine" to 2,"writeText" to "middle","expectedFileRevision" to ToolkitIo.version(it.readBytes())))
        }
        val invalid = changes.deepCopy().apply { get(1).asJsonObject.addProperty("startLine", 99) }
        assertThrows(McpWorkspaceStore.BatchConflict::class.java) { store.stage(ws.id,ws.stagedRevision,invalid) }
        assertEquals("start\nend",store.read(ws.id,files.first().name).decodeToString())
        val staged = store.stage(ws.id,ws.stagedRevision,changes)
        assertThrows(McpWorkspaceStore.BatchConflict::class.java) { store.stage(ws.id,staged.stagedRevision,changes) }
        assertTrue(files.all { it.readText()=="start\nend" })
        store.applyAuthorized(ws.id,staged.stagedRevision)
        assertTrue(files.all { it.readText()=="start\nmiddle\nend" })
        store.rollbackConfirmed(ws.id)
        assertTrue(files.all { it.readText()=="start\nend" })
    }

    @Test fun bothWorkspaceSchemasDescribeTheSameLineModes() {
        val single = McpToolSchema.workspaceEditSchema().getAsJsonObject("properties")
        val batch = McpToolSchema.workspaceBatchSchema().getAsJsonObject("properties").getAsJsonObject("files")
            .getAsJsonObject("items").getAsJsonObject("properties")
        assertEquals(single["mode"], batch["mode"])
        val modes = single.getAsJsonObject("mode").getAsJsonArray("enum").map { it.asString }
        assertTrue(modes.containsAll(McpCodeInsertion.modes))
        assertEquals(1,batch.getAsJsonObject("startLine")["minimum"].asInt)
    }
}
