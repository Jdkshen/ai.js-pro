package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class McpToolDefinitionsTest {
    private fun definition(name: String): JsonObject = JsonObject().apply {
        addProperty("name", name)
        addProperty("description", "读取工具状态。" + "详细说明与示例".repeat(150))
        add("inputSchema", JsonObject().apply {
            addProperty("type", "object")
            add("properties", JsonObject().apply {
                add(if (name == "tool_schema") "tool" else "path", JsonObject().apply {
                    addProperty("type", "string")
                    addProperty("description", "完整参数说明".repeat(80))
                })
            })
        })
    }

    private fun listing(names: List<String> = McpToolCatalog.names): JsonObject = JsonObject().apply {
        add("tools", JsonArray().apply { names.forEach { add(definition(it)) } })
    }

    private fun options(vararg pairs: Pair<String, String>) = JsonObject().apply {
        pairs.forEach { (key, value) -> addProperty(key, value) }
    }

    private fun names(result: JsonObject) = result.getAsJsonArray("tools").map { it.asJsonObject.get("name").asString }

    @Test fun omittedAndFullDetailKeepAllAdvertisedNamesAndExactSchemas() {
        for (params in listOf(null, JsonObject(), options("detail" to "full"))) {
            val result = listing()
            val original = result.getAsJsonArray("tools").deepCopy()
            McpToolDefinitions.applyListing(result, params)
            assertEquals(McpToolCatalog.names, names(result))
            result.getAsJsonArray("tools").forEachIndexed { index, item ->
                assertEquals(original[index].asJsonObject.get("inputSchema"), item.asJsonObject.get("inputSchema"))
                assertEquals(original[index].asJsonObject.get("description"), item.asJsonObject.get("description"))
                assertFalse(original[index].asJsonObject.has("aliasOf"))
            }
            assertEquals("full", result.getAsJsonObject("toolFilter").get("detail").asString)
        }
    }

    @Test fun summaryIsSmallerAndStillHasLegalToolSchemasAndSchemaLookupGuidance() {
        val result = listing()
        val originalBytes = result.toString().toByteArray(Charsets.UTF_8).size
        McpToolDefinitions.applyListing(result, options("detail" to "summary"))
        assertEquals(McpToolCatalog.names, names(result))
        result.getAsJsonArray("tools").forEach { element ->
            val tool = element.asJsonObject
            val name = tool.get("name").asString
            assertEquals("object", tool.getAsJsonObject("inputSchema").get("type").asString)
            assertTrue(tool.get("description").asString.contains("tool_schema"))
            val metadata = tool.getAsJsonObject("_meta").getAsJsonObject("aijs")
            assertEquals(name != "tool_schema", metadata.get("discoveryOnly").asBoolean)
            if (name == "tool_schema") assertEquals(definition(name).get("inputSchema"), tool.get("inputSchema"))
        }
        assertEquals("tool_schema", result.getAsJsonObject("toolFilter").get("schemaTool").asString)
        assertTrue("summary must remove verbose descriptions and schemas", result.toString().toByteArray(Charsets.UTF_8).size < originalBytes / 2)
    }

    @Test fun oldCoreAndGroupsFilteringRemainCompatibleAndCategoryUsesCanonicalAliases() {
        val core = listing()
        McpToolDefinitions.applyListing(core, options("tier" to "core", "groups" to "device"))
        assertEquals(McpToolCatalog.names.filter { it in McpToolCategories.coreToolNames }, names(core))
        val byGroup = listing()
        McpToolDefinitions.applyListing(byGroup, options("groups" to "device"))
        val byCategory = listing()
        McpToolDefinitions.applyListing(byCategory, options("category" to "device"))
        assertEquals(names(byGroup), names(byCategory))
        assertTrue("compatibility aliases must share their canonical category", "captureScreen" in names(byCategory))
        assertTrue(names(byCategory).all { McpToolCategories.categoryFor(it).id == "device" })
    }

    @Test fun coreEndpointPublishesCallableSchemasAndFollowUpToolsWithoutAliases() {
        val result = listing()
        McpToolDefinitions.applyListing(result, null, McpDiscoveryProfile.CORE)

        val names = names(result)
        assertEquals(McpToolDefinitions.coreEndpointToolNames, names.toSet())
        assertTrue(names.containsAll(McpToolCategories.coreToolNames))
        assertTrue(names.containsAll(listOf(
            "tool_schema", "search_api_docs", "read_api_doc", "continue_result", "apk_continue",
            "get_execution", "wait_execution", "read_apk_logs", "get_mcp_log", "app_freeform", "ui_find",
            "skills_list", "skill_read", "privilege_control", "file_search_text", "file_edit_text", "file_append_text",
            "workspace_open", "workspace_read", "workspace_edit_file", "workspace_write", "workspace_write_files",
            "workspace_diff", "workspace_request_apply", "workspace_cancel", "workspace_list", "workspace_mkdir",
        )))
        assertTrue(names.none { it in McpToolCatalog.aliases })
        for (tool in result.getAsJsonArray("tools")) {
            val objectValue = tool.asJsonObject
            val name = objectValue.get("name").asString
            assertEquals(definition(name).get("inputSchema"), objectValue.get("inputSchema"))
        }
        val filter = result.getAsJsonObject("toolFilter")
        assertEquals("core", filter.get("profile").asString)
        assertEquals("full", filter.get("detail").asString)
        assertEquals("/mcp", filter.get("fullListEndpoint").asString)
        assertEquals(names.size, filter.get("profileCount").asInt)
        assertEquals(McpToolCatalog.names.size, filter.get("total").asInt)
        assertEquals(0, result.getAsJsonObject("toolCatalog").get("returnedAliasCount").asInt)
    }

    @Test fun temporaryTestInstructionsSurviveSummaryAndCoreFiltering() {
        for (profile in McpDiscoveryProfile.values()) {
            val result = listing(listOf("run_test", "run_script", "runScript"))
            val tools = result.getAsJsonArray("tools")
            tools[0].asJsonObject.addProperty("description", McpTestWorkspace.TEST_HINT)
            tools[1].asJsonObject.addProperty("description", McpTestWorkspace.RUN_HINT)
            tools[2].asJsonObject.addProperty("description", "高级版兼容名称：" + McpTestWorkspace.RUN_HINT)
            McpToolDefinitions.applyListing(result, options("detail" to "summary", "category" to "script"), profile)
            assertTrue(names(result).containsAll(listOf("run_test", "run_script")))
            assertTrue("run_test" in McpToolCategories.coreToolNames)
            for (tool in result.getAsJsonArray("tools").map { it.asJsonObject }) {
                val brief = tool.get("description").asString
                assertTrue(brief, "testMode:true" in brief)
                if (tool.get("name").asString == "run_test") {
                    assertTrue(brief, "自动" in brief && "清理" in brief)
                    assertEquals(1871, tool.get("sinceBuild").asInt)
                } else assertTrue(brief, "run_test" in brief)
            }
        }
    }

    @Test fun coreEndpointFiltersStayInsideTheProfile() {
        val result = listing()
        McpToolDefinitions.applyListing(result, options("category" to "device", "tier" to "core"), McpDiscoveryProfile.CORE)
        assertEquals(listOf("get_ui_layout", "capture_screen", "vd_control", "android_vm", "app_freeform", "ui_find"), names(result))
        val filter = result.getAsJsonObject("toolFilter")
        assertEquals(McpToolDefinitions.coreEndpointToolNames.size, filter.get("profileCount").asInt)
        assertEquals(6, filter.get("returned").asInt)
    }

    @Test fun categoryAndLegacyFiltersIntersectWithoutAddingDispatchAliases() {
        val result = listing()
        McpToolDefinitions.applyListing(result, options("tier" to "core", "category" to "terminal", "detail" to "summary"))
        assertEquals(McpToolCatalog.names.filter { it in McpToolCategories.coreToolNames && McpToolCategories.categoryFor(it).id == "terminal" }, names(result))
        assertFalse(names(result).contains("terminalExec"))
    }

    @Test fun aliasAndIntroductionMetadataAreAccurateWithoutInventedOldHistory() {
        val result = listing(listOf("capture_screen", "captureScreen", "file_component_list"))
        McpToolDefinitions.applyListing(result, null)
        val tools = result.getAsJsonArray("tools")
        assertTrue(tools[0].asJsonObject.get("aliasOf").isJsonNull)
        assertEquals("capture_screen", tools[1].asJsonObject.get("aliasOf").asString)
        assertTrue(tools[0].asJsonObject.get("sinceBuild").isJsonNull)
        assertTrue(tools[1].asJsonObject.get("sinceBuild").isJsonNull)
        assertEquals(1616, tools[2].asJsonObject.get("sinceBuild").asInt)
        val counts = result.getAsJsonObject("toolCatalog")
        assertEquals(3, counts.get("advertisedCount").asInt)
        assertEquals(2, counts.get("canonicalCount").asInt)
        assertEquals(1, counts.get("aliasCount").asInt)
    }

    @Test fun catalogAndCategoryDualCountsDescribeTheSameAdvertisedSet() {
        val counts = McpToolDefinitions.counts()
        assertEquals(McpToolCatalog.names.size, counts.get("advertisedCount").asInt)
        assertEquals(McpToolCatalog.canonicalNames.size, counts.get("canonicalCount").asInt)
        assertEquals(McpToolCatalog.aliases.size, counts.get("aliasCount").asInt)
        assertTrue(counts.get("acceptedAliasCount").asInt >= counts.get("aliasCount").asInt)
        val categories = McpToolDefinitions.categoryCounts().map { it.asJsonObject }
        assertEquals(counts.get("canonicalCount").asInt, categories.sumOf { it.get("canonicalCount").asInt })
        assertEquals(counts.get("advertisedCount").asInt, categories.sumOf { it.get("advertisedCount").asInt })
        assertEquals(counts.get("aliasCount").asInt, categories.sumOf { it.get("aliasCount").asInt })
    }

    @Test fun invalidNewOptionsFailClearlyAndUnknownCategoryHasAnEmptyDiagnosticResult() {
        for (params in listOf(options("detail" to "brief"), JsonObject().apply { addProperty("detail", true) },
                JsonObject().apply { add("category", JsonArray()) })) {
            try {
                McpToolDefinitions.applyListing(listing(), params)
                fail("invalid extension option accepted")
            } catch (_: IllegalArgumentException) { }
        }
        val unknown = listing()
        McpToolDefinitions.applyListing(unknown, options("category" to "missing"))
        assertTrue(names(unknown).isEmpty())
        assertEquals("missing", unknown.getAsJsonObject("toolFilter").getAsJsonArray("unknownCategories")[0].asString)
    }
}
