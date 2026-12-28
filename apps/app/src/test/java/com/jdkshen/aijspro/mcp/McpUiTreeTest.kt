package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class McpUiTreeTest {
    private class Node(val text: String = "", val children: List<Node> = emptyList()) : McpUiTree.Node {
        var closed = 0
        override val childCount get() = children.size
        override fun attributes() = mapOf("text" to text, "class" to "android.view.View")
        override fun child(index: Int) = children[index]
        override fun close() { closed++ }
    }
    @Test fun pagedProjectionChargesOnlyRequestedAttributesAndStillBoundsTheResult() {
        fun sample() = Node("长".repeat(1200), listOf(Node("tail")))
        val full = McpUiTree.capture(sample(), includeXml = false, snapshotByteLimit = 512)
        assertEquals("snapshotBytes", full["truncationReason"].asString)
        val selected = McpUiTree.capture(sample(), includeXml = false, snapshotByteLimit = 512,
            captureAttrs = setOf("class"))
        assertFalse(selected["truncated"].asBoolean)
        assertTrue(selected["readable"].asBoolean)
        assertEquals(2, selected["nodeCount"].asInt)
        assertEquals(setOf("class"), selected.getAsJsonArray("nodes")[0].asJsonObject
            .getAsJsonObject("attributes").keySet())
        val large = McpUiTree.capture(sample(), includeXml = false, snapshotByteLimit = 512,
            captureAttrs = setOf("text"))
        assertTrue(large["truncated"].asBoolean)
    }

    @Test fun emitsValidXmlAndDetachedParentLinks() {
        val text = "中文 & < \"\n😀\u0001"
        val child = Node(text)
        val root = Node(children = listOf(child))
        val result = McpUiTree.capture(root)
        val xml = result.get("xml").asString
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        assertEquals(text.replace("\u0001", ""), document.getElementsByTagName("node").item(1).attributes.getNamedItem("text").nodeValue)
        assertEquals(2, result.get("nodeCount").asInt)
        assertEquals(0, result.getAsJsonArray("nodes")[1].asJsonObject.get("parentId").asInt)
        assertEquals(1, root.closed); assertEquals(1, child.closed)
        assertTrue(result.get("readable").asBoolean)
    }
    @Test fun enforcesNodeAndDepthBudgets() {
        val root = Node(children = List(10) { Node("$it") })
        val result = McpUiTree.capture(root, maxNodes = 3)
        assertEquals(3, result.get("nodeCount").asInt)
        assertEquals("maxNodes", result.get("truncationReason").asString)
        assertEquals(0, root.children[2].closed)
        val deep = McpUiTree.capture(Node(children = listOf(Node("hidden"))), maxDepth = 0)
        assertEquals(1, deep.get("nodeCount").asInt)
        assertEquals("maxDepth", deep.get("truncationReason").asString)
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(result.get("xml").asString.byteInputStream())
    }
    @Test fun exposesEmptyShellAndTimeoutInsteadOfPretendingReadable() {
        assertFalse(McpUiTree.capture(Node()).get("readable").asBoolean)
        var time = 0L
        val root = Node("text")
        val result = McpUiTree.capture(root, timeoutMillis = 100, now = { time.also { time += 150 } })
        assertEquals(0, result.get("nodeCount").asInt)
        assertEquals("timeout", result.get("truncationReason").asString)
        assertEquals(1, root.closed)
    }

    @Test fun compactProjectionOmitsXmlAndPreservesFilteredParentLinks() {
        val child = Node("match")
        val root = Node(children = listOf(child, Node("other")))
        val result = McpUiTree.capture(root, includeXml = false)
        assertFalse(result.has("xml"))
        // Fixture classes are all View: selecting a missing class really returns no nodes.
        McpUiTree.project(result, setOf("text"), setOf("android.widget.Button"), false)
        assertEquals(3, result.get("scannedNodeCount").asInt)
        assertEquals(0, result.get("nodeCount").asInt)
        assertTrue(result.get("readable").asBoolean)
        val filtered = McpUiTree.project(McpUiTree.capture(Node(children=listOf(Node("keep"))), includeXml=false),
            setOf("text"), setOf("android.view.View"), false)
        val rows = filtered.getAsJsonArray("nodes")
        assertEquals(2, rows.size())
        assertEquals(0, rows[1].asJsonObject.get("parentId").asInt)
        assertEquals(setOf("text"), rows[1].asJsonObject.getAsJsonObject("attributes").keySet())
        assertEquals(1, root.closed); assertEquals(1, child.closed)
    }

    @Test fun byteBudgetKeepsCompleteUnicodeNodesAndPreservesTheExistingXml() {
        val root = Node("root", listOf(Node("中文😀"), Node("more".repeat(150))))
        val result = McpUiTree.project(McpUiTree.capture(root), setOf("text"), null, false)
        val xml = result.get("xml").asString
        val nodes = result.getAsJsonArray("nodes")
        val byteBudget = nodes[0].toString().toByteArray(Charsets.UTF_8).size +
            nodes[1].toString().toByteArray(Charsets.UTF_8).size + 3
        McpUiTree.limitNodeBytes(result, byteBudget)
        val retained = result.getAsJsonArray("nodes")
        assertEquals(byteBudget, retained.toString().toByteArray(Charsets.UTF_8).size)
        assertEquals(byteBudget, result.get("nodeBytes").asInt)
        assertEquals(2, result.get("nodeCount").asInt)
        assertEquals(3, result.get("scannedNodeCount").asInt)
        assertEquals(0, retained[1].asJsonObject.get("parentId").asInt)
        assertEquals("中文😀", retained[1].asJsonObject.getAsJsonObject("attributes").get("text").asString)
        assertTrue(result.get("truncated").asBoolean)
        assertTrue(result.get("nodePayloadTruncated").asBoolean)
        assertEquals("maxBytes", result.get("truncationReason").asString)
        assertEquals(xml, result.get("xml").asString)
    }

    @Test fun byteLimitDoesNotReplaceEarlierTraversalTruncationReason() {
        val root = Node("界".repeat(1000), listOf(Node("hidden")))
        val result = McpUiTree.capture(root, maxDepth = 0, includeXml = false)
        McpUiTree.limitNodeBytes(result, 1024)
        assertEquals(0, result.get("nodeCount").asInt)
        assertEquals(2, result.get("nodeBytes").asInt)
        assertTrue(result.get("nodePayloadTruncated").asBoolean)
        assertEquals("maxDepth", result.get("truncationReason").asString)
    }
}
