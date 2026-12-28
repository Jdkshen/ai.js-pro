package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject

internal enum class McpDiscoveryProfile { FULL, CORE }

/** Pure discovery presentation. Full schemas remain the default for ordinary MCP clients. */
internal object McpToolDefinitions {
    private const val SUMMARY_DESCRIPTION_LIMIT = 48

    /** Follow-up tools that complete the common workflows in the original core list. */
    val coreEndpointToolNames = McpToolCategories.coreToolNames + setOf(
        "get_baseline", "get_mcp_log", "read_apk_logs", "tool_schema",
        "continue_result", "list_executions", "get_execution", "wait_execution",
        "list_engines", "search_api_docs", "read_api_doc", "get_ui_layout", "app_freeform", "ui_find",
        "terminal_stop", "terminal_list", "toolkit_status", "apk_continue", "apk_read_text",
        "skills_list", "skill_read", "privilege_control",
        "file_search_text", "file_append_text",
        "workspace_open", "workspace_read", "workspace_edit_file", "workspace_write", "workspace_write_files",
        "workspace_diff", "workspace_request_apply", "workspace_cancel", "workspace_list", "workspace_mkdir",
    )

    /** Counts describe advertised definitions; dispatch-only spellings have their own counter. */
    fun counts(names: Collection<String> = McpToolCatalog.names): JsonObject {
        val advertised = names.distinct()
        val canonical = advertised.map(McpToolCatalog::canonicalName).distinct()
        return JsonObject().apply {
            addProperty("advertisedCount", advertised.size)
            addProperty("canonicalCount", canonical.size)
            addProperty("aliasCount", advertised.count { McpToolCatalog.canonicalName(it) != it })
            addProperty("acceptedAliasCount", McpToolCatalog.acceptedAliases.size)
            addProperty("historyStatus", "partial")
            addProperty("historyNote", "仅记录已核实的 sinceBuild，null 表示未知。")
        }
    }

    fun categoryCounts(names: Collection<String> = McpToolCatalog.names): JsonArray = JsonArray().apply {
        McpToolCategories.all.forEach { category ->
            val members = names.distinct().filter { McpToolCategories.categoryFor(it).id == category.id }
            add(JsonObject().apply {
                addProperty("id", category.id)
                addProperty("title", category.title)
                addProperty("advertisedCount", members.size)
                addProperty("canonicalCount", members.map(McpToolCatalog::canonicalName).distinct().size)
                addProperty("aliasCount", members.count { McpToolCatalog.canonicalName(it) != it })
            })
        }
    }

    /** Only reliable introduction evidence is recorded; no synthetic history for the old catalog. */
    private fun sinceBuild(name: String): Int? = when (name) {
        "run_test" -> 1871
        "file_transfer_guide" -> 1824
        "file_upload", "file_download", "file_resume" -> 1823
        "execution_archive", "execution_artifacts", "execution_artifact_read",
        "workspace_edit_file", "workspace_write_files", "skills_list", "skill_read",
        "apk_install_status", "apk_install_list", "apk_install_cancel", "apk_install_clear",
        "apk_compare_versions" -> 1769
        "ui_studio" -> 1740
        in ToolkitFileComponents.names -> 1616
        else -> null
    }

    /**
     * Replaces the old tools/list filter, retaining its groups/tier defaults and ordering.
     * detail/category are opt-in server extensions, not assumptions about generic MCP clients.
     */
    fun applyListing(
        result: JsonObject,
        params: JsonObject?,
        profile: McpDiscoveryProfile = McpDiscoveryProfile.FULL,
    ) {
        val original = result.getAsJsonArray("tools") ?: return
        val coreProfile = profile == McpDiscoveryProfile.CORE
        val detail = stringOption(params, "detail")?.lowercase() ?: "full"
        require(detail == "full" || detail == "summary") { "detail 必须为 full 或 summary" }
        val category = stringOption(params, "category")?.takeIf { it.isNotEmpty() }
        val groups = linkedSetOf<String>()
        val rawGroups = params?.get("groups")
        when {
            rawGroups == null -> Unit
            rawGroups.isJsonArray -> rawGroups.asJsonArray.forEach {
                if (it.isJsonPrimitive) it.asString.trim().takeIf(String::isNotEmpty)?.let(groups::add)
            }
            rawGroups.isJsonPrimitive -> rawGroups.asString.split(',').map(String::trim)
                .filter(String::isNotEmpty).forEach(groups::add)
        }
        val tier = params?.get("tier")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.lowercase()
        val valid = McpToolCategories.groupIds().toSet()
        val unknown = groups.filter { it !in valid }
        val names = original.map { it.asJsonObject.get("name").asString }
        val kept = JsonArray()
        val profileGroups = linkedSetOf<String>()
        var profileCount = 0
        original.forEach { element ->
            val definition = element.asJsonObject
            val name = definition.get("name").asString
            val group = McpToolCategories.categoryFor(name)
            if (coreProfile && name !in coreEndpointToolNames) return@forEach
            profileCount++
            profileGroups.add(group.id)
            // Explicit tier=core keeps its legacy selection on /mcp and is already satisfied on /mcp/core.
            val legacyKeep = when {
                tier == "core" -> coreProfile || name in McpToolCategories.coreToolNames
                groups.isNotEmpty() -> group.id in groups
                else -> true
            }
            if (legacyKeep && (category == null || group.id == category)) {
                kept.add(present(definition, detail, group).apply {
                    if (coreProfile && detail == "full") {
                        getAsJsonObject("inputSchema")?.let { McpCompactResponses.describeSchema(name, it) }
                    }
                })
            }
        }
        val applied = coreProfile || tier == "core" || groups.isNotEmpty() || category != null
        result.add("tools", kept)
        result.add("toolFilter", JsonObject().apply {
            addProperty("applied", applied)
            addProperty("detail", detail)
            if (coreProfile) {
                addProperty("profile", "core")
                addProperty("profileCount", profileCount)
                addProperty("fullListEndpoint", "/mcp")
            }
            if (detail == "summary") {
                addProperty("schemaTool", "tool_schema")
                add("schemaArgumentsTemplate", JsonObject().apply { addProperty("tool", "<tools[].name>") })
            }
            if (tier != null) addProperty("tier", tier)
            if (category != null) addProperty("category", category)
            if (applied) {
                add("groups", strings(groups))
                add("unknownGroups", strings(unknown))
            }
            if (category != null && category !in valid) add("unknownCategories", strings(listOf(category)))
            val availableGroups = McpToolCategories.groupIds()
            add("availableGroups", strings(if (coreProfile) availableGroups.filter { it in profileGroups } else availableGroups))
            addProperty("total", original.size())
            addProperty("returned", kept.size())
            addProperty("note", if (coreProfile) {
                "/mcp/core 公布常用工具，未传 detail 时保留完整参数。完整目录在 /mcp，已知工具仍可按名调用。"
            } else {
                "groups/tier/category/detail 是可选服务扩展，仅影响本次发现响应；" +
                    "未传 detail 时保留完整 schema。summary 仅用于发现，调用前用 tool_schema 查询完整参数。"
            })
        })
        result.add("toolCatalog", counts(names).apply {
            val returnedNames = kept.map { it.asJsonObject.get("name").asString }
            addProperty("returnedCount", kept.size())
            addProperty("returnedCanonicalCount", returnedNames.map(McpToolCatalog::canonicalName).distinct().size)
            addProperty("returnedAliasCount", returnedNames.count { McpToolCatalog.canonicalName(it) != it })
        })
    }

    private fun present(source: JsonObject, detail: String, category: McpToolCategory): JsonObject {
        val name = source.get("name").asString
        val canonical = McpToolCatalog.canonicalName(name)
        val output = if (detail == "full") source.deepCopy() else JsonObject().apply {
            addProperty("name", name)
            source.get("title")?.let { add("title", it.deepCopy()) }
            val description = source.get("description")?.asString.orEmpty()
            val brief = description.lineSequence().firstOrNull().orEmpty()
                .substringBefore('。').substringBefore('；').trim()
            addProperty("description", brief.take(SUMMARY_DESCRIPTION_LIMIT)
                + (if (brief.length > SUMMARY_DESCRIPTION_LIMIT) "…" else "") + "。参数见 tool_schema。")
            // MCP Tool requires an object inputSchema even in this optional discovery mode.
            // Keep tool_schema callable without another discovery round trip.
            add("inputSchema", if (name == "tool_schema") source.getAsJsonObject("inputSchema").deepCopy()
                else JsonObject().apply { addProperty("type", "object") })
            source.get("annotations")?.let { add("annotations", it.deepCopy()) }
            add("_meta", JsonObject().apply {
                add("aijs", JsonObject().apply {
                    addProperty("discoveryOnly", name != "tool_schema")
                })
            })
        }
        output.addProperty("category", category.id)
        if (detail == "full") output.addProperty("categoryTitle", category.title)
        if (canonical == name) output.add("aliasOf", JsonNull.INSTANCE) else output.addProperty("aliasOf", canonical)
        val introduced = sinceBuild(name)
        if (introduced == null) output.add("sinceBuild", JsonNull.INSTANCE) else output.addProperty("sinceBuild", introduced)
        return output
    }

    private fun stringOption(params: JsonObject?, key: String): String? {
        val value = params?.get(key) ?: return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$key 必须为字符串" }
        return value.asString.trim()
    }

    private fun strings(values: Collection<String>) = JsonArray().apply { values.forEach(::add) }
}
