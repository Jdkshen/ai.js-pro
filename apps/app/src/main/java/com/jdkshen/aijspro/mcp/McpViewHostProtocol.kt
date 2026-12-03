package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.util.UUID

/** Public, pixel-based contract. Prototype-only commands are deliberately not exported. */
internal object McpViewHostProtocol {
    val actions = listOf("state", "start", "targets", "host", "resize", "fit", "query", "tap", "setText", "snap", "restore", "close")
    private val targetActions = setOf("host", "query", "tap", "setText", "snap")
    private val fields = setOf("action", "sessionId", "timeoutSeconds", "targetId", "widthPx", "heightPx", "mode", "uni", "text", "x", "y", "index", "value", "path")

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
        val session = if (args.has("sessionId")) string(args, "sessionId") else null
        require(session == null || session.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "sessionId 无效" }
        require(action in setOf("state", "start") || session != null) { "$action 需要 sessionId" }
        val params = JsonObject()
        (fields - setOf("action", "sessionId", "timeoutSeconds")).forEach { key ->
            args.get(key)?.let { params.add(key, it.deepCopy()) }
        }
        if (action in targetActions || args.has("targetId")) {
            val target = string(args, "targetId")
            require(target.isNotBlank() && target.length <= 256) { "targetId 无效，请从 targets 取得" }
        }
        when (action) {
            "resize" -> {
                integer(args, "widthPx", null, 1, 16384)
                integer(args, "heightPx", 0, 0, 16384)
            }
            "fit" -> {
                require(string(args, "mode") in setOf("scale", "stretch")) { "mode 必须为 scale 或 stretch" }
                if (args.has("uni")) require(args.get("uni").let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }) { "uni 必须为布尔值" }
            }
            "tap" -> {
                val hasText = args.has("text")
                val hasPoint = args.has("x") || args.has("y")
                require(hasText != hasPoint) { "tap 需要 text 或 x/y，二者选一" }
                if (hasText) require(string(args, "text").length in 1..65536) { "text 需要 1..65536 字符" }
                else { integer(args, "x", null, 0, 16384); integer(args, "y", null, 0, 16384) }
            }
            "setText" -> {
                integer(args, "index", 0, 0, 299)
                require(string(args, "value").length <= 65536) { "value 超过 65536 字符" }
            }
            "snap" -> if (args.has("path")) require(string(args, "path").endsWith(".png", true)) { "path 必须为 PNG 文件路径" }
        }
        val timeout = integer(args, "timeoutSeconds", 15, 1, 30) * 1000L
        val body = ToolkitIo.json("action" to action, "requestId" to UUID.randomUUID().toString(), "params" to params)
        if (session != null) body.addProperty("sessionId", session)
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
            "targetId" to mapOf("type" to "string", "description" to "targets 返回的同进程稳定目标标识，不能填 Activity 名称"),
            "timeoutSeconds" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 30, "default" to 15),
            "widthPx" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 16384),
            "heightPx" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384, "description" to "0=自动高度；单位物理像素"),
            "mode" to mapOf("type" to "string", "enum" to listOf("scale", "stretch")),
            "uni" to mapOf("type" to "boolean"),
            "text" to mapOf("type" to "string", "maxLength" to 65536),
            "x" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384),
            "y" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 16384),
            "index" to mapOf("type" to "integer", "minimum" to 0, "maximum" to 299),
            "value" to mapOf("type" to "string", "maxLength" to 65536),
            "path" to mapOf("type" to "string", "description" to "snap 的 PNG 输出，相对 MCP 操作目录；省略则自动生成")
        )
    )
}
