package com.jdkshen.aijspro.mcp

import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityService as AccessibilityServiceApi
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stardust.view.accessibility.AccessibilityService
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * MCP 节点读控通过无障碍服务执行，不依赖脚本引擎。
 * 显式指定窗口时，仅访问该窗口的节点。未指定窗口的调用沿用活动窗口。
 *
 * 返回统一 JsonObject：成功 {success:true,...}，失败 {success:false,error:"明确原因"}。
 */
internal object McpUiActions {
    private const val MAX_TRAVERSE_NODES = 5000
    private const val MAX_FIND_RESULTS = 200
    private const val MAX_ANCESTOR_DEPTH = 6
    private const val GESTURE_CALLBACK_TIMEOUT_MS = 2000L
    private const val WINDOW_ROOT_UNAVAILABLE = "WINDOW_ROOT_UNAVAILABLE"

    fun find(selectorArg: JsonObject?, maxResults: Int = 20, target: McpUiWindowTarget? = null): JsonObject {
        val selector = try {
            parseSelector(selectorArg)
        } catch (error: Throwable) {
            return fail("选择器参数解析失败：" + (error.message ?: error.javaClass.simpleName))
        }
        if (selector.isEmpty) {
            return fail("find 需要至少一个选择器条件（text/resourceId/contentDesc/className/bounds 或 x,y）")
        }
        return findMatches(selector, maxResults, target)
    }

    private fun findMatches(selector: McpUiSelector, maxResults: Int, target: McpUiWindowTarget?,
                            offset: Int = 0): JsonObject {
        val service = AccessibilityService.instance ?: return unavailableService(target)
        return try {
            val resolved = target?.let { McpUiWindows.open(service, it) }
            val root = resolved?.node ?: service.rootInActiveWindow
                ?: return fail("当前没有可读的窗口根节点（目标页面可能未打开或无无障碍节点）")
                    .apply { addProperty("code", WINDOW_ROOT_UNAVAILABLE) }
            try {
                val limit = maxResults.coerceIn(1, MAX_FIND_RESULTS)
                val page = collectMatches(root, selector, limit, target, offset)
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty("count", page.matches.size)
                    addProperty("selector", selector.describe())
                    add("matches", JsonArray().apply {
                        page.matches.forEachIndexed { index, snapshot -> add(snapshotJson(offset + index, snapshot)) }
                    })
                    page.addMetadata(this)
                    resolved?.addMetadata(this)
                }
            } finally {
                runCatching { root.recycle() }
            }
        } catch (error: McpUiWindowException) {
            error.toResult()
        } catch (error: Throwable) {
            fail("find 失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    fun click(selectorArg: JsonObject?, target: McpUiWindowTarget? = null): JsonObject =
        clickNodeOrPoint(selectorArg, target, longPress = false)

    fun longClick(selectorArg: JsonObject?, target: McpUiWindowTarget? = null): JsonObject =
        clickNodeOrPoint(selectorArg, target, longPress = true)

    private fun clickNodeOrPoint(selectorArg: JsonObject?, target: McpUiWindowTarget?, longPress: Boolean): JsonObject {
        val selector = try {
            parseSelector(selectorArg)
        } catch (error: Throwable) {
            return fail("选择器参数解析失败：" + (error.message ?: error.javaClass.simpleName))
        }
        val name = if (longPress) "longClick" else "click"
        if (selector.isEmpty) return fail("$name 需要选择器条件或 x,y 坐标")
        if (selector.isCoordinateOnly) {
            if (target != null) return McpUiWindowException("WINDOW_TARGET_UNSUPPORTED",
                "指定窗口时，请用节点选择器。${name} 的纯坐标手势无法保证命中指定窗口").toResult()
            if (selector.requestedIndex > 0) return fail("纯坐标 $name 不支持 index>0；请去掉 index 或补充节点条件")
            val service = AccessibilityService.instance ?: return unavailableService(null)
            return tapAt(service, selector.x!!, selector.y!!, longPress)
        }
        val action = if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        return withLocated(selector, target) { located ->
            if (!located.node.isEnabled) {
                return@withLocated fail("匹配节点不可用（enabled=false）：" + located.snapshot.bounds)
            }
            val clicked = runCatching { located.node.performAction(action) }.getOrDefault(false) ||
                tryClickableAncestor(located.node, target, action, longPress)
            if (clicked) {
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty(if (longPress) "longClicked" else "clicked", true)
                    addProperty("method", "accessibility-node")
                    add("node", snapshotJson(selector.requestedIndex, located.snapshot))
                }
            } else {
                fail(if (longPress) "节点长按失败（系统未执行 ACTION_LONG_CLICK，节点可能不支持或已失效）"
                    else "节点点击失败（系统未执行 ACTION_CLICK，节点可能不支持或已失效）")
            }
        }
    }

    /**
     * 通用节点动作（与 Pro UiObject 同名）：copy/cut/paste/select/collapse/expand/dismiss/show/
     * scrollForward/Backward/Up/Down/Left/Right/contextClick/focus/clearFocus/
     * accessibilityFocus/clearAccessibilityFocus/setSelection/scrollTo/setProgress。
     *
     * setSelection/scrollTo/setProgress 的 args 必须显式提供；缺参、错误类型、32 位溢出和
     * 非有限 float 会在访问无障碍服务/定位节点之前拒绝，不再静默按 0 执行。
     */
    fun nodeAction(selectorArg: JsonObject?, actionArg: String, args: JsonObject? = null,
                   target: McpUiWindowTarget? = null): JsonObject {
        val selector = try {
            parseSelector(selectorArg)
        } catch (error: Throwable) {
            return fail("选择器参数解析失败：" + (error.message ?: error.javaClass.simpleName))
        }
        if (selector.isEmpty) return fail("nodeAction 需要选择器条件")
        val plan = try {
            McpUiNodeActionPlanner.plan(actionArg, args)
        } catch (error: Throwable) {
            return fail("nodeAction 参数错误：" + (error.message ?: error.javaClass.simpleName))
        }
        return withLocated(selector, target) { located ->
            if (!located.node.isEnabled) return@withLocated fail("匹配节点不可用（enabled=false）：" + located.snapshot.bounds)
            val actionId: Int
            val bundle: Bundle?
            when (plan) {
                is UiNodeActionPlan.Simple -> {
                    actionId = simpleActionId(plan.action)
                        ?: return@withLocated fail("nodeAction 不支持 action=" + plan.action
                            + "；可选 " + McpUiNodeActionPlanner.SUPPORTED_ACTIONS)
                    bundle = null
                }
                is UiNodeActionPlan.SetSelection -> {
                    actionId = AccessibilityNodeInfo.ACTION_SET_SELECTION
                    bundle = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, plan.start)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, plan.end)
                    }
                }
                is UiNodeActionPlan.ScrollTo -> {
                    actionId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id
                    bundle = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, plan.row)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, plan.column)
                    }
                }
                is UiNodeActionPlan.SetProgress -> {
                    actionId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
                    bundle = Bundle().apply {
                        putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, plan.value)
                    }
                }
            }
            val performed = try {
                if (bundle == null) {
                    located.node.performAction(actionId)
                } else {
                    located.node.performAction(actionId, bundle)
                }
            } catch (_: Throwable) {
                false
            }
            if (performed) {
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty("action", plan.action)
                    add("node", snapshotJson(selector.requestedIndex, located.snapshot))
                }
            } else {
                fail("节点动作失败（" + plan.action
                    + "，performAction 返回 false；节点可能不支持该动作或页面已变化）")
            }
        }
    }

    fun input(selectorArg: JsonObject?, text: String, target: McpUiWindowTarget? = null): JsonObject {
        val selector = try {
            parseSelector(McpUiSelector.inputTarget(selectorArg))
        } catch (error: Throwable) {
            return fail("选择器参数解析失败：" + (error.message ?: error.javaClass.simpleName))
        }
        if (selector.isEmpty) return fail("input 需要可编辑节点的选择器")
        if (selector.isCoordinateOnly) return fail("input 不能只用坐标；需要 text/resourceId/... 定位可编辑节点")
        return withLocated(selector, target) { located ->
            if (!located.node.isEditable) {
                return@withLocated fail("匹配节点不可编辑（editable=false，class=" + located.snapshot.className + "）")
            }
            val arguments = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val changed = try {
                located.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            } catch (_: Throwable) {
                false
            }
            if (!changed) {
                fail("输入文本失败（节点 editable=true，但 performAction(ACTION_SET_TEXT) 返回 false）")
            } else {
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty("input", true)
                    addProperty("text", text)
                    add("node", snapshotJson(selector.requestedIndex, located.snapshot))
                }
            }
        }
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMillis: Int): JsonObject {
        val service = AccessibilityService.instance ?: return fail("需要开启 AI.js Pro 无障碍服务")
        if (durationMillis !in 1..5000) {
            return fail("swipe 的 durationMillis 必须在 1..5000，收到 " + durationMillis)
        }
        return try {
            val path = Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                lineTo(x2.toFloat(), y2.toFloat())
            }
            if (!dispatchGesture(service, path, durationMillis.toLong())) {
                fail("swipe 手势未被系统接受或执行失败（" + x1 + "," + y1 + " -> " + x2 + "," + y2 + "）")
            } else {
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty("swiped", true)
                    addProperty("x1", x1); addProperty("y1", y1)
                    addProperty("x2", x2); addProperty("y2", y2)
                    addProperty("duration", durationMillis)
                }
            }
        } catch (error: Throwable) {
            fail("swipe 失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    fun swipe(args: JsonObject): JsonObject {
        val x1 = args.intOrNull("x1") ?: args.intOrNull("startX")
        val y1 = args.intOrNull("y1") ?: args.intOrNull("startY")
        val x2 = args.intOrNull("x2") ?: args.intOrNull("endX")
        val y2 = args.intOrNull("y2") ?: args.intOrNull("endY")
        val duration = args.intOrNull("durationMillis") ?: args.intOrNull("duration") ?: 300
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            return fail("swipe 需要 x1/y1/x2/y2（或 startX/startY/endX/endY）")
        }
        return swipe(x1, y1, x2, y2, duration)
    }

    fun global(action: String): JsonObject {
        val key = action.trim().lowercase()
        val code = when (key) {
            "back" -> AccessibilityServiceApi.GLOBAL_ACTION_BACK
            "home" -> AccessibilityServiceApi.GLOBAL_ACTION_HOME
            "recents", "recent" -> AccessibilityServiceApi.GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> AccessibilityServiceApi.GLOBAL_ACTION_NOTIFICATIONS
            else -> return fail("global 不支持 action=" + action + "；可选 back/home/recents/notifications")
        }
        val service = AccessibilityService.instance ?: return fail("需要开启 AI.js Pro 无障碍服务")
        return try {
            if (service.performGlobalAction(code)) {
                JsonObject().apply {
                    addProperty("success", true)
                    addProperty("action", key)
                }
            } else {
                fail("系统拒绝全局动作 " + key + "（performGlobalAction 返回 false）")
            }
        } catch (error: Throwable) {
            fail("global(" + key + ") 失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    /** 按方向滚动/翻页；作为手势包装，不要求节点 scrollable。 */
    fun scroll(args: JsonObject): JsonObject {
        val direction = (args.get("direction")?.let { runCatching { it.asString }.getOrNull() } ?: "up")
            .trim().lowercase()
        val service = AccessibilityService.instance ?: return fail("需要开启 AI.js Pro 无障碍服务")
        val metrics = service.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val cx = w / 2
        val cy = h / 2
        val distance = (minOf(w, h) * 0.6).toInt().coerceAtLeast(100)
        val (x1, y1, x2, y2) = when (direction) {
            "up", "forward", "down_list" -> intArrayOf(cx, cy + distance, cx, cy - distance)
            "down", "backward", "up_list" -> intArrayOf(cx, cy - distance, cx, cy + distance)
            "left" -> intArrayOf(cx + distance, cy, cx - distance, cy)
            "right" -> intArrayOf(cx - distance, cy, cx + distance, cy)
            else -> return fail("scroll 不支持 direction=" + direction + "；可选 up/down/left/right")
        }
        val result = swipe(x1, y1, x2, y2, 320)
        if (result.get("success")?.asBoolean == true) result.addProperty("direction", direction)
        return result
    }

    fun waitFor(selectorArg: JsonObject?, timeoutMillis: Int, intervalMillis: Int = 100,
                target: McpUiWindowTarget? = null): JsonObject {
        val selector = try {
            parseSelector(selectorArg)
        } catch (error: Throwable) {
            return fail("选择器参数解析失败：" + (error.message ?: error.javaClass.simpleName))
        }
        if (selector.isEmpty) return fail("waitFor 需要至少一个选择器条件")
        val timeout = timeoutMillis.coerceIn(0, 15_000)
        val interval = intervalMillis.coerceIn(20, 1000)
        val startedAt = System.nanoTime()
        fun elapsedMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        while (true) {
            // Start the page at the requested match, even when index exceeds the default result limit.
            val result = findMatches(selector, 20, target, offset = selector.requestedIndex)
            if (result.get("success")?.asBoolean == true && (result.get("count")?.asInt ?: 0) > 0) {
                result.addProperty("waitedMs", elapsedMs())
                return result
            }
            if (result.get("success")?.asBoolean != true && result.get("code")?.asString != WINDOW_ROOT_UNAVAILABLE) {
                result.addProperty("waitedMs", elapsedMs())
                return result
            }
            val elapsed = elapsedMs()
            if (elapsed >= timeout) {
                val timedOut = fail("等待选择器超时（" + timeout + "ms，" + selector.describe() + "）")
                timedOut.addProperty("waitedMs", elapsed)
                if (result.get("code")?.asString == WINDOW_ROOT_UNAVAILABLE) {
                    timedOut.addProperty("lastErrorCode", WINDOW_ROOT_UNAVAILABLE)
                }
                timedOut.addProperty("count", 0)
                return timedOut
            }
            try {
                Thread.sleep(minOf(interval.toLong(), timeout - elapsed))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return fail("等待被中断（" + selector.describe() + "）")
            }
        }
    }

    private class Located(val node: AccessibilityNodeInfo, val snapshot: UiNodeSnapshot)
    private class UiLocateException(message: String) : Exception(message)

    private fun unavailableService(target: McpUiWindowTarget?): JsonObject =
        fail("需要开启 AI.js Pro 无障碍服务").apply {
            if (target != null) addProperty("code", "WINDOW_SERVICE_UNAVAILABLE")
        }

    private fun withLocated(
        selector: McpUiSelector,
        target: McpUiWindowTarget?,
        action: (Located) -> JsonObject,
    ): JsonObject {
        val service = AccessibilityService.instance ?: return unavailableService(target)
        val noMatch = "没有找到匹配节点（${selector.describe()}）"
        return try {
            val resolved = target?.let { McpUiWindows.open(service, it) }
            val root = resolved?.node ?: service.rootInActiveWindow ?: return fail(noMatch)
            try {
                val located = locateNode(root, selector, target)
                    ?: return fail(noMatch).apply {
                        if (resolved != null) addProperty("code", "WINDOW_NODE_NOT_FOUND")
                        resolved?.addMetadata(this)
                    }
                try {
                    val live = if (target == null) located else {
                        val node = located.node
                        if (!node.refresh() || !target.includes(node)) {
                            throw McpUiWindowException("WINDOW_NODE_STALE", "指定窗口的节点已失效，请重新读取布局")
                        }
                        val current = snapshot(node, clipToDefaultDisplay = false)
                        if (!selector.matches(current)) {
                            throw McpUiWindowException("WINDOW_NODE_STALE", "指定窗口的节点已变化，请重新查找")
                        }
                        Located(node, current)
                    }
                    action(live).also { resolved?.addMetadata(it) }
                } finally {
                    if (located.node !== root) runCatching { located.node.recycle() }
                }
            } finally {
                runCatching { root.recycle() }
            }
        } catch (error: McpUiWindowException) {
            error.toResult()
        } catch (error: UiLocateException) {
            fail(error.message ?: noMatch).apply {
                if (target != null) addProperty("code", "WINDOW_NODE_NOT_FOUND")
            }
        } catch (error: Throwable) {
            fail("查找节点失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun McpUiWindowTarget.includes(node: AccessibilityNodeInfo): Boolean =
        matchesNode(node.windowId, node.packageName?.toString())

    private fun collectMatches(root: AccessibilityNodeInfo, selector: McpUiSelector,
                               limit: Int, target: McpUiWindowTarget?, offset: Int): McpUiFindPage {
        val matches = mutableListOf<UiNodeSnapshot>()
        val cursor = UiMatchCursor(offset)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        var extraMatchFound = false
        var scanLimitReached = false
        var unreadableNodes = 0
        try {
            while (queue.isNotEmpty() && inspected < MAX_TRAVERSE_NODES) {
                val node = queue.removeFirst()
                inspected++
                val owned = node !== root
                try {
                    if (target != null && !target.includes(node)) continue
                    val snapshot = snapshot(node, clipToDefaultDisplay = target == null)
                    if (selector.matches(snapshot) && cursor.acceptFromIndex()) {
                        if (matches.size == limit) {
                            extraMatchFound = true
                            break
                        }
                        matches.add(snapshot)
                    }
                    val childCount = node.childCount
                    for (index in 0 until childCount) {
                        if (inspected + queue.size >= MAX_TRAVERSE_NODES) {
                            scanLimitReached = true
                            break
                        }
                        val child = runCatching { node.getChild(index) }.getOrNull()
                        if (child == null) unreadableNodes++ else queue.add(child)
                    }
                } catch (_: RuntimeException) {
                    unreadableNodes++
                } finally {
                    if (owned) runCatching { node.recycle() }
                }
            }
            return McpUiFindPage(matches, inspected, extraMatchFound, scanLimitReached, unreadableNodes)
        } finally {
            while (queue.isNotEmpty()) {
                val leftover = queue.removeFirst()
                if (leftover !== root) runCatching { leftover.recycle() }
            }
        }
    }

    private fun locateNode(root: AccessibilityNodeInfo, selector: McpUiSelector, target: McpUiWindowTarget?): Located? {
        val cursor = UiMatchCursor(selector.requestedIndex)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        var truncated = false
        try {
            while (queue.isNotEmpty() && inspected < MAX_TRAVERSE_NODES) {
                val node = queue.removeFirst()
                inspected++
                val owned = node !== root
                var keep = false
                try {
                    if (target != null && !target.includes(node)) continue
                    val snapshot = snapshot(node, clipToDefaultDisplay = target == null)
                    if (selector.matches(snapshot) && cursor.acceptMatch()) {
                        keep = true
                        return Located(node, snapshot)
                    }
                    val childCount = node.childCount
                    for (index in 0 until childCount) {
                        val child = runCatching { node.getChild(index) }.getOrNull()
                        if (child != null) queue.add(child)
                    }
                } catch (_: Throwable) {
                    // 单个节点读取失败继续。
                } finally {
                    if (owned && !keep) runCatching { node.recycle() }
                }
            }
            truncated = queue.isNotEmpty()
        } finally {
            while (queue.isNotEmpty()) {
                val leftover = queue.removeFirst()
                if (leftover !== root) runCatching { leftover.recycle() }
            }
        }
        val requested = selector.requestedIndex
        if (requested > 0 && cursor.matchCount <= requested) {
            val found = if (cursor.matchCount == 0) {
                "实际没有匹配节点"
            } else {
                "实际只匹配到 " + cursor.matchCount + " 个"
            }
            val suffix = if (truncated) {
                "；已达到遍历上限 " + MAX_TRAVERSE_NODES + "，结果可能不完整"
            } else {
                ""
            }
            throw UiLocateException(
                "没有找到第 " + (requested + 1) + " 个匹配节点（index=" + requested +
                    "，从0开始；" + found + suffix + "；选择器：" + selector.describe() + "）"
            )
        }
        return null
    }

    private fun tryClickableAncestor(
        node: AccessibilityNodeInfo,
        target: McpUiWindowTarget?,
        action: Int,
        longPress: Boolean,
    ): Boolean {
        var current = runCatching { node.parent }.getOrNull()
        var depth = 0
        while (current != null && depth < MAX_ANCESTOR_DEPTH) {
            val ancestor = current
            try {
                if (target != null && (!ancestor.refresh() || !target.includes(ancestor))) return false
                val canClick = if (longPress) ancestor.isLongClickable else ancestor.isClickable
                if (ancestor.isEnabled && canClick && runCatching { ancestor.performAction(action) }.getOrDefault(false)) {
                    return true
                }
                current = runCatching { ancestor.parent }.getOrNull()
            } finally {
                runCatching { ancestor.recycle() }
            }
            depth++
        }
        current?.let { runCatching { it.recycle() } }
        return false
    }

    private fun tapAt(service: AccessibilityService, x: Int, y: Int, longPress: Boolean): JsonObject {
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val duration = if (longPress) 600L else 60L
            if (!dispatchGesture(service, path, duration)) {
                fail((if (longPress) "长按" else "点击") + "坐标手势未被系统接受（" + x + "," + y + "）")
            } else {
                JsonObject().apply {
                    addProperty("success", true)
                    if (longPress) addProperty("longClicked", true) else addProperty("clicked", true)
                    addProperty("method", "coordinate")
                    addProperty("x", x); addProperty("y", y)
                }
            }
        } catch (error: Throwable) {
            fail("坐标手势失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun dispatchGesture(service: AccessibilityService, path: Path, durationMillis: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMillis.coerceIn(1L, 5000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val latch = CountDownLatch(1)
        var completed = false
        val callback = object : AccessibilityServiceApi.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }
        val accepted = try {
            service.dispatchGesture(gesture, callback, Handler(Looper.getMainLooper()))
        } catch (_: Throwable) {
            false
        }
        if (!accepted) return false
        return try {
            latch.await(GESTURE_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            completed
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun simpleActionId(action: String): Int? = when (action) {
        "copy" -> AccessibilityNodeInfo.ACTION_COPY
        "cut" -> AccessibilityNodeInfo.ACTION_CUT
        "paste" -> AccessibilityNodeInfo.ACTION_PASTE
        "select" -> AccessibilityNodeInfo.ACTION_SELECT
        "collapse" -> AccessibilityNodeInfo.ACTION_COLLAPSE
        "expand" -> AccessibilityNodeInfo.ACTION_EXPAND
        "dismiss" -> AccessibilityNodeInfo.ACTION_DISMISS
        "show" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id
        "scrollForward" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        "scrollBackward" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        "scrollUp" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        "scrollDown" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        "scrollLeft" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        "scrollRight" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
        "contextClick" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_CONTEXT_CLICK.id
        "focus" -> AccessibilityNodeInfo.ACTION_FOCUS
        "clearFocus" -> AccessibilityNodeInfo.ACTION_CLEAR_FOCUS
        "accessibilityFocus" -> AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
        "clearAccessibilityFocus" -> AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
        else -> null
    }

    private fun parseSelector(selectorArg: JsonObject?): McpUiSelector {
        return McpUiSelector.parse(selectorFromArgs(selectorArg))
    }

    private fun snapshot(node: AccessibilityNodeInfo, clipToDefaultDisplay: Boolean): UiNodeSnapshot {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        // 归一化（有的节点 right<left、bottom<top）
        var left = minOf(rect.left, rect.right)
        var top = minOf(rect.top, rect.bottom)
        var right = maxOf(rect.left, rect.right)
        var bottom = maxOf(rect.top, rect.bottom)
        // .4 实测问题 4：滚动列表里节点可能被滚出屏幕，bounds 越界（如 top=-1163）⇒
        // 中心点落在屏幕外，坐标注入点不到。这里与屏幕求交；完全不可见时压成零面积，
        // 让调用方按 area==0 判「不可点」并明确失败，而不是盲点屏幕外。
        if (clipToDefaultDisplay) {
            val dm = android.content.res.Resources.getSystem().displayMetrics
            val sw = dm.widthPixels
            val sh = dm.heightPixels
            if (sw > 0 && sh > 0) {
                val cl = left.coerceIn(0, sw); val ct = top.coerceIn(0, sh)
                val cr = right.coerceIn(0, sw); val cb = bottom.coerceIn(0, sh)
                if (cr > cl && cb > ct) {
                    left = cl; top = ct; right = cr; bottom = cb
                } else {
                    left = left.coerceIn(0, sw); top = top.coerceIn(0, sh)
                    right = left; bottom = top
                }
            }
        }
        return UiNodeSnapshot(
            text = if (node.isPassword) "" else node.text?.toString().orEmpty().take(2048),
            resourceId = node.viewIdResourceName.orEmpty(),
            contentDesc = node.contentDescription?.toString().orEmpty().take(2048),
            className = node.className?.toString().orEmpty(),
            bounds = UiBounds(left, top, right, bottom),
            clickable = node.isClickable,
            longClickable = node.isLongClickable,
            editable = node.isEditable,
            enabled = node.isEnabled,
            focused = node.isFocused,
        )
    }

    private fun snapshotJson(index: Int, snapshot: UiNodeSnapshot): JsonObject {
        return JsonObject().apply {
            addProperty("index", index)
            addProperty("text", snapshot.text)
            addProperty("resourceId", snapshot.resourceId)
            addProperty("contentDesc", snapshot.contentDesc)
            addProperty("className", snapshot.className)
            addProperty("bounds", snapshot.bounds.toString())
            addProperty("clickable", snapshot.clickable)
            addProperty("longClickable", snapshot.longClickable)
            addProperty("editable", snapshot.editable)
            addProperty("enabled", snapshot.enabled)
            addProperty("focused", snapshot.focused)
            addProperty("x", snapshot.bounds.centerX)
            addProperty("y", snapshot.bounds.centerY)
            addProperty("width", snapshot.bounds.width)
            addProperty("height", snapshot.bounds.height)
        }
    }

    private fun JsonObject.intOrNull(name: String): Int? {
        val value = get(name) ?: return null
        if (value.isJsonNull || !value.isJsonPrimitive) return null
        return runCatching { value.asInt }.getOrNull()
    }

    private fun fail(message: String): JsonObject = JsonObject().apply {
        addProperty("success", false)
        addProperty("error", message)
    }
}

internal data class McpUiFindPage(
    val matches: List<UiNodeSnapshot>,
    val scannedNodeCount: Int,
    val extraMatchFound: Boolean,
    val scanLimitReached: Boolean,
    val unreadableNodeCount: Int,
) {
    fun addMetadata(result: JsonObject) {
        val reason = when {
            extraMatchFound -> "limit"
            scanLimitReached -> "maxScanNodes"
            unreadableNodeCount != 0 -> "nodeReadError"
            else -> null
        }
        result.addProperty("scannedNodeCount", scannedNodeCount)
        result.addProperty("truncated", reason != null)
        result.addProperty("hasMore", when {
            extraMatchFound -> true
            reason == null -> false
            else -> null
        })
        if (reason != null) result.addProperty("truncationReason", reason)
        if (unreadableNodeCount != 0) result.addProperty("unreadableNodeCount", unreadableNodeCount)
    }
}
