package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.math.BigDecimal

/** Classifies existing blocking calls after HTTP/RPC validation. Tool arguments are still validated by the router. */
internal object McpRequestWaits {
    private val always = setOf("wait_execution", "list_engine_api", "probe_engine_api",
        "engine_api_diff", "call_engine_api", "ui_wait")

    fun mayBlock(request: JsonObject): Boolean {
        if (request.get("method")?.asString != "tools/call") return false
        val params = request.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val name = params.get("name")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return false
        val tool = McpToolCatalog.canonicalName(name)
        if (tool in always) return true
        val args = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        return when (tool) {
            "run_script" -> args.get("wait")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
            "terminal_exec", "terminal_read", "apk_job_status" -> positiveWait(args)
            else -> false
        }
    }

    private fun positiveWait(args: JsonObject): Boolean {
        val value = args.get("waitMillis")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?: return false
        return runCatching {
            val number: BigDecimal = value.asBigDecimal
            number.signum() > 0
        }.getOrDefault(false)
    }
}
