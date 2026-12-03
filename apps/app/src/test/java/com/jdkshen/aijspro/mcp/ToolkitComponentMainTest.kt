package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolkitComponentMainTest {
    @Test
    fun smaliAdviceUsesRealContextAndDoesNotInventMissingSessionIds() {
        val context = ToolkitIo.json("workspaceId" to "real-workspace", "editSessionId" to "real-session")
        val action = ToolkitComponentMain.resultWarnings("", 0, 0, "dex_class:Lfixture/A;", context)
            .getAsJsonArray("nextActions").single().asJsonObject
        assertTrue(action.tBool("executable"))
        assertEquals("real-workspace", action.getAsJsonObject("arguments").tString("workspaceId"))
        assertEquals("real-session", action.getAsJsonObject("arguments").tString("editSessionId"))
        SuggestionContractAssertions.action(action)

        val missingSession = ToolkitComponentMain.resultWarnings("", 0, 0, "dex_class:Lfixture/A;",
            ToolkitIo.json("workspaceId" to "real-workspace")).getAsJsonArray("nextActions").single().asJsonObject
        assertFalse(missingSession.tBool("executable"))
        assertFalse(missingSession.has("arguments"))
        assertEquals(listOf("editSessionId"), missingSession.getAsJsonArray("missingArguments").map { it.asString })
        assertFalse(missingSession.getAsJsonObject("argumentsTemplate").has("editSessionId"))
        SuggestionContractAssertions.action(missingSession)
    }

    @Test
    fun continuationKeepsWorkspaceDexAndOffsetInRunnableArguments() {
        val context = ToolkitIo.json("workspaceId" to "real-workspace", "dexEntry" to "classes2.dex")
        val action = ToolkitComponentMain.resultWarnings("0123456789", 0, 5,
            "dex_method:Lfixture/A;->a()V", context).getAsJsonArray("nextActions").single().asJsonObject
        assertEquals("apk_decompile_method", action.tString("tool"))
        assertEquals(5, action.getAsJsonObject("arguments").get("offset").asInt)
        assertEquals("classes2.dex", action.getAsJsonObject("arguments").tString("dexEntry"))
        SuggestionContractAssertions.action(action)
    }

    @Test
    fun childWithoutContextOffersOnlyAnExplicitTemplate() {
        val action = ToolkitComponentMain.resultWarnings("0123456789", 0, 5, "dex_class:Lfixture/A;")
            .getAsJsonArray("nextActions").single().asJsonObject
        assertFalse(action.tBool("executable"))
        assertFalse(action.has("arguments"))
        assertEquals(listOf("workspaceId"), action.getAsJsonArray("missingArguments").map { it.asString })
        SuggestionContractAssertions.action(action)
    }

    @Test
    fun emptyDecompileResultIsWarnedAndPointsToSmali() {
        val warning = ToolkitComponentMain.resultWarnings("", 0, 0, "dex_class:Lorg/opencv/core/Core\$MinMaxLocResult;")
        assertEquals("EMPTY_RESULT", warning.tString("warningCode"))
        assertTrue(warning.tBool("emptyResult"))
        assertTrue(warning.tString("warningHint").contains("apk_read_text"))
        assertTrue(warning.getAsJsonArray("nextActions").any {
            it.asJsonObject.tString("tool") == "apk_read_text"
        })
    }

    @Test
    fun truncatedDecompileResultIsWarnedWithOffsetAndActions() {
        val code = "x".repeat(300_000)
        val warning = ToolkitComponentMain.resultWarnings(code, 0, 200_000, "dex_class:Lfixture/Huge;")
        assertEquals("RESULT_TRUNCATED", warning.tString("warningCode"))
        assertTrue(warning.tBool("truncated"))
        assertFalse(warning.tBool("emptyResult"))
        assertTrue(warning.tString("warningHint").contains("offset=200000"))
        assertTrue(warning.getAsJsonArray("nextActions").any {
            it.asJsonObject.tString("tool") == "apk_decompile_class" &&
                it.asJsonObject.get("offset").asInt == 200_000
        })
    }

    @Test
    fun completeDecompileResultHasNoWarning() {
        val warning = ToolkitComponentMain.resultWarnings("class A {}", 0, 11, "dex_class:Lfixture/A;")
        assertEquals("", warning.tString("warningCode"))
        assertFalse(warning.tBool("truncated"))
        assertFalse(warning.tBool("emptyResult"))
    }

    @Test
    fun jadxFailureCodesDistinguishClassNotFound() {
        assertEquals("JADX_CLASS_NOT_FOUND", jadxFailureCode("java.lang.IllegalStateException: JADX未找到类：Lx;"))
        assertEquals("JADX_METHOD_NOT_FOUND", jadxFailureCode("java.lang.IllegalStateException: JADX未找到精确方法"))
        assertEquals("JADX_DECOMPILE_FAILED", jadxFailureCode("jadx crash"))
    }
}
