package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * MCP-02 regression: vdstatus/vdlist expose read-only backend readiness so "no screen yet"
 * is distinguishable from "Shizuku not running / not authorized / internal ADB not connected",
 * and slot-only calls surface that backend error instead of VD_DISPLAY_CHANGED.
 */
class McpVdBackendStateTest {
    private lateinit var savedStatus: () -> JsonObject
    private lateinit var savedInventory: () -> JsonObject
    private lateinit var savedBackend: () -> JsonObject

    private fun backend(running: Boolean, authorized: Boolean, onDemand: Boolean = false,
                        error: String = "") = ToolkitIo.json(
        "backendRunning" to running, "backendAuthorized" to authorized,
        "backendOnDemand" to onDemand, "backendError" to error)

    private fun idle(name: String = "shizuku") = ToolkitIo.json(
        "ok" to false, "slot" to 1, "displayId" to -1, "width" to -1, "height" to -1, "dpi" to -1,
        "trustedDisplay" to false, "focusIsolated" to false, "backend" to name)

    private fun inventory() = ToolkitIo.json("ok" to true, "backend" to "shizuku",
        "screens" to (1..3).map { slot ->
            ToolkitIo.json("slot" to slot, "displayId" to -1, "ok" to false, "active" to false,
                "width" to -1, "height" to -1, "dpi" to -1, "backend" to "shizuku")
        },
        "systemCheck" to ToolkitIo.json("verified" to true, "residuals" to emptyList<Any>()),
        "phone" to ToolkitIo.json("width" to 1080, "height" to 2400, "dpi" to 440))

    @Before fun setUp() {
        savedStatus = McpVdTool.vdStatusReader
        savedInventory = McpVdTool.vdInventoryReader
        savedBackend = McpVdTool.backendSnapshot
    }

    @After fun tearDown() {
        McpVdTool.vdStatusReader = savedStatus
        McpVdTool.vdInventoryReader = savedInventory
        McpVdTool.backendSnapshot = savedBackend
    }

    @Test fun vdstatusReportsBackendStateAndOnlyAUsableBackendIsIdle() {
        McpVdTool.vdStatusReader = { idle() }
        McpVdTool.vdInventoryReader = { inventory() }
        val args = ToolkitIo.json("op" to "vdstatus")

        McpVdTool.backendSnapshot = { backend(false, false, error = "请启动外部 Shizuku 或在内置 ADB 中配对并启动") }
        val offline = McpVdTool.call(args)
        assertEquals(false, offline["backendRunning"].asBoolean)
        assertEquals(false, offline["backendAuthorized"].asBoolean)
        assertEquals(false, offline["backendOnDemand"].asBoolean)
        assertEquals("请启动外部 Shizuku 或在内置 ADB 中配对并启动", offline["backendError"].asString)
        assertTrue(McpVdTool.isFailure(offline))
        assertFalse("unavailable backend must not look like an idle screen", McpVdTool.idleVdStatus(args, offline))

        McpVdTool.backendSnapshot = { backend(true, false, error = "尚未获得授权，请在 Shizuku 中允许 AI.js Pro") }
        val denied = McpVdTool.call(args)
        assertTrue(denied["backendRunning"].asBoolean)
        assertEquals(false, denied["backendAuthorized"].asBoolean)
        assertFalse(McpVdTool.idleVdStatus(args, denied))

        McpVdTool.backendSnapshot = { backend(true, true) }
        val ready = McpVdTool.call(args)
        assertTrue(ready["backendRunning"].asBoolean)
        assertTrue(ready["backendAuthorized"].asBoolean)
        assertEquals("", ready["backendError"].asString)
        assertTrue(McpVdTool.idleVdStatus(args, ready))

        McpVdTool.backendSnapshot = { backend(false, false, onDemand = true) }
        val standby = McpVdTool.call(args)
        assertTrue(standby["backendOnDemand"].asBoolean)
        assertEquals("", standby["backendError"].asString)
        assertTrue("on-demand standby can still start a screen", McpVdTool.idleVdStatus(args, standby))

        // Old hosts without backend fields keep the old idle semantics; an explicit error is never idle.
        assertTrue(McpVdTool.idleVdStatus(args, idle()))
        assertFalse(McpVdTool.idleVdStatus(args, ToolkitIo.json("op" to "vdstatus", "displayId" to -1, "error" to "VD_STATUS_FAILED")))
        assertFalse(McpVdTool.idleVdStatus(ToolkitIo.json("op" to "vdstop"), ready))
        assertFalse(McpVdTool.idleVdStatus(args, ToolkitIo.json("op" to "vdstatus", "displayId" to 7,
            "backendRunning" to true, "backendAuthorized" to true)))
    }

    @Test fun vdlistCarriesBackendStateWithoutBecomingAFailure() {
        McpVdTool.vdInventoryReader = { inventory() }
        McpVdTool.backendSnapshot = { backend(false, false, error = "请启动外部 Shizuku 或在内置 ADB 中配对并启动") }
        val list = McpVdTool.call(ToolkitIo.json("op" to "vdlist"))
        assertTrue(list["ok"].asBoolean)
        assertFalse(McpVdTool.isFailure(list))
        assertEquals(false, list["backendRunning"].asBoolean)
        assertEquals(false, list["backendAuthorized"].asBoolean)
        assertEquals("请启动外部 Shizuku 或在内置 ADB 中配对并启动", list["backendError"].asString)
        assertEquals(3, list.getAsJsonArray("screens").size())
        assertFalse(list.getAsJsonArray("screens")[0].asJsonObject["floating"].asBoolean)
    }

    @Test fun slotOnlyBindSurfacesTheBackendErrorInsteadOfScreenChanged() {
        val args = ToolkitIo.json("op" to "vdscript", "slot" to 2)
        val target = requireNotNull(McpVdTarget.read("vdscript", args))

        val offline = idle().apply {
            addProperty("slot", 2)
            addProperty("backendRunning", false)
            addProperty("backendAuthorized", false)
            addProperty("backendOnDemand", false)
            addProperty("backendError", "请启动外部 Shizuku 或在内置 ADB 中配对并启动")
        }
        val shizuku = assertThrows(ToolkitException::class.java) { target.bind(args, offline) }
        assertEquals("VD_SHIZUKU_UNAVAILABLE", shizuku.code)
        assertTrue(shizuku.message.orEmpty().contains("Shizuku"))

        val internal = idle("internal-adb").apply {
            addProperty("slot", 2)
            addProperty("backendRunning", false)
            addProperty("backendAuthorized", false)
            addProperty("backendOnDemand", false)
            addProperty("backendError", "请在内置 ADB 中配对并启动服务，确认无线调试已开启")
        }
        val local = assertThrows(ToolkitException::class.java) { target.bind(args, internal) }
        assertEquals("VD_INTERNAL_ADB_UNAVAILABLE", local.code)
        assertTrue(local.message.orEmpty().contains("内置 ADB"))

        val ready = offline.deepCopy().apply {
            addProperty("backendRunning", true)
            addProperty("backendAuthorized", true)
            addProperty("backendError", "")
        }
        assertEquals("VD_DISPLAY_CHANGED", assertThrows(ToolkitException::class.java) { target.bind(args, ready) }.code)

        val standby = offline.deepCopy().apply {
            addProperty("backendOnDemand", true)
            addProperty("backendError", "")
        }
        assertEquals("VD_DISPLAY_CHANGED", assertThrows(ToolkitException::class.java) { target.bind(args, standby) }.code)

        // Legacy status shape (no backend fields) keeps the old screen-change error.
        val legacy = idle().apply { addProperty("slot", 2) }
        assertEquals("VD_DISPLAY_CHANGED", assertThrows(ToolkitException::class.java) { target.bind(args, legacy) }.code)

        // A real status/binding failure is preserved instead of being rewritten.
        val failed = ToolkitIo.json("ok" to false, "slot" to 2, "displayId" to -1,
            "error" to "VD_STATUS_FAILED：IllegalStateException", "code" to "VD_STATUS_FAILED")
        val status = assertThrows(ToolkitException::class.java) { target.bind(args, failed) }
        assertEquals("VD_STATUS_FAILED", status.code)
        assertEquals("VD_STATUS_FAILED：IllegalStateException", status.message)

        // statusForDisplay's neutral VD_DISPLAY_CHANGED keeps the human-readable message.
        val changed = ToolkitIo.json("ok" to false, "displayId" to -1, "error" to "VD_DISPLAY_CHANGED")
        val neutral = assertThrows(ToolkitException::class.java) { target.bind(args, changed) }
        assertEquals("VD_DISPLAY_CHANGED", neutral.code)
        assertTrue(neutral.message.orEmpty().contains("请重新读取 vdlist"))
    }

    @Test fun slotOnlyScriptCallStopsBeforeSubmissionWhenTheBackendIsUnavailable() {
        McpVdTool.vdStatusReader = { idle() }
        McpVdTool.backendSnapshot = { backend(false, false, error = "请启动外部 Shizuku 或在内置 ADB 中配对并启动") }
        var runs = 0
        val error = assertThrows(ToolkitException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "vdscript", "slot" to 1, "path" to "demo.js")) {
                runs++
                it
            }
        }
        assertEquals("VD_SHIZUKU_UNAVAILABLE", error.code)
        assertTrue(error.message.orEmpty().contains("请启动外部 Shizuku"))
        assertEquals(0, runs)
    }

    @Test fun nullSelectorsReachVdstatusAsAbsentWithoutTouchingTheWhitelist() {
        McpVdTool.vdStatusReader = { idle() }
        McpVdTool.vdInventoryReader = { inventory() }
        McpVdTool.backendSnapshot = { backend(true, true) }
        val reply = McpVdTool.call(ToolkitIo.json(
            "op" to "vdstatus", "slot" to null, "displayId" to null, "display" to null))
        assertTrue(reply["backendAuthorized"].asBoolean)
        assertEquals(-1, reply["displayId"].asInt)
        assertTrue(McpVdTool.idleVdStatus(ToolkitIo.json("op" to "vdstatus"), reply))
        assertThrows(McpToolArgException::class.java) {
            McpVdTool.call(ToolkitIo.json("op" to "vdstatus", "displayID" to null))
        }
    }
}
