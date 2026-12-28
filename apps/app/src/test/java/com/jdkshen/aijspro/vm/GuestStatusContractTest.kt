package com.jdkshen.aijspro.vm

import com.google.gson.JsonObject
import com.jdkshen.aijspro.mcp.McpGuestControls
import com.jdkshen.aijspro.mcp.McpToolArgException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GuestStatusContractTest {
    @Test fun vmosPinDoesNotPermitReconnectionOrCrossBackendDispatch() {
        VmosGuestVm.requireConnection(null, "current")
        VmosGuestVm.requireConnection("current", "current")
        for (actual in listOf(null, "replacement")) {
            assertThrows(IllegalStateException::class.java) {
                VmosGuestVm.requireConnection("old", actual)
            }
        }
        assertThrows(IllegalStateException::class.java) { VmosGuestVm.disconnect("stale") }
        val pin = JsonObject().apply { addProperty("connectionId", "conn") }
        for (op in listOf("screenshot", "files", "diagnose")) {
            McpGuestControls.validate(pin, op, "vmos")
            assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(pin, op, "internal") }
        }
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(pin, "status", "vmos") }
        pin.addProperty("connectionId", "")
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(pin, "screenshot", "vmos") }
    }

    @Test fun capabilityAndTransportDoNotImplyReadiness() {
        for (phase in listOf("STARTING", "PAUSED", "STOPPED", "FAILED", "RUNNING")) {
            val status = GuestCapabilities.status("internal", mapOf(
                "state" to phase, "active" to (phase in setOf("STARTING", "PAUSED", "RUNNING")),
                "screenAvailable" to (phase == "RUNNING")))
            assertEquals(phase == "RUNNING", status["screenAvailable"])
            assertEquals(false, (status["capabilities"] as Map<*, *>)["connectionPinSupported"])
            assertEquals("internal_provider", status["controlTransport"])
        }
        assertEquals(true, (VmosGuestVm.status()["capabilities"] as Map<*, *>)["connectionPinSupported"])
    }

    @Test fun bothStatusBridgesKeepIdentityAndBackendSpecificFields() {
        val lite = GuestCapabilities.status("internal", mapOf("state" to "NO_RUNTIME", "runtimeVersion" to 0))
        val vmos = VmosGuestVm.status()
        for ((backend, status) in mapOf("internal" to lite, "vmos" to vmos)) {
            // PocBridge converts the native maps to JSONObject before sending to Flutter.
            val json = JSONObject(status)
            assertEquals(backend, json.getString("backend"))
            assertEquals(if (backend == "internal") "internal_provider" else "adb", json.getString("controlTransport"))
            assertFalse(json.getBoolean("active"))
            assertFalse(json.getBoolean("screenAvailable"))
            val summary = json.getJSONObject("capabilities")
            assertEquals(backend == "internal", summary.getBoolean("sessionPinned"))
            assertEquals(backend == "internal", summary.getBoolean("incrementalPreview"))
            assertEquals(backend == "vmos", summary.getBoolean("manualConnection"))
            assertTrue(summary.getJSONArray("supportedActions").length() > 0)
        }
        assertEquals("NO_RUNTIME", lite["state"])
        assertEquals(0, lite["runtimeVersion"])
        assertEquals("DISCONNECTED", vmos["state"])
        assertEquals("local_tcp", vmos["adbTransport"])
    }

    @Test fun publicActionsMatchStatusAndValidationOnBothBackends() {
        for (backend in listOf("internal", "vmos")) {
            val live = GuestCapabilities.status(backend, mapOf(
                "state" to "RUNNING", "active" to true, "screenAvailable" to true))
            assertEquals(true, live["active"])
            assertEquals(true, live["screenAvailable"])
            val summary = live["capabilities"] as Map<*, *>
            val details = McpGuestControls.capabilities(backend)
            val actions = details["actions"] as Map<*, *>
            assertEquals(actions.keys, (summary["supportedActions"] as List<*>).toSet())
            for (key in summary.keys - "supportedActions") assertEquals(summary[key], details[key])
            for (action in McpGuestControls.actions) {
                if (action !in actions) {
                    assertThrows(McpToolArgException::class.java) {
                        McpGuestControls.validate(JsonObject(), action, backend)
                    }
                    continue
                }
                val args = JsonObject()
                val fields = (actions[action] as Map<*, *>)["required"] as List<*>
                for (field in fields.filterIsInstance<String>()) {
                    when (field) {
                        "x", "y", "endX", "endY" -> args.addProperty(field, 1)
                        "key" -> args.addProperty(field, "home")
                        "show" -> args.addProperty(field, false)
                        else -> args.addProperty(field, "test")
                    }
                }
                McpGuestControls.validate(args, action, backend)
                for (field in fields.filterIsInstance<String>()) {
                    val missing = args.deepCopy().apply { remove(field) }
                    assertThrows(McpToolArgException::class.java) {
                        McpGuestControls.validate(missing, action, backend)
                    }
                }
            }
        }
    }
}
