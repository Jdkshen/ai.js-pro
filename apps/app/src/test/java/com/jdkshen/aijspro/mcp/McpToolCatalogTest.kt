package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolCatalogTest {
    @Test
    fun publicToolContractContainsCanonicalToolsAndAllProAliases() {
        assertEquals(246, McpToolCatalog.canonicalNames.size)
        for (name in listOf("file_transfer_guide", "file_upload", "file_download", "file_resume")) {
            assertTrue(name in McpToolDefinitions.coreEndpointToolNames)
            assertEquals("toolkit", McpToolCategories.categoryFor(name).id)
        }
        // 2026-11-13 改名兼容钉子：旧的 snake_case 名必须仍能调到新工具（老客户端/老 prompt 不断）
        assertEquals("learn_aijspro_skill", McpToolCatalog.canonicalName("learn_autojs_skill"))
        assertEquals(258, McpToolCatalog.names.size)
        assertEquals(McpToolCatalog.names.size, McpToolCatalog.names.toSet().size)
        assertTrue(McpToolCatalog.names.all { it.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*")) })
        assertEquals("get_status", McpToolCatalog.names.first())
        assertEquals("workspace_cleanup", McpToolCatalog.canonicalNames[32])
        assertEquals("run_test", McpToolCatalog.canonicalName("runTest"))
        assertEquals("closeOverlays", McpToolCatalog.names.last())
        assertTrue("shell_rish" in McpToolCatalog.canonicalNames)
        assertTrue("app_freeform" in McpToolCatalog.canonicalNames)
        assertTrue("android_vm" in McpToolCatalog.canonicalNames)
        assertTrue("file_component_remove" in McpToolCatalog.canonicalNames)
        assertEquals("fileComponentRemove", McpToolCatalog.dispatchAliases.getValue("file_component_remove"))
        assertEquals("shellRish", McpToolCatalog.dispatchAliases.getValue("shell_rish"))
        assertTrue("shellRish" !in McpToolCatalog.names)
        assertEquals(setOf("getUiLayout", "captureScreen", "checkSyntax", "runScript", "learnAutoJsSkill", "learn_autojs_skill", "learnAutojsSkill", "stopAllScripts", "getMcpLog", "listOverlays", "closeOverlays", "vd"), McpToolCatalog.aliases.keys)
        McpToolCatalog.aliases.forEach { (alias, canonical) ->
            assertTrue(canonical in McpToolCatalog.canonicalNames)
            assertEquals(canonical, McpToolCatalog.canonicalName(alias))
        }
    }

    @Test
    fun learnAutoJsSkillKeepsProSpellingAndAlsoAcceptsDeterministicCamelCase() {
        assertEquals("learn_aijspro_skill", McpToolCatalog.canonicalName("learnAutoJsSkill"))
        assertEquals("learn_aijspro_skill", McpToolCatalog.canonicalName("learnAutojsSkill"))
        assertTrue("learnAutoJsSkill" in McpToolCatalog.names)
        // 2026-11-13：learnAutojsSkill 现在是**正式兼容别名**（进 aliases ⇒ 会出现在 names/tools/list），
        // 不再是「只派发不广播的 dispatch 别名」⇒ 断言从 !in 改成 in。
        assertTrue("learnAutojsSkill" in McpToolCatalog.names)
        assertEquals(258, McpToolCatalog.names.size)
        assertEquals(McpToolCatalog.names.size, McpToolCatalog.names.toSet().size)
    }

    @Test
    fun everyCanonicalToolHasADeterministicCamelCaseDispatchAliasWithoutGrowingTheList() {
        assertEquals(246, McpToolCatalog.dispatchAliases.size)
        McpToolCatalog.canonicalNames.forEach { canonical ->
            val alias = McpToolCatalog.dispatchAliases.getValue(canonical)
            assertEquals(camelCase(canonical), alias)
            assertTrue(alias.matches(Regex("[a-z][a-zA-Z0-9]*")))
            assertEquals(canonical, McpToolCatalog.canonicalName(alias))
            assertEquals(canonical, McpToolCatalog.canonicalName(canonical))
        }
        assertEquals("getStatus", McpToolCatalog.dispatchAliases.getValue("get_status"))
        assertEquals("workspaceRequestApply", McpToolCatalog.dispatchAliases.getValue("workspace_request_apply"))
        // Dispatch-only aliases must not appear a second time in tools/list.
        val extraDispatchNames = McpToolCatalog.dispatchAliases.values.toSet() - McpToolCatalog.aliases.keys
        assertTrue(extraDispatchNames.isNotEmpty())
        assertTrue(extraDispatchNames.none { it in McpToolCatalog.names })
    }

    private fun camelCase(name: String) = name.split('_').mapIndexed { index, part ->
        if (index == 0) part else part.replaceFirstChar { it.uppercaseChar() }
    }.joinToString("")
}
