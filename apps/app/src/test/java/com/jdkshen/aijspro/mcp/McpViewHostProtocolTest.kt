package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test

class McpViewHostProtocolTest {
    private fun target(action: String, vararg fields: Pair<String, Any>) = McpViewHostProtocol.parse(
        ToolkitIo.json("action" to action, "sessionId" to "s", "targetId" to "node:1:s", *fields))
        .body.getAsJsonObject("params")

    @Test fun neverAcceptATargetOnSessionClose() {
        assertThrows(IllegalArgumentException::class.java) { target("close") }
        assertEquals("node:1:s", target("closeTarget")["targetId"].asString)
        assertThrows(IllegalArgumentException::class.java) {
            McpViewHostProtocol.parse(ToolkitIo.json("action" to "closeTarget", "sessionId" to "s"))
        }
        assertThrows(IllegalArgumentException::class.java) { target("closeTarget", "index" to 0) }
        assertEquals("close", McpViewHostProtocol.parse(ToolkitIo.json("action" to "close", "sessionId" to "s")).action)
    }

    @Test fun queriesAndActionsAgreeOnPagingAndSelection() {
        val page = target("query", "scope" to "all", "offset" to 300, "limit" to 30)
        assertEquals(300, page["offset"].asInt)
        assertEquals("all", page["scope"].asString)
        assertEquals(30, page["limit"].asInt)
        assertEquals("visible", target("query", "scope" to "visible")["scope"].asString)
        assertEquals("two", target("tap", "id" to "two")["id"].asString)
        assertEquals(12345, target("tap", "id" to 12345)["id"].asInt)
        assertEquals(2, target("tap", "text" to "保存", "occurrence" to 2)["occurrence"].asInt)
        assertEquals(-200, target("scroll", "dy" to -200, "id" to "list")["dy"].asInt)
        assertEquals("preserve", target("setText", "index" to 301, "value" to "", "autofill" to "preserve")["autofill"].asString)
        for (pair in listOf("limit" to 301, "offset" to -1, "scope" to "bad", "dy" to 200))
            assertThrows(IllegalArgumentException::class.java) { target("query", pair) }
        for (pair in listOf("occurrence" to 0, "text" to "保存", "x" to 123, "index" to 0))
            assertThrows(IllegalArgumentException::class.java) { target("tap", "id" to "two", pair) }
        for (bad in listOf(0, -1, " ", true, 1.5))
            assertThrows(IllegalArgumentException::class.java) { target("tap", "id" to bad) }
        assertThrows(IllegalArgumentException::class.java) { target("scroll", "dy" to 0) }
        assertThrows(IllegalArgumentException::class.java) { target("scroll", "dy" to "200") }
        assertThrows(IllegalArgumentException::class.java) { target("setText", "value" to "test", "autofill" to "off") }
    }

    @Test fun generationPinsTheEnvelopeAndEmergencyReset() {
        val args = ToolkitIo.json("action" to "reset", "sessionId" to "mine", "generation" to "current")
        val body = McpViewHostProtocol.parse(args).body
        assertEquals("current", body["generation"].asString)
        assertEquals(0, body.getAsJsonObject("params").size())
        assertThrows(IllegalArgumentException::class.java) {
            McpViewHostProtocol.parse(ToolkitIo.json("action" to "state", "generation" to "current"))
        }
        val props = java.util.Properties()
        val ns = "aijs.viewhost.v1.mine."
        args.addProperty("namespace", ns)
        props.setProperty("aijs.viewhost.v1.active", args.toString())
        assertFalse(McpViewHostRecovery.revoke(props, "mine", Long.MAX_VALUE, "previous"))
        assertTrue(McpViewHostRecovery.revoke(props, "mine", Long.MAX_VALUE, "current"))
        assertTrue(props.getProperty(ns + "terminal").contains("current"))
    }

    @Test fun wholeIsOptInAndStrictlyBooleanForSnapshotsOnly() {
        val args = ToolkitIo.json("action" to "snap", "sessionId" to "mine", "targetId" to "p:3")
        fun params() = McpViewHostProtocol.parse(args).body.getAsJsonObject("params")
        assertFalse(params().has("whole"))
        for (value in listOf(true, false)) {
            args.addProperty("whole", value)
            assertEquals(value, params().get("whole").asBoolean)
        }
        args.addProperty("whole", "true")
        assertThrows(IllegalArgumentException::class.java) { params() }
        args.addProperty("whole", 1)
        assertThrows(IllegalArgumentException::class.java) { params() }
        args.addProperty("whole", true)
        args.addProperty("action", "query")
        assertThrows(IllegalArgumentException::class.java) { params() }
        val schema = McpViewHostProtocol.schema().getAsJsonObject("properties").getAsJsonObject("whole")
        assertEquals("boolean", schema.get("type").asString)
        assertFalse(schema.get("default").asBoolean)
    }

    @Test fun emergencyResetOnlyRevokesTheRequestedLiveSessionBeforeItsDeadline() {
        val properties = java.util.Properties()
        val ns = "aijs.viewhost.v1.session."
        val key = "aijs.viewhost.v1.active"
        val original = ToolkitIo.json("sessionId" to "session", "namespace" to ns).toString()
        properties.setProperty(key, original)
        properties.setProperty(ns+"heartbeat", "1")
        properties.setProperty("viewhost.req.user", "keep")
        assertFalse(McpViewHostRecovery.revoke(properties, "session", 1))
        assertFalse(McpViewHostRecovery.revoke(properties, "foreign", Long.MAX_VALUE))
        assertEquals(original, properties.getProperty(key))
        assertTrue(McpViewHostRecovery.revoke(properties, "session", Long.MAX_VALUE))
        assertNull(properties.getProperty(key))
        assertNull(properties.getProperty(ns+"heartbeat"))
        assertTrue(properties.getProperty(ns+"terminal").contains("CONTROL_TIMEOUT"))
        assertEquals("keep", properties.getProperty("viewhost.req.user"))
        assertFalse(McpViewHostRecovery.revoke(properties, "session", Long.MAX_VALUE))
    }

    @Test fun startingControllerAllowsColdInflationAndHonorsShorterDeadlines() {
        val start = ToolkitIo.json("action" to "start")
        assertEquals(12000L, McpViewHostProtocol.parse(start).timeoutMillis)
        start.addProperty("timeoutSeconds", 20)
        assertEquals(12000L, McpViewHostProtocol.parse(start).timeoutMillis)
        start.addProperty("timeoutSeconds", 2)
        assertEquals(2000L, McpViewHostProtocol.parse(start).timeoutMillis)
    }

    @Test fun resetIsSessionScopedAndNormalCommandsCannotInheritColdLaunchTimeouts() {
        val args = ToolkitIo.json("action" to "reset")
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(args) }
        args.addProperty("sessionId", "mine")
        assertEquals(3000L, McpViewHostProtocol.parse(args).timeoutMillis)
        args.addProperty("targetId", "stray")
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(args) }
        for (action in listOf("close", "targets", "state", "query", "tap")) {
            val req = ToolkitIo.json("action" to action, "sessionId" to "mine", "timeoutSeconds" to 30)
            if (action=="query" || action=="tap") req.addProperty("targetId", "target")
            if (action=="tap") req.addProperty("text", "OK")
            assertEquals(3000L, McpViewHostProtocol.parse(req).timeoutMillis)
        }
        assertEquals(15000L, McpViewHostProtocol.parse(ToolkitIo.json("action" to "launch",
            "sessionId" to "mine", "path" to "main.js")).timeoutMillis)
    }

    @Test fun uncertainOutcomeIsReadFromTheBridgeAndTheNestedServiceResponse() {
        assertTrue(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("ok" to false, "unknownOutcome" to true)))
        val nested = ToolkitIo.json("data" to ToolkitIo.json("unknownOutcome" to true))
        assertTrue(McpViewHostProtocol.hasUnknownOutcome(nested))
        assertFalse(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("unknownOutcome" to false)))
        assertFalse(McpViewHostProtocol.hasUnknownOutcome(ToolkitIo.json("data" to "unknownOutcome")))
    }

    @Test fun stateDoesNotInventSessionAndEachRequestHasIndependentIdentity() {
        val first = McpViewHostProtocol.parse(ToolkitIo.json())
        val second = McpViewHostProtocol.parse(ToolkitIo.json())
        assertEquals("state", first.action)
        assertNull(first.sessionId)
        assertFalse(first.body.has("sessionId"))
        assertNotEquals(first.body.get("requestId"), second.body.get("requestId"))
    }

    @Test fun mutationRequiresSessionAndTargetSelectionCannotUseAnActivityName() {
        for (action in McpViewHostProtocol.actions - setOf("state", "start"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to action)) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "host", "sessionId" to "own-session", "name" to "ScriptExecuteActivity")) }
        val host = McpViewHostProtocol.parse(ToolkitIo.json("action" to "host", "sessionId" to "own-session", "targetId" to "123:1:own-session"))
        assertEquals("123:1:own-session", host.body.getAsJsonObject("params").get("targetId").asString)
    }

    @Test fun resizeUsesPhysicalPixelsAndKeepsZeroAutomaticHeight() {
        val r = McpViewHostProtocol.parse(ToolkitIo.json("action" to "resize", "sessionId" to "s", "widthPx" to 720, "heightPx" to 0))
        assertEquals(720, r.body.getAsJsonObject("params").get("widthPx").asInt)
        assertEquals(0, r.body.getAsJsonObject("params").get("heightPx").asInt)
        for (width in listOf<Any>(0, -1, 16385, 1.5, "720", true))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "resize", "sessionId" to "s", "widthPx" to width)) }
    }

    @Test fun coordinatesOrTextAreExplicitAndIncompletePointsFail() {
        val base = ToolkitIo.json("action" to "tap", "sessionId" to "s", "targetId" to "t")
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("x", 1) }) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("text", "OK"); addProperty("x", 1); addProperty("y", 2) }) }
        assertEquals("OK", McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("text", "OK") }).body.getAsJsonObject("params").get("text").asString)
    }

    @Test fun setTextAllowsEmptyValueButRejectsOversizedPayloadAndStringIndexes() {
        val base = ToolkitIo.json("action" to "setText", "sessionId" to "s", "targetId" to "t", "value" to "")
        assertEquals("", McpViewHostProtocol.parse(base).body.getAsJsonObject("params").get("value").asString)
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("index", "0") }) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base.deepCopy().apply { addProperty("value", "x".repeat(65537)) }) }
    }

    @Test fun privatePrototypeCommandsCannotBeInvokedThroughThePublicContract() {
        for (action in listOf("kill", "hostWindow", "startActivity", "banwake", "vhTestZoom"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to action)) }
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "state", "requestId" to "forged")) }
    }

    @Test fun launchIsAnExplicitSessionScopedFileOnlyAction() {
        val base = ToolkitIo.json("action" to "launch", "sessionId" to "own-session")
        val ok = base.deepCopy().apply { addProperty("path", "目录/测试.js") }
        val parsed = McpViewHostProtocol.parse(ok)
        assertEquals("目录/测试.js", parsed.body.getAsJsonObject("params").get("path").asString)
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(base) }
        for (field in listOf("targetId", "launchTicket", "source", "name", "file", "x", "reload"))
            assertThrows(IllegalArgumentException::class.java) {
                McpViewHostProtocol.parse(ok.deepCopy().apply { addProperty(field, "injected") })
            }
        for (path in listOf("", "project.json", "bad\u0000file.js"))
            assertThrows(IllegalArgumentException::class.java) {
                McpViewHostProtocol.parse(ok.deepCopy().apply { addProperty("path", path) })
            }
    }

    @Test fun fitAndTimeoutTypesMatchTheAdvertisedSchema() {
        assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("action" to "fit", "sessionId" to "s", "mode" to "stretch", "uni" to "true")) }
        for (timeout in listOf<Any>(0, 31, 1.5, "15"))
            assertThrows(IllegalArgumentException::class.java) { McpViewHostProtocol.parse(ToolkitIo.json("timeoutSeconds" to timeout)) }
        val schema = McpViewHostProtocol.schema()
        assertFalse(schema.get("additionalProperties").asBoolean)
        assertEquals("integer", schema.getAsJsonObject("properties").getAsJsonObject("widthPx").get("type").asString)
        assertEquals("overlay", McpToolCategories.categoryFor("viewhost_control").id)
        assertEquals("viewhost_control", McpToolCatalog.canonicalName("viewhostControl"))
    }
}
