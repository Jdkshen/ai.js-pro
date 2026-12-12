package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpUiSnapshotPagesTest {
    private fun layout(count: Int, text: String = "screen"): JsonObject = JsonObject().apply {
        addProperty("success", true)
        addProperty("windowId", 17)
        addProperty("displayId", 9)
        addProperty("scannedNodeCount", count + 12)
        add("nodes", JsonArray().apply {
            repeat(count) { index ->
                add(JsonObject().apply {
                    addProperty("nodeId", index)
                    addProperty("parentId", if (index == 0) -1 else 0)
                    addProperty("text", "$text$index")
                })
            }
        })
    }

    private fun ids(page: JsonObject) = page.getAsJsonArray("nodes").map { it.asJsonObject.get("nodeId").asInt }

    private fun expectFailure(code: String, action: () -> Unit) {
        try {
            action()
            fail("Expected $code")
        } catch (error: McpUiWindowException) {
            assertEquals(code, error.code)
        }
    }

    @Test
    fun pagesRetainSnapshotOrderingAndNeverReadMutatedInputs() {
        val pages = McpUiSnapshotPages { 0L }
        val original = layout(5)
        val first = pages.first(original, pageSize = 2)
        val cursor = first.get("nextCursor").asString
        original.getAsJsonArray("nodes")[2].asJsonObject.addProperty("text", "changed")
        val second = pages.next(cursor)
        second.getAsJsonArray("nodes")[0].asJsonObject.addProperty("text", "tampered")
        val repeated = pages.next(cursor)
        val last = pages.next(repeated.get("nextCursor").asString)

        assertEquals(listOf(0, 1), ids(first))
        assertEquals(listOf(2, 3), ids(second))
        assertEquals("screen2", repeated.getAsJsonArray("nodes")[0].asJsonObject.get("text").asString)
        assertEquals(0, repeated.getAsJsonArray("nodes")[0].asJsonObject.get("parentId").asInt)
        assertEquals(listOf(4), ids(last))
        assertEquals(first.get("snapshotId"), last.get("snapshotId"))
        assertEquals(17, last.get("windowId").asInt)
        assertEquals(9, last.get("displayId").asInt)
        assertEquals(17, last.get("scannedNodeCount").asInt)
        assertFalse(last.get("hasMore").asBoolean)
        assertFalse(last.has("nextCursor"))
    }

    @Test
    fun everyPageFitsItsUtf8StructuredBudgetAndKeepsCaptureTruncation() {
        val pages = McpUiSnapshotPages { 0L }
        val tree = layout(6, "界".repeat(125)).apply {
            addProperty("truncated", true)
            addProperty("truncationReason", "snapshotBytes")
        }
        var page = pages.first(tree, pageSize = 5, maxBytes = 1024)
        val seen = mutableListOf<Int>()
        while (true) {
            assertTrue(page.toString().toByteArray(Charsets.UTF_8).size <= 1024)
            assertTrue(page.get("snapshotTruncated").asBoolean)
            assertEquals("snapshotBytes", page.get("snapshotTruncationReason").asString)
            val ids = ids(page)
            assertTrue(ids.isNotEmpty())
            seen.addAll(ids)
            if (!page.get("hasMore").asBoolean) break
            page = pages.next(page.get("nextCursor").asString)
        }
        assertEquals((0..5).toList(), seen)
        expectFailure("UI_SNAPSHOT_PAGE_TOO_SMALL") {
            pages.first(layout(2, "界".repeat(400)), pageSize = 2, maxBytes = 1024)
        }
    }

    @Test
    fun cursorExpiresAndCannotJumpToAnUnissuedOffset() {
        var time = 0L
        val pages = McpUiSnapshotPages { time }
        val first = pages.first(layout(4), pageSize = 1)
        val cursor = first.get("nextCursor").asString
        expectFailure("UI_SNAPSHOT_CURSOR_INVALID") { pages.next(cursor.substringBeforeLast(':') + ":3") }
        expectFailure("UI_SNAPSHOT_CURSOR_INVALID") { pages.next("other:cursor") }
        time += McpUiSnapshotPages.SNAPSHOT_TTL_MS
        expectFailure("UI_SNAPSHOT_EXPIRED") { pages.next(cursor) }
    }

    @Test
    fun oldSnapshotsAreEvictedWhenTheCacheFills() {
        val pages = McpUiSnapshotPages { 0L }
        val firstCursor = pages.first(layout(2), pageSize = 1).get("nextCursor").asString
        repeat(3) { pages.first(layout(2), pageSize = 1) }
        expectFailure("UI_SNAPSHOT_EXPIRED") { pages.next(firstCursor) }
    }
}
