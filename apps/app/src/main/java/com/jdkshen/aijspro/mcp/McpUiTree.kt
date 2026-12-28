package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Bounded, detached snapshot. No accessibility handles are retained in a tool result. */
internal object McpUiTree {
    interface Node : AutoCloseable {
        fun attributes(): Map<String, String>
        val childCount: Int
        fun child(index: Int): Node?
    }

    fun capture(root: Node, maxNodes: Int = 3000, maxDepth: Int = 64,
                timeoutMillis: Int = 3000, now: () -> Long = { System.nanoTime() / 1_000_000 },
                includeXml: Boolean = true, snapshotByteLimit: Int? = null,
                captureAttrs: Set<String>? = null): JsonObject {
        require(maxNodes in 1..10000 && maxDepth in 0..128 && timeoutMillis in 100..15000)
        val started = now()
        val nodes = JsonArray()
        val xml = if (includeXml) StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<hierarchy>") else null
        var reason = ""
        var slots = 0
        var remainingSnapshotBytes = snapshotByteLimit?.minus(2)
        var readable = false
        fun visit(node: Node, index: Int, parent: Int, depth: Int) {
            node.use {
                if (nodes.size() >= maxNodes) { reason = "maxNodes"; return }
                if (now() - started >= timeoutMillis) { reason = "timeout"; return }
                val attributes = node.attributes()
                val id = nodes.size()
                val children = node.childCount
                readable = readable || children > 0 || listOf("text", "content-desc").any {
                    !attributes[it].isNullOrBlank()
                } || listOf("clickable", "long-clickable", "scrollable", "editable").any {
                    attributes[it] == "true"
                }
                val row = JsonObject().apply {
                    addProperty("nodeId", id); addProperty("parentId", parent)
                    addProperty("index", index); addProperty("depth", depth)
                    addProperty("childCount", children)
                    // A paged projection should only charge the fields kept in the snapshot.
                    // Readability above and XML below still use the original attributes.
                    add("attributes", JsonObject().apply {
                        for ((key, value) in attributes) {
                            if (captureAttrs == null || key in captureAttrs) addProperty(key, value)
                        }
                    })
                }
                remainingSnapshotBytes?.let { remaining ->
                    val rowBytes = row.toString().toByteArray(Charsets.UTF_8).size + if (nodes.size() == 0) 0 else 1
                    if (rowBytes > remaining) {
                        reason = "snapshotBytes"
                        return
                    }
                    remainingSnapshotBytes = remaining - rowBytes
                }
                nodes.add(row)
                xml?.apply {
                    append("<node index=\"").append(index).append('"')
                    attributes.forEach { (key, value) ->
                        append(' ').append(key).append("=\"").append(escapeXml(value)).append('"')
                    }
                    append('>')
                }
                if (children > 0 && depth >= maxDepth) reason = "maxDepth"
                else for (i in 0 until children) {
                    if (reason == "snapshotBytes") break
                    if (nodes.size() >= maxNodes || ++slots > maxNodes * 2) { reason = "maxNodes"; break }
                    if (now() - started >= timeoutMillis) { reason = "timeout"; break }
                    val child = node.child(i) ?: continue
                    visit(child, i, id, depth + 1)
                }
                xml?.append("</node>")
            }
        }
        visit(root, 0, -1, 0)
        xml?.append("</hierarchy>")
        return JsonObject().apply {
            addProperty("success", readable); addProperty("readable", readable)
            addProperty("status", if (readable) "SUCCESS" else "EMPTY_TREE")
            addProperty("nodeCount", nodes.size()); if (xml != null) addProperty("xml", xml.toString())
            add("nodes", nodes); addProperty("truncated", reason.isNotEmpty())
            if (reason.isNotEmpty()) addProperty("truncationReason", reason)
            addProperty("elapsedMs", now() - started)
        }
    }

    private val compactAttributes = setOf("text", "content-desc", "resource-id", "class", "package", "bounds",
        "clickable", "long-clickable", "scrollable", "editable", "checked", "selected", "focused")

    /** Projection leaves node identities and their parent chain intact. Class matches retain ancestors. */
    fun project(result: JsonObject, attrs: Set<String>?, classes: Set<String>?, fullAttributes: Boolean): JsonObject {
        val original = result.getAsJsonArray("nodes") ?: return result
        val rows = original.map { it.asJsonObject }
        val keep = HashSet<Int>()
        if (!classes.isNullOrEmpty()) {
            val byId = rows.associateBy { it.get("nodeId").asInt }
            for (row in rows) if (row.getAsJsonObject("attributes").get("class")?.asString in classes) {
                row.addProperty("classMatch", true)
                var current: JsonObject? = row
                while (current != null && keep.add(current.get("nodeId").asInt)) {
                    current = byId[current.get("parentId").asInt]
                }
            }
        }
        val selected = JsonArray()
        for (row in rows) {
            if (!classes.isNullOrEmpty() && row.get("nodeId").asInt !in keep) continue
            if (!classes.isNullOrEmpty() && !row.has("classMatch")) row.addProperty("classMatch", false)
            val attributes = row.getAsJsonObject("attributes")
            val allowed = attrs ?: if (fullAttributes) null else compactAttributes
            if (allowed != null) attributes.keySet().toList().filter { it !in allowed }.forEach(attributes::remove)
            selected.add(row)
        }
        result.addProperty("scannedNodeCount", original.size())
        result.addProperty("nodeCount", selected.size())
        result.addProperty("attributeMode", if (attrs != null) "selected" else if (fullAttributes) "full" else "compact")
        result.add("nodes", selected)
        return result
    }

    /** Take a UTF-8-bounded preorder prefix so included nodes still have their ancestors. */
    fun limitNodeBytes(result: JsonObject, maxBytes: Int) {
        val nodes = result.getAsJsonArray("nodes")
        val retained = JsonArray()
        var bytes = 2 // The array brackets are part of the budget.
        for (node in nodes) {
            val cost = node.toString().toByteArray(Charsets.UTF_8).size + if (retained.size() == 0) 0 else 1
            if (bytes + cost > maxBytes) break
            bytes += cost
            retained.add(node)
        }
        val truncated = retained.size() < nodes.size()
        result.addProperty("nodeByteLimit", maxBytes)
        result.addProperty("nodeBytes", bytes)
        result.addProperty("nodePayloadTruncated", truncated)
        if (truncated) {
            result.add("nodes", retained)
            result.addProperty("nodeCount", retained.size())
            result.addProperty("truncated", true)
            if (!result.has("truncationReason")) result.addProperty("truncationReason", "maxBytes")
        }
    }

    private fun escapeXml(value: String): String = buildString {
        value.codePoints().forEach { cp ->
            when (cp) {
                38 -> append("&amp;")
                60 -> append("&lt;")
                62 -> append("&gt;")
                34 -> append("&quot;")
                10 -> append("&#10;")
                13 -> append("&#13;")
                9 -> append("&#9;")
                in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(cp)
            }
        }
    }
}
