package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** Short-lived, detached UI trees. Pages never consult the live accessibility hierarchy. */
internal class McpUiSnapshotPages(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Row(val value: JsonObject, val bytes: Int)
    private data class Snapshot(
        val id: String,
        val createdAtMs: Long,
        val meta: JsonObject,
        val rows: List<Row>,
        val pageSize: Int,
        val maxBytes: Int,
        val issuedOffsets: MutableSet<Int> = mutableSetOf(),
    )

    private val snapshots = LinkedHashMap<String, Snapshot>(MAX_SNAPSHOTS, 0.75f, true)

    @Synchronized
    fun first(layout: JsonObject, pageSize: Int, maxBytes: Int = DEFAULT_PAGE_BYTES): JsonObject {
        requirePageOptions(pageSize, maxBytes)
        val meta = JsonObject().apply {
            for (key in listOf("success", "readable", "status", "windowId", "displayId", "packageName",
                "scannedNodeCount", "attributeMode", "elapsedMs")) {
                layout.get(key)?.let { add(key, it.deepCopy()) }
            }
            val truncated = layout.get("truncated")?.asBoolean == true
            addProperty("snapshotTruncated", truncated)
            layout.get("truncationReason")?.let { add("snapshotTruncationReason", it.deepCopy()) }
        }
        val rows = layout.getAsJsonArray("nodes").map {
            val value = it.asJsonObject.deepCopy()
            Row(value, utf8Size(value))
        }
        val now = nowMs()
        purge(now)
        val snapshot = Snapshot(UUID.randomUUID().toString(), now, meta, rows, pageSize, maxBytes)
        // Check the largest row before issuing any cursor so a later page cannot get stuck.
        val widestHeader = pageHeader(snapshot, rows.size).apply {
            addProperty("nodeCount", minOf(pageSize, rows.size))
            addProperty("hasMore", false)
            addProperty("nextCursor", cursor(snapshot, rows.size))
        }
        val required = utf8Size(widestHeader) + (rows.maxOfOrNull(Row::bytes) ?: 0)
        if (required > maxBytes) {
            throw McpUiWindowException("UI_SNAPSHOT_PAGE_TOO_SMALL",
                "maxBytes 无法容纳单个节点和分页元数据，需要至少 $required 字节。请增大预算或减少节点字段")
        }
        val first = page(snapshot, 0, now)
        if (first.get("hasMore").asBoolean) {
            while (snapshots.size >= MAX_SNAPSHOTS) snapshots.remove(snapshots.keys.first())
            snapshots[snapshot.id] = snapshot
        }
        return first
    }

    @Synchronized
    fun next(value: String): JsonObject {
        val parts = CURSOR.matchEntire(value)?.groupValues
            ?: throw McpUiWindowException("UI_SNAPSHOT_CURSOR_INVALID", "布局快照游标格式无效")
        val offset = parts[2].toInt()
        val now = nowMs()
        purge(now)
        val snapshot = snapshots[parts[1]]
            ?: throw McpUiWindowException("UI_SNAPSHOT_EXPIRED", "布局快照已过期、被淘汰或服务已重启，请重新请求第一页")
        if (offset !in snapshot.issuedOffsets) {
            throw McpUiWindowException("UI_SNAPSHOT_CURSOR_INVALID", "布局快照未签发此分页位置")
        }
        return page(snapshot, offset, now)
    }

    private fun page(snapshot: Snapshot, offset: Int, now: Long): JsonObject {
        val header = pageHeader(snapshot, offset)
        val rows = JsonArray()
        var end = offset
        var rowsBytes = 0
        while (end < snapshot.rows.size && rows.size() < snapshot.pageSize) {
            val row = snapshot.rows[end]
            val nextBytes = rowsBytes + row.bytes + if (rows.size() == 0) 0 else 1
            writePageState(header, snapshot, offset, end + 1)
            if (utf8Size(header) + nextBytes > snapshot.maxBytes) break
            rows.add(row.value.deepCopy())
            rowsBytes = nextBytes
            end++
        }
        writePageState(header, snapshot, offset, end)
        header.add("nodes", rows)
        header.addProperty("snapshotExpiresInMs", SNAPSHOT_TTL_MS - (now - snapshot.createdAtMs))
        if (end < snapshot.rows.size) snapshot.issuedOffsets.add(end)
        return header
    }

    private fun pageHeader(snapshot: Snapshot, offset: Int) = snapshot.meta.deepCopy().apply {
        addProperty("snapshotId", snapshot.id)
        addProperty("snapshotNodeCount", snapshot.rows.size)
        addProperty("pageOffset", offset)
        addProperty("pageSize", snapshot.pageSize)
        addProperty("pageByteLimit", snapshot.maxBytes)
        // Use a fixed width for page planning so expiry countdown cannot move a page boundary.
        addProperty("snapshotExpiresInMs", SNAPSHOT_TTL_MS)
        add("nodes", JsonArray())
    }

    private fun writePageState(output: JsonObject, snapshot: Snapshot, offset: Int, end: Int) {
        val more = end < snapshot.rows.size
        output.addProperty("nodeCount", end - offset)
        output.addProperty("hasMore", more)
        if (more) output.addProperty("nextCursor", cursor(snapshot, end))
        else output.remove("nextCursor")
    }

    private fun purge(now: Long) {
        snapshots.entries.removeIf { now - it.value.createdAtMs >= SNAPSHOT_TTL_MS }
    }

    private fun cursor(snapshot: Snapshot, offset: Int) = "uitree1:${snapshot.id}:$offset"
    private fun utf8Size(value: JsonObject) = value.toString().toByteArray(Charsets.UTF_8).size

    companion object {
        const val DEFAULT_PAGE_BYTES = 24 * 1024
        const val MAX_CAPTURE_BYTES = 1024 * 1024
        const val SNAPSHOT_TTL_MS = 60_000L
        private const val MAX_SNAPSHOTS = 3
        private val CURSOR = Regex("uitree1:([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}):([1-9][0-9]{0,4})")

        fun requirePageOptions(pageSize: Int, maxBytes: Int) {
            if (pageSize !in 1..200) throw McpUiWindowException("INVALID_TOOL_ARGS", "pageSize 必须在 1～200 之间")
            if (maxBytes !in 1024..262144) throw McpUiWindowException("INVALID_TOOL_ARGS", "maxBytes 必须在 1024～262144 之间")
        }
    }
}
