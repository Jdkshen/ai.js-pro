package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** A forward-only page from the retained log buffer, bounded by rows and text size. */
internal class McpLogPage(rows: List<JsonObject>, afterId: Int, limit: Int, maxChars: Int) {
    val items = mutableListOf<JsonObject>()
    val oldestId = rows.firstOrNull()?.get("id")?.asInt
    var nextAfterId = afterId
        private set
    var hasMore = false
        private set
    var truncatedRows = 0
        private set

    init {
        var remaining = maxChars
        for (row in rows) {
            val id = row.get("id").asInt
            if (id <= afterId) continue
            val text = row.get("content").asString
            if (items.size >= limit || (items.isNotEmpty() && text.length > remaining)) {
                hasMore = true
                break
            }
            val output = if (text.length <= remaining) row else {
                // An oversized row must advance the cursor, and a page must not split a surrogate pair.
                val end = if (remaining > 0 && Character.isHighSurrogate(text[remaining - 1])) remaining - 1 else remaining
                truncatedRows++
                row.deepCopy().apply {
                    addProperty("content", text.substring(0, end))
                    addProperty("truncated", true)
                }
            }
            remaining -= output.get("content").asString.length
            items.add(output)
            nextAfterId = id
        }
    }
}
