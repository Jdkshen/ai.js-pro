package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Pure safety checks over the actual Android entry points; never closes a window or stops a task. */
class McpCloseOverlaysSafetyTest {
    private val app = File("src/main/java/com/jdkshen/aijspro/mcp/McpTools.kt")
    private val registry = File("../../modules/engine/src/main/java/com/stardust/autojs/overlay/OverlayRegistry.java")

    private data class Block(val body: String, val end: Int)

    /** Match balanced code braces while ignoring comments, strings and character literals. */
    private fun block(source: String, after: String): Block {
        val at = source.indexOf(after)
        assertTrue("Missing source entry: $after", at >= 0)
        val open = source.indexOf('{', at + after.length)
        assertTrue("Missing body: $after", open >= 0)
        var depth = 1
        var i = open + 1
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                source.startsWith("/*", i) -> i = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                source.startsWith("\"\"\"", i) -> i = source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 }
                source[i] == '"' || source[i] == '\'' -> {
                    val quote = source[i++]
                    while (i < source.length) {
                        if (source[i] == '\\') i += 2
                        else if (source[i++] == quote) break
                    }
                }
                source[i] == '{' -> { depth++; i++ }
                source[i] == '}' -> {
                    depth--
                    if (depth == 0) return Block(source.substring(open + 1, i), i + 1)
                    i++
                }
                else -> i++
            }
        }
        throw AssertionError("Unbalanced body: $after")
    }

    private fun withoutComments(source: String) = source
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .replace(Regex("//[^\\r\\n]*"), "")

    private fun noTaskStop(source: String) {
        val code = withoutComments(source)
        for (forbidden in listOf(
            "HostScripts", "stopAllScripts", "stopAllHostScripts",
            "stopScript", "forceStop", "killProcess", "Node24Service", "NodeUiRenderService",
        )) assertFalse("Overlay-only branch must not reach $forbidden", code.contains(forbidden))
        assertFalse("Overlay-only branch must not mutate the MCP task table", code.contains("runs"))
    }

    @Test fun noArgumentsOnlyRemoveRegisteredViewsAndReportZeroStoppedTasks() {
        val body = block(app.readText(), "private fun closeOverlays(args: JsonObject)").body
        assertTrue(body.contains("args.stringOr(\"executionId\", \"\")"))
        val targeted = block(body, "if (executionId.isNotEmpty())")
        val remaining = body.substring(targeted.end)
        assertTrue("Empty executionId must use the overlay-only else branch", remaining.trimStart().startsWith("else"))
        val local = block(remaining, "else").body
        assertTrue(local.contains("OverlayRegistry.closeAll(\"mcp_close_overlays\")"))
        assertTrue(local.contains("addProperty(\"stopped\", 0)"))
        assertTrue(local.contains("OverlayStateReader.countAggregated(context)"))
        noTaskStop(local)
    }

    @Test fun explicitExecutionIdKeepsTheExistingTargetedStopAndOwnerFallback() {
        val body = block(app.readText(), "private fun closeOverlays(args: JsonObject)").body
        val targeted = block(body, "if (executionId.isNotEmpty())").body
        assertTrue(targeted.contains("val record = execution(executionId)"))
        val lookup = block(app.readText(), "private fun execution(id: String)").body
        assertTrue(lookup.contains("runs[id]?.let { return it }"))
        assertTrue(lookup.contains("executionIdentity.missingCode(id)"))
        assertTrue(lookup.contains("throw ToolkitException(code, message, \"executionId\")"))
        val active = block(targeted, "if (record.status in ACTIVE_STATES)").body
        assertTrue(active.contains("stopScript(JsonObject().apply { addProperty(\"executionId\", executionId) })"))
        assertTrue(targeted.contains("OverlayRegistry.closeByOwner(engineId, \"mcp_close_overlays\")"))
        assertTrue(targeted.contains("getTag(\"host.process\") == null"))
        assertFalse(targeted.contains("OverlayRegistry.closeAll("))
        assertFalse(targeted.contains("HostScripts"))
        assertFalse(targeted.contains("stopAllScripts("))
    }

    @Test fun stopScriptReportsAcceptedStopWithoutReplacingStatus() {
        val body = block(app.readText(), "private fun stopScript(args: JsonObject)").body
        assertTrue(body.contains("addProperty(\"stopRequested\", true)"))
        assertTrue(body.contains("addProperty(\"alreadyStopping\", !requested)"))
        assertTrue(body.contains("runJson(record)"))
        assertTrue(body.contains("addProperty(\"overlayClosed\", overlayClosed)"))
    }

    @Test fun registryCloseChainContainsViewRemovalAndNoTaskOrCrossProcessStop() {
        val source = registry.readText()
        val closeAll = block(source, "public static int closeAll(String reason)").body
        assertTrue(closeAll.contains("new ArrayList<>(ENTRIES)"))
        assertTrue(closeAll.contains("ENTRIES.clear()"))
        assertTrue(closeAll.contains("closeEntries(targets, reason)"))
        val entries = block(source, "private static int closeEntries(").body
        assertTrue(entries.contains("removeNow(entry)"))
        val remove = block(source, "private static void removeNow(").body
        assertTrue(remove.contains("wm.removeViewImmediate(view)"))
        assertTrue(remove.contains("removeFromWindowManagerGlobal(view)"))
        val fallback = block(source, "private static void removeFromWindowManagerGlobal(").body
        val chain = closeAll + entries + remove + fallback
        noTaskStop(chain)
        for (ipc in listOf("sendBroadcast(", "startService(", "getContentResolver(", "contentResolver")) {
            assertFalse("Registry close is process-local, not an IPC operation: $ipc", chain.contains(ipc))
        }
    }
}
