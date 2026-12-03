package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** Keyset cursor over the retained MCP tasks. New tasks cannot shift a continuation page. */
internal class McpExecutionPages(private val generation: String = UUID.randomUUID().toString()) {
    companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
    }

    fun <T> page(
        records: Collection<T>,
        offset: Int,
        limit: Int,
        cursor: String?,
        sequence: (T) -> Int,
        describe: (T) -> JsonObject,
    ): JsonObject {
        require(offset >= 0) { "offset 不能为负数" }
        require(limit in 1..MAX_LIMIT) { "limit 必须在 1..$MAX_LIMIT 之间" }
        require(cursor == null || offset == 0) { "使用 cursor 时请省略 offset" }
        val before = cursor?.let(::decodeCursor)
        val ordered = records.asSequence()
            .filter { record -> before == null || sequence(record) < before }
            .sortedByDescending(sequence).toList()
        val start = offset.coerceAtMost(ordered.size)
        val end = minOf(start + limit, ordered.size)
        return JsonObject().apply {
            add("items", JsonArray().apply { for (index in start until end) add(describe(ordered[index])) })
            addProperty("total", records.size)
            addProperty("hasMore", end < ordered.size)
            if (cursor == null) {
                addProperty("offset", start)
                addProperty("nextOffset", end)
            }
            if (end < ordered.size) addProperty("nextCursor", "runs1:$generation:${sequence(ordered[end - 1])}")
        }
    }

    private fun decodeCursor(cursor: String): Int {
        val prefix = "runs1:$generation:"
        require(cursor.startsWith(prefix) && cursor.length <= prefix.length + 10) {
            "任务游标无效或服务已重启，请重新获取第一页"
        }
        return cursor.substring(prefix.length).toIntOrNull()?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("任务游标无效，请重新获取第一页")
    }
}
