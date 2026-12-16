package com.jdkshen.aijspro.ui.editor

import com.jdkshen.aijspro.mcp.McpUiStudio
import com.jdkshen.aijspro.mcp.ToolkitException
import com.jdkshen.aijspro.mcp.ToolkitIo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class StudioPreviewBusyTest {
    @Test fun occupiedSlotRejectsOnlyTheContenderAndSameRequestCanRetry() {
        val requests = listOf(
            ToolkitIo.json("action" to "preview", "output" to "image", "document" to ToolkitIo.json("version" to 2)),
            ToolkitIo.json("action" to "project_preview", "source" to "ui.layout(<text/>)"),
            ToolkitIo.json("action" to "android_preview", "path" to "工程/app/src/main/res/layout/page.xml")
        )
        for (args in requests) {
            val slot = AtomicBoolean()
            fun render() = McpUiStudio.call(args, { fail("unexpected write") }) {
                StudioBridge.enterPreview(slot)
                try { JSONObject().put("output", "image") } finally { slot.set(false) }
            }
            StudioBridge.enterPreview(slot)
            val failure = assertThrows(ToolkitException::class.java) { render() }
            assertEquals("PREVIEW_BUSY", failure.code)
            assertTrue(failure.retrySameArguments)
            assertNull(failure.argument)
            assertTrue("contender must not release the active render", slot.get())
            slot.set(false)
            assertEquals("image", render()["output"].asString)
        }
    }

    @Test fun argumentErrorsRemainDistinctEvenWithTheSameMessage() {
        val args = ToolkitIo.json("action" to "preview", "document" to "{}", "output" to "image")
        val invalid = IllegalArgumentException(StudioBridge.PreviewBusyException().message)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            McpUiStudio.call(args, { fail("unexpected write") }) { throw invalid }
        }
        assertSame(invalid, failure)
        assertFalse(ToolkitException("INVALID_ARGUMENT", "invalid").retrySameArguments)
    }
}
