package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jdkshen.aijspro.vd.VdHost
import com.stardust.app.GlobalAppContext

/** Keep accessibility in :script. Never move a task to display 0 to make it inspectable. */
internal object VdTreeActions {
    private val reader = VdTreeReader(
        VdHost::statusBinder,
        { request ->
            McpAutomationTransport.call(GlobalAppContext.get(), "get_ui_layout", request)
                .getAsJsonObject("structuredContent") ?: error("无障碍进程未返回布局")
        },
        { x, y, display -> VdHost.tap(x, y, display) },
    )

    fun tree(args: JsonObject) = reader.read(args, click = false)
    fun click(args: JsonObject) = reader.read(args, click = true)
}

/** All snapshots are detached. The only input operation is a display-bound tap. */
internal class VdTreeReader(
    private val status: () -> JsonObject,
    private val layout: (JsonObject) -> JsonObject,
    private val tap: (Int, Int, Int) -> JsonObject,
) {
    private data class Screen(val id: Int, val width: Int, val height: Int)
    private data class Window(val id: Int, val pkg: String, val layer: Int)
    private data class Node(
        val index: Int, val parent: Int, val id: String, val type: String,
        val text: String, val desc: String, val bounds: UiBounds,
        val clickable: Boolean, val enabled: Boolean,
    ) {
        fun json(withBounds: Boolean) = JsonObject().apply {
            addProperty("index", index)
            addProperty("parent", parent)
            addProperty("id", id)
            addProperty("class", type)
            addProperty("text", text.take(256))
            addProperty("desc", desc.take(256))
            addProperty("clickable", clickable)
            addProperty("enabled", enabled)
            if (withBounds) add("bounds", JsonArray().apply {
                add(bounds.left); add(bounds.top); add(bounds.width); add(bounds.height)
            })
        }
    }

    private class Failure(val code: String, message: String) : RuntimeException(message)
    private fun fail(code: String, why: String): Nothing = throw Failure(code, why)

    fun read(args: JsonObject, click: Boolean): JsonObject = try {
        run(args, click)
    } catch (e: Failure) {
        errorResult(e.code, e.message.orEmpty())
    } catch (e: Exception) {
        if (e is InterruptedException) Thread.currentThread().interrupt()
        errorResult("VD_TREE_FAILED", e.message ?: "读取虚拟屏节点失败")
    }

    private fun errorResult(code: String, message: String) = JsonObject().apply {
        addProperty("ok", false)
        addProperty("performed", false)
        addProperty("code", code)
        addProperty("error", message)
    }

    private fun run(args: JsonObject, click: Boolean): JsonObject {
        val requested = if (args.has("display")) args.integer("display") else null
        val max = if (args.has("maxNodes")) args.integer("maxNodes") else 80
        if (max !in 1..300) fail("INVALID_ARGUMENT", "maxNodes 必须在 1～300 之间")
        val withBounds = args["withBounds"]?.let {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean) fail("INVALID_ARGUMENT", "withBounds 必须为布尔值")
            it.asBoolean
        } ?: true
        val text = args["text"]?.let {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString || it.asString.isBlank() || it.asString.length > 256)
                fail("INVALID_ARGUMENT", "text 必须为 1～256 个字符的非空文本")
            it.asString
        }
        if (click && text == null) fail("INVALID_ARGUMENT", "vdclick 需要 text")
        val screen = currentScreen()
        if (requested != null && requested != screen.id) fail("VD_DISPLAY_MISMATCH", "指定显示屏与当前虚拟屏不一致")
        val window = topWindow(windows(), screen) ?: run {
            if (currentScreen() != screen) fail("VD_DISPLAY_CHANGED", "读取期间虚拟屏或尺寸已变化")
            return empty(screen, click)
        }
        // During an Activity transition, the old window can disappear after enumeration.
        // Only reselect on a read, once, and pin it to the same display. Never retarget input.
        val (selected, first) = try {
            window to snapshot(screen, window)
        } catch (gone: Failure) {
            if (click || gone.code != "WINDOW_NOT_FOUND" || currentScreen() != screen) throw gone
            val replacement = topWindow(windows(), screen) ?: return empty(screen, false)
            if (replacement == window) throw gone
            replacement to snapshot(screen, replacement)
        }
        val rows = first.nodes.filter { text == null || it.text == text || it.desc == text }
        if (currentScreen() != screen) fail("VD_DISPLAY_CHANGED", "读取期间虚拟屏或尺寸已变化")
        if (!click) {
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("displayId", screen.id)
                addProperty("windowId", selected.id)
                addProperty("packageName", selected.pkg)
                if (first.nodes.isEmpty() && !first.truncated) {
                    addProperty("reason", "no-node")
                    addProperty("fallback", "vdshot+OCR")
                }
                addProperty("snapshotNodeCount", first.captured)
                addProperty("snapshotTruncated", first.truncated)
                first.reason?.let { addProperty("snapshotTruncationReason", it) }
                addProperty("visibleCount", first.nodes.size)
                addProperty("matchedCount", rows.size)
                addProperty("outputLimited", rows.size > max)
                addProperty("truncated", first.truncated || rows.size > max)
                val list = JsonArray()
                rows.take(max).forEach { list.add(it.json(withBounds)) }
                add("nodes", list)
                addProperty("count", list.size())
            }
        }
        if (first.truncated) fail("VD_TREE_TRUNCATED", "节点树不完整，无法确认唯一匹配")
        if (rows.isEmpty()) return empty(screen, true)
        if (rows.size > 1) fail("VD_NODE_AMBIGUOUS", "匹配到多个可见节点，请根据 vdtree 的坐标使用 vdtap")
        val node = rows.single()
        if (!node.enabled) fail("VD_NODE_DISABLED", "目标控件已禁用")
        val second = snapshot(screen, window)
        val matches = second.nodes.filter { it.text == text || it.desc == text }
        if (second.truncated || matches.singleOrNull() != node) fail("VD_NODE_CHANGED", "控件已移动或匹配发生变化，请重新读取")
        val latest = windows()
        if (topWindow(latest, screen) != window) fail("VD_WINDOW_CHANGED", "虚拟屏窗口已变化")
        if (latest.any { it.int("displayId") == screen.id && it.int("id") != window.id && it.int("layer") >= window.layer })
            fail("VD_WINDOW_OCCLUDED", "虚拟屏上有更高层窗口，无法确认目标未被遮挡")
        if (currentScreen() != screen) fail("VD_DISPLAY_CHANGED", "点击前虚拟屏或尺寸已变化")
        val x = node.bounds.centerX
        val y = node.bounds.centerY
        return tap(x, y, screen.id).apply {
            addProperty("performed", get("ok")?.asBoolean == true)
            addProperty("displayId", screen.id)
            addProperty("windowId", window.id)
            addProperty("x", x); addProperty("y", y)
        }
    }

    private fun empty(screen: Screen, click: Boolean) = (if (click)
        errorResult("VD_NODE_NOT_FOUND", "虚拟屏上没有匹配的可见节点")
    else JsonObject().apply { addProperty("ok", true) }).apply {
        addProperty("displayId", screen.id)
        addProperty("reason", "no-node")
        addProperty("fallback", "vdshot+OCR")
        addProperty("snapshotNodeCount", 0)
        addProperty("snapshotTruncated", false)
        addProperty("visibleCount", 0)
        addProperty("matchedCount", 0)
        addProperty("outputLimited", false)
        addProperty("truncated", false)
        addProperty("count", 0)
        add("nodes", JsonArray())
    }

    private fun currentScreen(): Screen {
        val s = status()
        if (!s.bool("ok")) fail("VD_NOT_RUNNING", s.str("error").ifBlank { "请先启动虚拟屏" })
        val screen = Screen(s.int("displayId"), s.int("width"), s.int("height"))
        if (screen.id <= 0 || screen.width <= 0 || screen.height <= 0) fail("VD_NOT_RUNNING", "没有有效的虚拟屏")
        return screen
    }

    private fun windows(): List<JsonObject> {
        val result = layout(JsonObject().apply { addProperty("windowsOnly", true) })
        if (!result.bool("success")) fail(result.str("code").ifBlank { "VD_WINDOWS_FAILED" }, result.str("error"))
        return result.getAsJsonArray("windows").map { it.asJsonObject }
    }

    private fun topWindow(windows: List<JsonObject>, screen: Screen): Window? {
        val apps = windows.filter { it.int("displayId") == screen.id && it.int("type") == 1 }
        val highest = apps.maxOfOrNull { it.int("layer") } ?: return null
        val top = apps.singleOrNull { it.int("layer") == highest }
            ?: fail("VD_WINDOW_AMBIGUOUS", "虚拟屏有多个同层应用窗口")
        return Window(top.int("id"), top.str("packageName"), highest)
    }

    private data class Snapshot(val nodes: List<Node>, val truncated: Boolean,
                                val captured: Int = 0, val reason: String? = null)
    private val boundsPattern = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")
    private val attrs = listOf("bounds", "class", "resource-id", "text", "content-desc",
        "clickable", "enabled", "visible-to-user", "password", "accessibility-data-sensitive")

    private companion object {
        const val SNAPSHOT_LIMIT = 2000
        const val PAGE_SIZE = 200
    }

    private fun incomplete(): Nothing =
        fail("VD_TREE_INCOMPLETE", "虚拟屏节点快照不完整或已失效，请重新读取")

    private fun JsonObject.pageInt(key: String) = get(key)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull() ?: incomplete()

    private fun JsonObject.pageFlag(key: String) = get(key)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: incomplete()

    // Transport paging and traversal truncation are independent. Keep the parent bounds
    // from earlier pages and never decide that a text match is unique from a prefix.
    private fun collectPages(first: JsonObject, screen: Screen, window: Window): JsonArray {
        val snapshotId = first.str("snapshotId")
        val total = first.pageInt("snapshotNodeCount")
        val truncated = first.pageFlag("snapshotTruncated")
        val pkg = first.str("packageName")
        if (snapshotId.isBlank() || total !in 0..SNAPSHOT_LIMIT) incomplete()
        val rows = JsonArray()
        val cursors = mutableSetOf<String>()
        var page = first
        while (true) {
            if (!page.pageFlag("success")) incomplete()
            if (page.pageInt("displayId") != screen.id || page.pageInt("windowId") != window.id ||
                page.str("packageName") != pkg || (window.pkg.isNotBlank() && window.pkg != pkg)) {
                fail("VD_WINDOW_CHANGED", "虚拟屏窗口身份已变化")
            }
            val data = page["nodes"]?.takeIf { it.isJsonArray }?.asJsonArray ?: incomplete()
            if (page.str("snapshotId") != snapshotId || page.pageInt("snapshotNodeCount") != total ||
                page.pageFlag("snapshotTruncated") != truncated || page.pageInt("pageOffset") != rows.size() ||
                page.pageInt("nodeCount") != data.size() || data.size() > PAGE_SIZE ||
                rows.size() + data.size() > total || (total > 0 && data.size() == 0)) incomplete()
            // No class projection is used here. McpUiTree assigns contiguous preorder IDs.
            for (element in data) {
                val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: incomplete()
                val index = rows.size()
                val parent = row.pageInt("parentId")
                if (row.pageInt("nodeId") != index || row["attributes"]?.isJsonObject != true ||
                    (if (index == 0) parent != -1 else parent !in 0 until index)) incomplete()
                rows.add(row)
            }
            if (page.pageFlag("hasMore") != (rows.size() < total)) incomplete()
            if (rows.size() == total) {
                if (page.has("nextCursor")) incomplete()
                return rows
            }
            val cursor = page.str("nextCursor")
            if (cursor.isBlank() || !cursors.add(cursor)) incomplete()
            page = layout(JsonObject().apply { addProperty("cursor", cursor) })
        }
    }

    private fun snapshot(screen: Screen, window: Window): Snapshot {
        val result = layout(JsonObject().apply {
            addProperty("windowId", window.id)
            addProperty("displayId", screen.id)
            if (window.pkg.isNotBlank()) addProperty("packageName", window.pkg)
            addProperty("maxNodes", SNAPSHOT_LIMIT)
            addProperty("pageSize", PAGE_SIZE)
            addProperty("maxBytes", 262144)
            addProperty("maxDepth", 128)
            addProperty("timeoutMillis", 4000)
            add("attrs", JsonArray().apply { attrs.forEach { add(it) } })
        })
        if (!result.bool("success")) {
            if (result.str("code") == "WINDOW_ROOT_UNAVAILABLE" || result.str("status") == "EMPTY_TREE")
                return Snapshot(emptyList(), false)
            fail(result.str("code").ifBlank { "VD_TREE_FAILED" }, result.str("error").ifBlank { "读取窗口失败" })
        }
        val viewport = UiBounds(0, 0, screen.width, screen.height)
        val regions = mutableMapOf(-1 to viewport)
        val nodes = mutableListOf<Node>()
        val captured = collectPages(result, screen, window)
        for (element in captured) {
            val row = element.asJsonObject
            val a = row.getAsJsonObject("attributes")
            val parent = row.int("parentId")
            val parentBounds = regions[parent] ?: continue
            val coords = boundsPattern.matchEntire(a.str("bounds"))?.destructured ?: continue
            val (l, t, r, b) = coords
            val left = maxOf(l.toInt(), parentBounds.left)
            val top = maxOf(t.toInt(), parentBounds.top)
            val right = minOf(r.toInt(), parentBounds.right)
            val bottom = minOf(b.toInt(), parentBounds.bottom)
            if (right <= left || bottom <= top) continue
            val bounds = UiBounds(left, top, right, bottom)
            val id = row.int("nodeId")
            if (!a.bool("visible-to-user")) continue
            regions[id] = bounds
            val privateText = a.bool("password") || a.bool("accessibility-data-sensitive")
            nodes.add(Node(id, parent, a.str("resource-id").take(256), a.str("class").take(128),
                if (privateText) "" else a.str("text"), if (privateText) "" else a.str("content-desc"),
                bounds, a.bool("clickable"), a.bool("enabled")))
        }
        // A SurfaceView-backed game may expose only its blank wrapper hierarchy.
        val emptySurface = nodes.any { it.type == "android.view.SurfaceView" } &&
            nodes.none { it.clickable || it.text.isNotBlank() || it.desc.isNotBlank() || it.id.isNotBlank() }
        return Snapshot(if (emptySurface) emptyList() else nodes, result.pageFlag("snapshotTruncated"),
            captured.size(), result.str("snapshotTruncationReason").takeIf { it.isNotEmpty() })
    }

    private fun JsonObject.str(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun JsonObject.bool(key: String) = str(key) == "true"
    private fun JsonObject.int(key: String) = str(key).toIntOrNull() ?: fail("VD_TREE_FAILED", "缺少 $key")
    private fun JsonObject.integer(key: String): Int {
        val value = str(key).trim()
        return value.takeIf { it.length in 1..10 }?.toIntOrNull()?.takeIf { it > 0 }
            ?: fail("INVALID_ARGUMENT", "$key 必须是正整数")
    }
}
