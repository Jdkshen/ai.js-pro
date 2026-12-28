package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.math.BigDecimal

/**
 * Classifies existing blocking calls after HTTP/RPC validation. Tool arguments are still validated by the router.
 *
 * P0-02 T2：同步阻塞不只 wait_execution 一类。
 * - 没有 background 开关、调用即同步阻塞的 native_session_query / native_resident_* / viewhost_control 直接归 wait 槽；
 * - schema 带 background（默认 true→后台 job 立刻返回 jobId）的工具，只有显式 background:false 才走同步执行；
 * - **不按 timeoutSeconds/timeoutMillis 一刀切**：默认后台 job 和 readOnly/普通工具也会带这些参数，
 *   一概路由会把 2 槽 wait 池打满（本项要避免的正是这个）。
 */
internal object McpRequestWaits {
    private val always = setOf("wait_execution", "list_engine_api", "probe_engine_api",
        "engine_api_diff", "call_engine_api", "ui_wait")
    /** 无 background 开关、同步执行的会话/原生/ViewHost 工具（timeout 最长 600000ms / viewhost 30s）。 */
    private val syncBlocking = setOf("native_session_query", "native_resident_command",
        "native_resident_batch", "viewhost_control")

    fun mayBlock(request: JsonObject): Boolean {
        if (request.get("method")?.asString != "tools/call") return false
        val params = request.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val name = params.get("name")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return false
        val tool = McpToolCatalog.canonicalName(name)
        if (tool in always || tool in syncBlocking) return true
        val args = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        if (backgroundFalse(args)) return true
        return when (tool) {
            "vd_control" -> McpVdScript.matches(args) || args.get("op")?.takeIf { it.isJsonPrimitive }
                ?.asString?.trim()?.lowercase() in setOf("vdfloat", "pip", "vdmulti", "vdcompare", "vdtriple")
            "run_test", "run_script" -> args.get("wait")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: (tool == "run_test")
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

    /** 只有显式布尔 false 才算同步执行；缺省/true/字符串 "false"/0 都不是。 */
    private fun backgroundFalse(args: JsonObject): Boolean {
        val value = args.get("background") ?: return false
        return value.isJsonPrimitive && value.asJsonPrimitive.isBoolean && !value.asBoolean
    }
}
