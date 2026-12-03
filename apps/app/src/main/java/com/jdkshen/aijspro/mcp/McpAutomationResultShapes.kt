package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Result framing only: this helper never reads the service or dispatches a gesture. */
internal object McpAutomationResultShapes {
    fun gestureProbe(payload: JsonObject): JsonObject {
        // Keep an existing MCP result intact, including image content and error metadata.
        if (payload.get("content")?.isJsonArray == true) return payload
        val failed = payload.get("ok")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean } == true
        val error = payload.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
        val code = error?.get("code")?.asString
            ?: payload.get("errorCode")?.asString
            ?: payload.get("reasonCode")?.asString
            ?: "INTERNAL_ERROR"
        val message = error?.get("message")?.asString
            ?: payload.get("message")?.asString
            ?: "手势探针失败"
        val actions = payload.get("nextActions")?.takeIf { it.isJsonArray }?.asJsonArray?.deepCopy() ?: JsonArray()
        val structured = when {
            // A business envelope still needs content, but must not become data.data.
            payload.has("data") && payload.has("ok") -> payload.deepCopy()
            failed -> ToolkitIo.fail(code, message, payload.deepCopy(), actions)
            else -> ToolkitIo.ok(payload.deepCopy(), actions)
        }
        return JsonObject().apply {
            add("content", JsonArray().apply {
                add(ToolkitIo.json("type" to "text", "text" to payload.toString()))
            })
            add("structuredContent", structured)
            if (failed) {
                addProperty("isError", true)
                addProperty("errorCode", code)
                error?.get("argument")?.let { add("argument", it.deepCopy()) }
            }
        }
    }
}
