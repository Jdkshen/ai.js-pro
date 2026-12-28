package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonElement
import com.jdkshen.aijspro.vd.IVdVirtualDisplay

/** Optional selectors sent as JSON null (or a blank string) mean "not provided". */
internal fun JsonObject.vdSelector(name: String): JsonElement? {
    val field = get(name) ?: return null
    if (field.isJsonNull) return null
    if (field.isJsonPrimitive && field.asJsonPrimitive.isString && field.asString.isBlank()) return null
    return field
}

internal fun JsonObject.vdHasSelector(name: String): Boolean = vdSelector(name) != null

/** Drop optional selectors sent as null/blank once, so whitelist and handlers agree they are absent. */
internal fun withoutAbsentVdSelectors(args: JsonObject): JsonObject {
    val absent = listOf("slot", "displayId", "display").filter { args.has(it) && args.vdSelector(it) == null }
    if (absent.isEmpty()) return args
    return args.deepCopy().apply { absent.forEach { remove(it) } }
}

/** A slot is reusable. A displayId always means the specific live display, never its successor. */
internal data class McpVdTarget(val slot: Int?, val displayId: Int?) {
    companion object {
        val explicitTarget = setOf("vdscript", "vdscripts", "vdscriptstop", "vdfloat", "vdfps")
        private val legacy = setOf("vdmulti", "vdtree", "vdclick")
        private val builtin = explicitTarget + legacy + setOf("vdstatus", "vdstart", "vdstop", "pip",
            "vdtap", "vdswipe", "vdkey", "vdgrab", "vdshot")

        // The published schema only declares the union of every builtin op's fields. Each
        // handler actually consumes a smaller set, so keep that set here and reject anything
        // else: without this a typo such as displayID read as "no target" and fell back to
        // slot 1 (vdstop could stop the wrong screen). "port" stays a common key because
        // call() validates it before target selection for every op; the four ops at the end
        // already reject extra keys themselves, so they keep their original field list.
        // Legacy "display" is only accepted by the three ops that document it.
        private val commonKeys = setOf("op", "port")
        internal val allowedKeys: Map<String, Set<String>> = mapOf(
            "vdfps" to setOf("op", "slot", "displayId"),
            "vdstatus" to commonKeys + setOf("slot", "displayId"),
            "vdstart" to commonKeys + setOf("slot", "displayId", "w", "h", "dpi", "refreshRate"),
            "vdstop" to commonKeys + setOf("slot", "displayId"),
            "pip" to commonKeys + setOf("slot", "displayId", "on", "fullscreen", "force", "systemPip", "w", "h", "dpi"),
            "vdmulti" to commonKeys + setOf("slot", "displayId", "display", "package", "component", "user", "action", "forceStop", "showPreview"),
            "vdtree" to commonKeys + setOf("slot", "displayId", "display", "text", "maxNodes", "withBounds"),
            "vdclick" to commonKeys + setOf("slot", "displayId", "display", "text", "maxNodes", "withBounds"),
            "vdtap" to commonKeys + setOf("slot", "displayId", "x", "y"),
            "vdswipe" to commonKeys + setOf("slot", "displayId", "x1", "y1", "x2", "y2", "ms"),
            "vdkey" to commonKeys + setOf("slot", "displayId", "key"),
            "vdgrab" to commonKeys + setOf("slot", "displayId", "outPath", "includeFrame"),
            "vdshot" to commonKeys + setOf("slot", "displayId", "outPath", "includeFrame"),
            "vdfloat" to setOf("op", "slot", "displayId", "mode"),
            "vdscript" to setOf("op", "slot", "displayId", "path", "showPreview"),
            "vdscripts" to setOf("op", "slot", "displayId"),
            "vdscriptstop" to setOf("op", "slot", "displayId", "runId"),
        )

        fun read(op: String, args: JsonObject): McpVdTarget? {
            if (op in builtin) {
                val allowed = allowedKeys.getValue(op)
                val unknown = args.keySet() - allowed
                if (unknown.isNotEmpty()) throw McpToolArgException(
                    "$op 不接受参数 ${unknown.sorted().joinToString("、")}；只接受 ${allowed.joinToString("、")}")
            }
            fun positive(name: String, acceptString: Boolean = false): Int? {
                val field = args.vdSelector(name) ?: return null
                val number = field.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
                    ?.takeIf { it.isNumber || (acceptString && it.isString) }?.asString?.trim()
                    ?.takeIf { it.length in 1..64 }
                    ?.let { runCatching { it.toBigDecimal().intValueExact() }.getOrNull() }
                if (number == null || number <= 0)
                    throw McpToolArgException("$name 必须是正整数，不能指定主屏")
                return number
            }
            val slot = positive("slot")
            if (slot != null && slot > IVdVirtualDisplay.MAX_SCREENS)
                throw McpToolArgException("slot 需要 1～${IVdVirtualDisplay.MAX_SCREENS} 的整数")
            val id = positive("displayId")
            if (op !in builtin) {
                if (slot != null || id != null) throw McpToolArgException("$op 不接受内置屏 slot 或 displayId")
                return null
            }
            val old = positive("display", acceptString = true)
            if (id != null && old != null && id != old)
                throw McpToolArgException("displayId 和 display 不一致")
            if (slot == null && id == null && op in explicitTarget)
                throw McpToolArgException("$op 需要 slot 或 vdlist 返回的正整数 displayId")
            return McpVdTarget(slot, id ?: old)
        }
    }

    /** Normalize slot-only calls before the existing strict per-operation validators. */
    fun bind(args: JsonObject, current: JsonObject): JsonObject {
        val id = current["displayId"]?.asInt ?: -1
        if (current["ok"]?.asBoolean != true || id <= 0) throw unavailable(current)
        if (displayId != null && id != displayId || slot != null && slot != current["slot"]?.asInt)
            throw ToolkitException("VD_DISPLAY_CHANGED", "虚拟屏未启动或已变化，请重新读取 vdlist")
        if (!args.vdHasSelector("slot") && args.vdHasSelector("displayId")) return args
        return args.deepCopy().apply {
            remove("slot")
            addProperty("displayId", id)
        }
    }

    /**
     * A slot-only call must not blame VD_DISPLAY_CHANGED for an unavailable backend. The
     * enriched vdstatus carries backendRunning/backendAuthorized/backendError (and binding
     * failures carry error); surface that real cause instead of "screen changed".
     */
    private fun unavailable(current: JsonObject): ToolkitException {
        fun text(name: String) = current[name]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.trim().orEmpty()
        fun flag(name: String) = current[name]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        val error = text("error")
        if (error.isNotEmpty() && error != "VD_DISPLAY_CHANGED") {
            val code = text("code").takeIf { it.isNotEmpty() }
                ?: error.substringBefore('：').substringBefore(' ').takeIf { it.startsWith("VD_") }
                ?: "VD_STATUS_FAILED"
            return ToolkitException(code, error)
        }
        val running = flag("backendRunning")
        val authorized = flag("backendAuthorized")
        val backendError = text("backendError")
        if (running != null && authorized != null) {
            val usable = authorized || (flag("backendOnDemand") == true && !running && backendError.isEmpty())
            if (!usable) {
                val message = backendError.ifEmpty { "虚拟屏后端未运行或未授权，请检查连接设置后重试" }
                val code = if (text("backend") == "internal-adb") "VD_INTERNAL_ADB_UNAVAILABLE" else "VD_SHIZUKU_UNAVAILABLE"
                return ToolkitException(code, message)
            }
        }
        return ToolkitException("VD_DISPLAY_CHANGED", "虚拟屏未启动或已变化，请重新读取 vdlist")
    }
}
