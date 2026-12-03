package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpExecutionPagesTest {
    private fun page(
        pager: McpExecutionPages, records: List<Int>, offset: Int = 0,
        limit: Int = 2, cursor: String? = null,
    ) = pager.page(records, offset, limit, cursor, { it }, { ToolkitIo.json("executionId" to "mcp-$it") })

    private fun ids(page: JsonObject) = page.getAsJsonArray("items").map { it.asJsonObject.get("executionId").asString }

    @Test fun cursorSurvivesNewRunsAndEvictionOfItsAnchor() {
        val pager = McpExecutionPages("this-instance")
        val first = page(pager, listOf(2, 5, 1, 4, 3))
        assertEquals(listOf("mcp-5", "mcp-4"), ids(first))
        assertTrue(first.get("hasMore").asBoolean)
        val cursor = first.get("nextCursor").asString
        val refreshed = listOf(8, 6, 5, 3, 2, 1)
        val second = page(pager, refreshed, cursor = cursor)
        assertEquals(listOf("mcp-3", "mcp-2"), ids(second))
        assertEquals(second, page(pager, refreshed, cursor = cursor))
        val last = page(pager, refreshed, cursor = second.get("nextCursor").asString)
        assertEquals(listOf("mcp-1"), ids(last))
        assertFalse(last.get("hasMore").asBoolean)
        assertFalse(last.has("nextCursor"))
    }

    @Test fun numericOffsetCanStartWithinTheCurrentList() {
        val result = page(McpExecutionPages("this-instance"), (1..55).toList(), offset = 30, limit = 20)
        assertEquals(55, result.get("total").asInt)
        assertEquals(30, result.get("offset").asInt)
        assertEquals(50, result.get("nextOffset").asInt)
        assertEquals((25 downTo 6).map { "mcp-$it" }, ids(result))
    }

    @Test(expected = IllegalArgumentException::class)
    fun cursorCannotBeReusedAfterServiceRestart() {
        val rows = listOf(4, 3, 2, 1)
        val cursor = page(McpExecutionPages("old-instance"), rows).get("nextCursor").asString
        page(McpExecutionPages("new-instance"), rows, cursor = cursor)
    }

    @Test(expected = IllegalArgumentException::class)
    fun pageCannotExceedTheSummaryLimit() {
        page(McpExecutionPages("this-instance"), (1..75).toList(), limit = 51)
    }
}
