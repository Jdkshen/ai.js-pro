package com.jdkshen.aijspro.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import java.io.File

/** Validate structured tool actions only. Prose and script-side API names are not tool calls. */
internal object SuggestionContractAssertions {
    private val schemas by lazy {
        val file = listOf(File("src/main/assets/mcp/toolkit-apk-schemas.json"),
            File("apps/app/src/main/assets/mcp/toolkit-apk-schemas.json")).first { it.isFile }
        JsonParser().parse(file.readText(Charsets.UTF_8)).asJsonObject
    }

    fun action(action: JsonObject) {
        val tool = action.tString("tool")
        val canonical = McpToolCatalog.canonicalName(tool)
        assertTrue("Unknown suggested tool $tool", canonical in McpToolCatalog.canonicalNames)
        if (action.has("arguments")) {
            assertFalse("Non-executable action must not expose runnable arguments", action.has("executable") && !action.tBool("executable"))
            arguments(canonical, action.getAsJsonObject("arguments"))
        } else {
            assertFalse("Missing runnable arguments for $tool", action.tBool("executable"))
            action.getAsJsonObject("argumentsTemplate")?.let {
                arguments(canonical, it, requireAll = false, placeholders = true)
            }
        }
    }

    fun arguments(tool: String, arguments: JsonObject, requireAll: Boolean = true, placeholders: Boolean = false) {
        val canonical = McpToolCatalog.canonicalName(tool)
        assertTrue("Unknown suggested tool $tool", canonical in McpToolCatalog.canonicalNames)
        val schema = if (canonical in ToolkitReverseTools.names) ToolkitReverseTools.schema(canonical)
            else schemas.getAsJsonObject(canonical) ?: error("No test schema for $canonical")
        val properties = schema.getAsJsonObject("properties") ?: JsonObject()
        if (requireAll) schema.getAsJsonArray("required")?.forEach {
            assertTrue("$tool missing ${it.asString}", arguments.has(it.asString))
        }
        if (schema.get("additionalProperties")?.takeIf { it.isJsonPrimitive }?.asBoolean == false) {
            assertTrue("$tool unknown arguments ${arguments.keySet() - properties.keySet()}",
                arguments.keySet().all { properties.has(it) })
        }
        arguments.entrySet().forEach { (key, value) -> properties.getAsJsonObject(key)?.let {
            assertValue("$tool.$key", value, it, placeholders)
        } }
    }

    private fun assertValue(path: String, value: JsonElement, schema: JsonObject, placeholders: Boolean) {
        if (placeholders && value.isJsonPrimitive && value.asJsonPrimitive.isString &&
            (value.asString.contains("\${") || value.asString.startsWith("<"))) return
        when (schema.get("type")?.asString) {
            "object" -> assertTrue("$path must be object", value.isJsonObject)
            "array" -> {
                assertTrue("$path must be array", value.isJsonArray)
                schema.getAsJsonObject("items")?.let { item -> value.asJsonArray.forEachIndexed { i, child -> assertValue("$path[$i]", child, item, placeholders) } }
            }
            "string" -> assertTrue("$path must be string", value.isJsonPrimitive && value.asJsonPrimitive.isString)
            "boolean" -> assertTrue("$path must be boolean", value.isJsonPrimitive && value.asJsonPrimitive.isBoolean)
            "integer" -> {
                assertTrue("$path must be integer", value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
                val number = value.asBigDecimal
                assertTrue("$path must be integral", number.stripTrailingZeros().scale() <= 0)
                schema.get("minimum")?.let { assertTrue("$path below minimum", number >= it.asBigDecimal) }
                schema.get("maximum")?.let { assertTrue("$path above maximum", number <= it.asBigDecimal) }
            }
        }
        schema.getAsJsonArray("enum")?.let { assertTrue("$path invalid enum $value", it.any { allowed -> allowed == value }) }
    }
}
