package com.jdkshen.aijspro.mcp

import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.gson.JsonObject
import com.stardust.view.accessibility.AccessibilityService

internal data class McpUiWindowAddress(val windowId: Int, val displayId: Int)

internal data class McpUiWindowTarget(
    val windowId: Int,
    val displayId: Int?,
    val packageName: String?,
) {
    fun indexIn(addresses: List<McpUiWindowAddress>): Int {
        val matchingId = addresses.indices.filter { addresses[it].windowId == windowId }
        if (matchingId.isEmpty()) throw McpUiWindowException("WINDOW_NOT_FOUND", "找不到无障碍窗口 $windowId")
        val matchingTarget = matchingId.filter { displayId == null || addresses[it].displayId == displayId }
        if (matchingTarget.isEmpty()) {
            throw McpUiWindowException("WINDOW_TARGET_MISMATCH", "窗口 $windowId 不在显示屏 $displayId")
        }
        if (matchingTarget.size != 1) {
            throw McpUiWindowException("WINDOW_TARGET_AMBIGUOUS", "窗口 $windowId 对应多个可见窗口，请重新读取布局并指定显示屏")
        }
        return matchingTarget.single()
    }

    fun requireRoot(actualWindowId: Int, actualPackageName: String?) {
        if (!matchesNode(actualWindowId, actualPackageName)) {
            throw McpUiWindowException(
                "WINDOW_TARGET_MISMATCH",
                "窗口身份已变化或包名不匹配。请求窗口 $windowId、包名 ${packageName ?: "未指定"}；实际窗口 $actualWindowId、包名 ${actualPackageName ?: "未知"}",
            )
        }
    }

    fun matchesNode(actualWindowId: Int, actualPackageName: String?): Boolean =
        actualWindowId == windowId && (packageName == null || actualPackageName == packageName)

    companion object {
        private val keys = listOf("windowId", "displayId", "packageName")

        fun parse(args: JsonObject): McpUiWindowTarget? {
            val nested = args.get("selector")?.takeIf { it.isJsonObject }?.asJsonObject
            if (nested != null && keys.any(nested::has)) {
                invalid("窗口目标字段必须放在参数顶层，不能放在 selector 内")
            }
            if (keys.none(args::has)) return null
            val windowId = integer(args, "windowId")
                ?: invalid("使用 displayId 或 packageName 时必须指定 windowId")
            val displayId = integer(args, "displayId")
            val packageName = args.get("packageName")?.let { value ->
                if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) invalid("packageName 必须是字符串")
                value.asString.takeIf { it.length in 1..255 && it.none(Char::isWhitespace) }
                    ?: invalid("packageName 必须是 1～255 个无空白字符")
            }
            return McpUiWindowTarget(windowId, displayId, packageName)
        }

        private fun integer(args: JsonObject, key: String): Int? {
            val value = args.get(key) ?: return null
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) invalid("$key 必须是非负整数")
            return runCatching { value.asBigDecimal.intValueExact() }.getOrNull()
                ?.takeIf { it >= 0 } ?: invalid("$key 必须是 0～${Int.MAX_VALUE} 的整数")
        }

        private fun invalid(message: String): Nothing = throw McpUiWindowException("INVALID_WINDOW_TARGET", message)
    }
}

internal class McpUiWindowException(val code: String, message: String, cause: Throwable? = null) :
    RuntimeException(message, cause) {
    fun toResult() = JsonObject().apply {
        addProperty("success", false)
        addProperty("code", code)
        addProperty("error", message)
    }
}

internal data class McpUiWindow(val address: McpUiWindowAddress, val info: AccessibilityWindowInfo)

internal data class McpUiResolvedWindowRoot(
    val address: McpUiWindowAddress,
    val packageName: String?,
    val node: AccessibilityNodeInfo,
) {
    fun addMetadata(result: JsonObject) {
        result.addProperty("windowId", address.windowId)
        result.addProperty("displayId", address.displayId)
        result.addProperty("packageName", packageName)
    }
}

internal object McpUiWindows {
    fun <T> withWindows(
        service: AccessibilityService,
        onEnumerationFailure: ((McpUiWindowException) -> Unit)? = null,
        block: (List<McpUiWindow>) -> T,
    ): T {
        val entries = mutableListOf<Pair<Int, AccessibilityWindowInfo>>()
        try {
            val windows = try {
                if (Build.VERSION.SDK_INT >= 30) {
                    val displays = service.windowsOnAllDisplays
                    for (index in 0 until displays.size()) {
                        val displayId = displays.keyAt(index)
                        displays.valueAt(index).forEach { entries.add(displayId to it) }
                    }
                } else {
                    service.windows.forEach { entries.add(Display.DEFAULT_DISPLAY to it) }
                }
                entries.map { (displayId, info) -> McpUiWindow(McpUiWindowAddress(info.id, displayId), info) }
            } catch (error: RuntimeException) {
                val failure = McpUiWindowException("WINDOW_ENUMERATION_FAILED", "无法读取无障碍窗口列表", error)
                if (onEnumerationFailure == null) throw failure
                onEnumerationFailure(failure)
                emptyList()
            }
            return block(windows)
        } finally {
            entries.forEach { (_, info) -> runCatching { info.recycle() } }
        }
    }

    fun select(windows: List<McpUiWindow>, target: McpUiWindowTarget): McpUiWindow =
        windows[target.indexIn(windows.map { it.address })]

    fun open(service: AccessibilityService, target: McpUiWindowTarget): McpUiResolvedWindowRoot =
        withWindows(service) { windows -> open(select(windows, target), target) }

    /** Ownership of the returned node passes to the caller. */
    fun open(window: McpUiWindow, target: McpUiWindowTarget): McpUiResolvedWindowRoot {
        val root = try {
            window.info.root
        } catch (error: RuntimeException) {
            throw McpUiWindowException("WINDOW_ROOT_UNAVAILABLE", "窗口 ${target.windowId} 的无障碍根节点读取失败", error)
        } ?: throw McpUiWindowException("WINDOW_ROOT_UNAVAILABLE", "窗口 ${target.windowId} 没有可读的无障碍根节点")
        try {
            val pkg = root.packageName?.toString()
            target.requireRoot(root.windowId, pkg)
            return McpUiResolvedWindowRoot(window.address, pkg, root)
        } catch (error: Throwable) {
            runCatching { root.recycle() }
            throw error
        }
    }
}
