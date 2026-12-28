package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** Applies only to requests made to the opt-in /mcp/core endpoint. */
internal object McpCompactResponses {
    const val DEFAULT_LOG_LIMIT = 30
    const val DEFAULT_LOG_CHARS = 8192
    const val DEFAULT_TERMINAL_CHARS = 8192
    private const val DEFAULT_TEXT_SIZE = 8192
    private const val DUPLICATE_TEXT_THRESHOLD = 1024
    private val defaults = mapOf(
        "read_api_doc" to ToolkitIo.json("maxChars" to 4000, "includeExamples" to false),
        "read_script" to ToolkitIo.json("maxBytes" to DEFAULT_TEXT_SIZE),
        "read_sample" to ToolkitIo.json("maxBytes" to DEFAULT_TEXT_SIZE),
        "workspace_read" to ToolkitIo.json("maxBytes" to DEFAULT_TEXT_SIZE),
        "get_mcp_log" to ToolkitIo.json("maxChars" to DEFAULT_LOG_CHARS),
        "read_apk_logs" to ToolkitIo.json("limit" to DEFAULT_LOG_LIMIT, "maxChars" to DEFAULT_LOG_CHARS),
        "list_executions" to ToolkitIo.json("offset" to 0, "limit" to McpExecutionPages.DEFAULT_LIMIT),
        "get_ui_layout" to ToolkitIo.json("maxNodes" to 80, "maxBytes" to 24 * 1024),
        "ui_find" to ToolkitIo.json("limit" to 10),
        "terminal_read" to ToolkitIo.json("maxChars" to DEFAULT_TERMINAL_CHARS),
        "apk_job_result" to ToolkitIo.json("maxChars" to McpToolkitCompactResults.DEFAULT_PAGE_CHARS),
        "apk_read_text" to ToolkitIo.json("maxChars" to McpToolkitCompactResults.DEFAULT_PAGE_CHARS),
        "file_read_text" to ToolkitIo.json("maxChars" to McpToolkitCompactResults.DEFAULT_PAGE_CHARS),
    )
    private val executionTools = setOf("run_test", "run_script", "get_execution", "wait_execution")

    fun arguments(name: String, args: JsonObject): JsonObject {
        val toolkit = McpToolkitCompactResults.arguments(name, args)
        if (name == "get_ui_layout" && (toolkit.has("pageSize") || toolkit.has("cursor"))) return toolkit
        val configured = defaults[name] ?: return toolkit
        if (configured.keySet().all(toolkit::has)) return toolkit
        return toolkit.deepCopy().apply {
            configured.entrySet().forEach { (key, value) -> if (!has(key)) add(key, value) }
        }
    }

    /** The definition here is an endpoint-local copy, so the legacy catalog stays intact. */
    fun describeSchema(name: String, schema: JsonObject) {
        val properties = schema.getAsJsonObject("properties") ?: return
        defaults[name]?.entrySet()?.forEach { (key, value) ->
            properties.getAsJsonObject(key)?.add("default", value)
        }
        if (name in executionTools) {
            properties.getAsJsonObject("logLimit")?.addProperty("default", DEFAULT_LOG_LIMIT)
            properties.getAsJsonObject("maxLogChars")?.addProperty("default", DEFAULT_LOG_CHARS)
        }
    }

    /** Keep images, errors and unique text untouched. Remove only verifiable duplicate bodies. */
    fun frame(result: JsonObject): JsonObject {
        if (result.get("isError")?.asBoolean == true) return result
        val structured = result.getAsJsonObject("structuredContent") ?: return result
        val data = structured.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        if (data != null && !structured.has("ok") && structured.size() == data.size() + 1 &&
            data.entrySet().all { (key, value) -> structured.get(key) == value }) {
            // Keep the same envelope for every page. The threshold only controls the text.
            result.add("structuredContent", ToolkitIo.ok(data))
        }
        val content = result.getAsJsonArray("content") ?: return result
        if (content.size() != 1) return result
        val block = content[0].asJsonObject
        if (block.get("type")?.asString != "text") return result
        val text = block.get("text")?.asString ?: return result
        if (text.length < DUPLICATE_TEXT_THRESHOLD) return result
        val hasSameBody = data?.entrySet()?.any { (_, value) ->
            value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString == text
        } == true
        if (!hasSameBody && text != data?.toString() && text != structured.toString()) return result
        // A successful RPC can still be a failed script or an unfinished cleanup.
        val run = if (structured.has("testCleanup")) structured else data
        if (run?.get("testCleanup")?.isJsonObject == true && run.has("executionId")) {
            val receipt = JsonObject()
            for (field in listOf("executionId", "status", "timedOut", "testCleanup")) {
                run.get(field)?.let { receipt.add(field, it) }
            }
            block.addProperty("text", receipt.toString())
        } else {
            block.addProperty("text", "调用成功。完整结果见 structuredContent。")
        }
        return result
    }
}
