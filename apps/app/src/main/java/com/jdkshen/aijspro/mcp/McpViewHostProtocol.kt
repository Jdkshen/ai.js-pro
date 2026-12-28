package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.util.UUID

/** Public, pixel-based contract. Prototype-only commands are deliberately not exported. */
internal object McpViewHostProtocol {
    val actions = listOf("state", "start", "launch", "targets", "host", "resize", "fit", "query", "tap", "scroll", "setText", "snap", "restore", "closeTarget", "close", "reset")
    private val targetActions = setOf("host", "query", "tap", "scroll", "setText", "snap", "closeTarget")
    private val fields = setOf("action", "sessionId", "generation", "timeoutSeconds", "targetId", "widthPx", "heightPx",
        "mode", "uni", "text", "x", "y", "index", "value", "path", "whole", "id", "occurrence", "dy",
        "scope", "offset", "limit", "autofill")

    data class Request(val action: String, val sessionId: String?, val timeoutMillis: Long, val body: JsonObject)

    fun hasUnknownOutcome(response: JsonObject): Boolean {
        fun unknown(objectValue: JsonObject?) = objectValue?.get("unknownOutcome")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
        val data = response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        return unknown(response) || unknown(data)
    }

    fun parse(args: JsonObject): Request {
        require(args.keySet().all { it in fields }) { "viewhost_control 含未知参数；请读取 tool_schema" }
        val action = string(args, "action", "state")
        require(action in actions) { "未知 ViewHost action：$action" }
        require(action == "query" || !(args.has("scope") || args.has("offset") || args.has("limit"))) { "scope、offset、limit 仅用于 query" }
        require(action == "scroll" || !args.has("dy")) { "dy 仅用于 scroll" }
        require(action == "setText" || !args.has("autofill")) { "autofill 仅用于 setText" }
        require(action == "tap" || !args.has("occurrence")) { "occurrence 仅用于 tap" }
        if (args.has("id")) {
            require(action == "tap" || action == "scroll") { "控件 id 仅用于 tap 或 scroll" }
            val id = args.get("id")
            if (id.isJsonPrimitive && id.asJsonPrimitive.isNumber) integer(args, "id", null, 1, Int.MAX_VALUE)
            else require(string(args, "id").let { it.isNotBlank() && it.length <= 512 }) { "控件 id 不能为空或超过 512 个字符" }
        }
        if (args.has("whole")) {
            require(action == "snap") { "whole 仅用于 snap" }
            require(args.get("whole").let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }) { "whole 必须为布尔值" }
        }
        val session = if (args.has("sessionId")) string(args, "sessionId") else null
        val generation = if (args.has("generation")) string(args, "generation") else null
        require(generation == null || (session != null && generation.matches(Regex("[A-Za-z0-9-]{1,80}")))) {
            "generation 需配合 start 返回的 sessionId 使用"
        }
        require(session == null || session.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "sessionId 无效" }
        require(action in setOf("state", "start") || session != null) { "$action 需要 sessionId" }
        val params = JsonObject()
        (fields - setOf("action", "sessionId", "generation", "timeoutSeconds")).forEach { key ->
            args.get(key)?.let { params.add(key, it.deepCopy()) }
        }
        if (action in targetActions || args.has("targetId")) {
            val target = string(args, "targetId")
            require(target.isNotBlank() && target.length <= 256) { "targetId 无效，请从 targets 取得" }
        }
        when (action) {
            "close" -> require(params.size() == 0) { "close 关闭整个会话。仅关闭单页请用 closeTarget 并传入 targetId" }
            "closeTarget" -> require(params.keySet() == setOf("targetId")) { "closeTarget 只接受目标 targetId 和会话参数" }
            "reset" -> require(params.size() == 0) { "reset 只接受 sessionId、generation 和 timeoutSeconds" }
            "launch" -> {
                require(args.keySet().all { it in setOf("action", "sessionId", "generation", "timeoutSeconds", "path") }) {
                    "launch 只接受 sessionId、generation、path、timeoutSeconds，不接受目标或任意启动参数"
                }
                val path = string(args, "path")
                require(path.length in 1..4096 && path.endsWith(".js", true) && '\u0000' !in path) {
                    "launch 需要脚本目录内的 .js 路径"
                }
            }
            "resize" -> {
                integer(args, "widthPx", null, 1, 16384)
                integer(args, "heightPx", 0, 0, 16384)
            }
            "fit" -> {
                require(string(args, "mode") in setOf("scale", "stretch")) { "mode 必须为 scale 或 stretch" }
                if (args.has("uni")) require(args.get("uni").let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }) { "uni 必须为布尔值" }
            }
            "query" -> {
                require(params.keySet().all { it in setOf("targetId", "scope", "offset", "limit") }) { "query 仅接受 targetId 和分页参数" }
                require(string(args, "scope", "auto") in setOf("auto", "all", "visible")) { "scope 可选 auto、all、visible" }
                integer(args, "offset", 0, 0, 4095)
                integer(args, "limit", 300, 1, 300)
            }
            "scroll" -> {
                require(params.keySet().all { it in setOf("targetId", "id", "dy") }) { "scroll 需要 targetId、dy，可选控件 id" }
                require(integer(args, "dy", null, -1_000_000, 1_000_000) != 0) { "dy 不能为 0" }
            }
            "tap" -> {
                require(params.keySet().all { it in setOf("targetId", "id", "text", "occurrence", "x", "y") }) { "tap 参数无效，按同名序号点击请用 occurrence" }
                val hasText = args.has("text")
                val hasPoint = args.has("x") || args.has("y")
                require(listOf(hasText, args.has("id"), hasPoint).count { it } == 1) { "tap 需要 text、id、x/y 三选一" }
                if (args.has("occurrence")) {
                    require(!hasPoint) { "occurrence 仅可配合 text 或 id 使用" }
                    integer(args, "occurrence", null, 1, 4096)
                }
                if (hasText) require(string(args, "text").length in 1..65536) { "text 需要 1..65536 字符" }
                if (hasPoint) { integer(args, "x", null, 0, 16384); integer(args, "y", null, 0, 16384) }
            }
            "setText" -> {
                integer(args, "index", 0, 0, 4095)
                require(string(args, "autofill", "suppress") in setOf("suppress", "preserve")) { "autofill 可选 suppress、preserve" }
                require(string(args, "value").length <= 65536) { "value 超过 65536 字符" }
            }
            "snap" -> if (args.has("path")) require(string(args, "path").endsWith(".png", true)) { "path 必须为 PNG 文件路径" }
        }
        // The first start after installation creates a Rhino controller and inflates its
        // overlay. Never give ordinary operations either of the cold-start budgets.
        val limit = when (action) {
            "launch" -> 30
            "start" -> 12
            else -> 3
        }
        val timeout = integer(args, "timeoutSeconds", if (action == "launch") 15 else limit, 1, 30)
            .coerceAtMost(limit) * 1000L
        val body = ToolkitIo.json("action" to action, "requestId" to UUID.randomUUID().toString(), "params" to params)
        if (session != null) body.addProperty("sessionId", session)
        if (generation != null) body.addProperty("generation", generation)
        return Request(action, session, timeout, body)
    }

    private fun string(args: JsonObject, key: String, default: String? = null): String {
        val v = args.get(key) ?: return default ?: throw IllegalArgumentException("缺少参数：$key")
        require(v.isJsonPrimitive && v.asJsonPrimitive.isString) { "$key 必须为字符串" }
        return v.asString
    }

    private fun integer(args: JsonObject, key: String, default: Int?, min: Int, max: Int): Int {
        val v = args.get(key) ?: return default ?: throw IllegalArgumentException("缺少参数：$key")
        require(v.isJsonPrimitive && v.asJsonPrimitive.isNumber && v.asString.matches(Regex("-?[0-9]+"))) { "$key 必须为整数" }
        val n = v.asString.toIntOrNull()
        require(n != null && n in min..max) { "$key 必须在 $min..$max" }
        return n
    }

    fun schema(): JsonObject = ToolkitIo.json(
        "type" to "object", "additionalProperties" to false,
        "properties" to mapOf(
            "action" to mapOf("type" to "string", "enum" to actions, "default" to "state"),
            "sessionId" to mapOf("type" to "string", "description" to "start 返回的会话；state/start 以外必填"),
            "generation" to mapOf("type" to "string", "description" to "建议原样回传 start 返回的会话代次，拒绝重建前的旧请求。"),
            "targetId" to mapOf("type" to "string", "description" to "launch 或 targets 返回的稳定目标标识，不能填 Activity 名称"),
            "timeoutSeconds" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 30,
                "description" to "普通操作默认且最多 3 秒，start 创建托管服务默认且最多 12 秒，launch 冷启动默认 15 秒，最多 30 秒。"),
            "widthPx" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 16384),
            "heightPx" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384, "description" to "0=自动高度；单位物理像素"),
            "mode" to mapOf("type" to "string", "enum" to listOf("scale", "stretch")),
            "uni" to mapOf("type" to "boolean"),
            "whole" to mapOf("type" to "boolean", "default" to false,
                "description" to "仅 snap。true 截当前展开小窗的顶栏、页面和页内弹窗，不切页或展开。默认按交互目标原尺寸截图。Node 整窗需 Android 11 以上。"),
            "text" to mapOf("type" to "string", "maxLength" to 65536),
            "id" to mapOf("anyOf" to listOf(mapOf("type" to "string", "minLength" to 1, "maxLength" to 512),
                mapOf("type" to "integer", "minimum" to 1, "maximum" to Int.MAX_VALUE)), "description" to "tap 的控件 ID 或 scroll 的容器 ID，与标签 targetId 分开"),
            "occurrence" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 4096, "description" to "按 text 或 id 点击时从 1 开始的可用候选序号，重名时可从 error.candidates 选取"),
            "dy" to mapOf("type" to "integer", "minimum" to -1000000, "maximum" to 1000000, "description" to "scroll 必填。内容原始像素，正数向末尾，负数向开头，不能为 0"),
            "scope" to mapOf("type" to "string", "default" to "auto", "enum" to listOf("auto", "visible", "all"),
                "description" to "query 默认超页时优先可见，visible 仅可见，all 按原控件树顺序"),
            "offset" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 4095, "default" to 0, "description" to "query 续页沿用 scope、limit 和上页 nextOffset"),
            "limit" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 300, "default" to 300),
            "x" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384),
            "y" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384),
            "index" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 4095, "description" to "setText 使用 query 返回的 editIndex"),
            "autofill" to mapOf("type" to "string", "enum" to listOf("suppress", "preserve"), "default" to "suppress",
                "description" to "setText 默认仅写入期间暂停目标框的系统自动填充，preserve 沿用原设置"),
            "value" to mapOf("type" to "string", "maxLength" to 65536),
            "path" to mapOf("type" to "string", "description" to "launch 必填，脚本目录内声明 ui 的 Rhino、QuickJS 或 Node.js 原生界面脚本（.js）。snap 可选，PNG 输出路径，省略自动生成。")
        )
    )
}
