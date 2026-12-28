package com.jdkshen.aijspro.mcp

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Properties

class McpViewHostMailboxTest {
    private companion object {
        const val INDEX = "aijs.viewhost.v1.active"
        const val NS = "aijs.viewhost.v1.session."
        val gson = Gson()
    }

    // Emulate the controller on wake, without timers or a polling thread.
    // Count writes even when the caller removes a timed-out request.
    private class Controller : Properties() {
        val record = ToolkitIo.json("sessionId" to "session", "generation" to "gen",
            "namespace" to NS, "correlationVersion" to 2, "active" to true,
            "ownerId" to "owner", "status" to "ready", "lifecycle" to "READY")
        val posted = mutableListOf<JsonObject>()
        var respond: ((JsonObject) -> Unit)? = {}

        fun ready(): Controller = apply {
            setProperty(INDEX, record.toString())
            setProperty(NS + "heartbeat", System.currentTimeMillis().toString())
        }

        override fun setProperty(key: String, value: String): Any? {
            val previous = super.setProperty(key, value)
            if (key.startsWith(NS + "req.")) posted += gson.fromJson(value, JsonObject::class.java)
            if (key == NS + "wake") {
                val command = posted.last()
                assertEquals(command.toString(), getProperty(NS + "req." + value))
                assertEquals(command["seq"].asString, value)
                respond?.let { customize ->
                    val reply = ToolkitIo.json("ok" to true, "data" to ToolkitIo.json("active" to true))
                    for (field in listOf("seq", "requestId", "sessionId", "generation"))
                        reply.add(field, command[field])
                    customize(reply)
                    setProperty(NS + "res." + value, reply.toString())
                }
            }
            return previous
        }

        fun assertDrained(count: Int) {
            assertEquals(count, posted.size)
            assertFalse(stringPropertyNames().any { it.contains(".req.") || it.contains(".res.") })
        }
    }

    private fun request(action: String = "tap") = ToolkitIo.json("action" to action,
        "requestId" to "outer", "deadlineMs" to System.currentTimeMillis() + 500L,
        "timeoutMs" to 500, "sessionId" to "session", "generation" to "gen",
        "params" to when (action) {
            "state", "targets" -> JsonObject()
            "tap" -> ToolkitIo.json("targetId" to "tab", "id" to "ok")
            "setText" -> ToolkitIo.json("targetId" to "tab", "value" to "private-input")
            "scroll" -> ToolkitIo.json("targetId" to "tab", "dy" to 42)
            else -> ToolkitIo.json("targetId" to "tab")
        })

    private fun assertUncertain(reply: JsonObject?, code: String) {
        assertNotNull("already posted requests must not fall back to client.js", reply)
        assertFalse(reply!!["ok"].asBoolean)
        assertEquals(code, reply.getAsJsonObject("error")["code"].asString)
        assertTrue(reply["unknownOutcome"].asBoolean)
        assertFalse(reply["retrySameArguments"].asBoolean)
    }

    @Test fun lostMarkerAndStalledRevisionDoNotRepeatWrites() {
        val c = Controller()
        c.record.addProperty("acceptedRevision", 3)
        c.record.addProperty("appliedRevision", 2)
        assertNull(McpViewHostMailbox.exchange(c.ready(), request()))
        c.assertDrained(0)
        c.record.addProperty("unknownRevision", 3)
        c.respond = {
            it.addProperty("ok", false)
            it.add("error", ToolkitIo.json("code" to "REQUEST_TIMEOUT"))
        }
        assertUncertain(McpViewHostMailbox.exchange(c.ready(), request("scroll")), "REQUEST_TIMEOUT")
        c.assertDrained(1)
    }

    @Test fun inactiveStateDoesNotHideAScopedSession() {
        val c = Controller()
        assertNull(McpViewHostMailbox.exchange(c, request("state")))
        val state = request("state").apply { remove("sessionId"); remove("generation") }
        val reply = requireNotNull(McpViewHostMailbox.exchange(c, state))
        assertTrue(reply["ok"].asBoolean)
        assertFalse(reply.getAsJsonObject("data")["active"].asBoolean)
        c.assertDrained(0)
    }

    @Test fun unhandledActionsAndUnreadyControllersFallBackWithoutPosting() {
        val c = Controller()
        for (action in listOf("launch", "start", "host", "snap", "restore", "closeTarget", "close", "reset", "fit", "resize"))
            assertNull(action, McpViewHostMailbox.exchange(c.ready(), request(action)))
        assertNull(McpViewHostMailbox.exchange(c.ready(), request().apply { addProperty("generation", "old") }))
        assertNull(McpViewHostMailbox.exchange(c.ready(), request().apply { addProperty("sessionId", "other") }))
        assertNull(McpViewHostMailbox.exchange(c.ready(), request().apply { addProperty("ownerOnly", true) }))
        assertNull(McpViewHostMailbox.exchange(c.ready(), request().apply { addProperty("deadlineMs", 1L) }))
        c.ready().setProperty(NS + "heartbeat", (System.currentTimeMillis() - 5000L).toString())
        assertNull(McpViewHostMailbox.exchange(c, request()))
        c.ready().setProperty(NS + "running", "{}")
        assertNull(McpViewHostMailbox.exchange(c, request()))
        c.remove(NS + "running")
        c.record.addProperty("applying", true)
        assertNull(McpViewHostMailbox.exchange(c.ready(), request()))
        c.record.addProperty("applying", false)
        c.record.addProperty("correlationVersion", 1)
        assertNull(McpViewHostMailbox.exchange(c.ready(), request()))
        c.assertDrained(0)
        assertNull(c.getProperty(NS + "wake"))
    }

    @Test fun hotActionsHaveIndependentSequencesAndEchoTheScopedEnvelope() {
        val c = Controller()
        val actions = listOf("state", "targets", "query", "tap", "scroll", "setText")
        for (action in actions) {
            val request = request(action)
            val reply = requireNotNull(McpViewHostMailbox.exchange(c.ready(), request))
            assertTrue(reply["ok"].asBoolean)
            val posted = c.posted.last()
            for (field in listOf("action", "requestId", "generation", "sessionId", "params"))
                assertEquals(field, request[field], posted[field])
            assertEquals(request["deadlineMs"], posted["deadline"])
            if (action == "state") assertEquals("ready", reply.getAsJsonObject("data")["status"].asString)
        }
        c.assertDrained(actions.size)
        assertEquals(actions.size, c.posted.map { it["seq"].asString }.distinct().size)
    }

    @Test fun anyMismatchedReplyFieldPreventsReplay() {
        for (field in listOf("seq", "requestId", "sessionId", "generation")) {
            val c = Controller()
            c.respond = { it.addProperty(field, "wrong") }
            assertUncertain(McpViewHostMailbox.exchange(c.ready(), request()), "REPLY_MISMATCH")
            c.assertDrained(1)
        }
    }

    @Test fun changedSessionBeforeAckIsNotSuccessOrFallback() {
        val c = Controller()
        c.respond = {
            c.record.addProperty("generation", "next")
            c.ready()
        }
        assertUncertain(McpViewHostMailbox.exchange(c.ready(), request()), "SESSION_LOST")
        c.assertDrained(1)
    }

    @Test fun unconfirmedTextIsNotEchoedOrRetried() {
        val c = Controller()
        c.respond = { it.add("data", ToolkitIo.json("unknownOutcome" to true,
            "applied" to false, "result" to ToolkitIo.json("value" to "private-input"))) }
        val reply = McpViewHostMailbox.exchange(c.ready(), request("setText"))
        assertUncertain(reply, "UI_TIMEOUT")
        assertFalse(reply.toString().contains("private-input"))
        c.assertDrained(1)
    }

    @Test fun timeoutRemovesThePendingRequestAndNeverReposts() {
        val c = Controller()
        c.respond = null
        assertUncertain(McpViewHostMailbox.exchange(c.ready(), request()), "REQUEST_TIMEOUT")
        c.assertDrained(1)
    }
}
