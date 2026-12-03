package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** Defaults and response aliases for toolkit calls on the compact MCP endpoint. */
internal object McpToolkitCompactResults {
    const val DEFAULT_PAGE_CHARS = 8192
    private const val JOB_RESULT = "apk_job_result"
    private const val APK_TEXT = "apk_read_text"
    private const val FILE_TEXT = "file_read_text"
    private val pagedTools = setOf(JOB_RESULT, APK_TEXT, FILE_TEXT)

    fun arguments(name: String, args: JsonObject): JsonObject {
        if (name !in pagedTools) return args
        val maxChars = args.get("maxChars")
        // The file toolkit treats null as omitted; APK tools validate it as an invalid number.
        if (maxChars != null && !(name == FILE_TEXT && maxChars.isJsonNull)) return args
        return args.deepCopy().apply { addProperty("maxChars", DEFAULT_PAGE_CHARS) }
    }

    fun deduplicate(name: String, envelope: JsonObject): JsonObject {
        if (name != JOB_RESULT && name != APK_TEXT) return envelope
        val succeeded = envelope.get("ok")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean }
        if (succeeded != true) return envelope
        val data = envelope.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: return envelope
        if (name == JOB_RESULT) {
            if (data.has("defaultMaxChars")) data.addProperty("defaultMaxChars", DEFAULT_PAGE_CHARS)
            val content = data.get("content")
            if (content?.isJsonPrimitive == true && content.asJsonPrimitive.isString && data.get("text") == content) {
                data.remove("text")
            }
        } else {
            val window = data.get("textWindow")?.takeIf { it.isJsonObject }?.asJsonObject ?: return envelope
            val text = data.get("text")
            if (text?.isJsonPrimitive == true && text.asJsonPrimitive.isString && window.get("text") == text) {
                window.remove("text")
            }
        }
        return envelope
    }
}
