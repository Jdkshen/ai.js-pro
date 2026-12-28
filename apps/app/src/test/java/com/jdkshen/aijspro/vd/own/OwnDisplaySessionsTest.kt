package com.jdkshen.aijspro.vd.own

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OwnDisplaySessionsTest {
    private class Card(override val id: Int = 71, override val uid: Int = 10203) : OwnScreen {
        override var alive = true
        override var step = 0
        var closes = 0
        var image: ByteArray? = null
        var failure: String? = null
        override fun frame(): ByteArray? {
            failure?.let { error(it) }
            return image
        }
        override fun advance() { step++; image = null }
        override fun close() { closes++; alive = false }
    }

    private val sessions = OwnDisplaySessions()
    private val owner = Any()
    private var mode = SHELL
    private var present = false
    private var card = Card()
    private var opens = 0
    private var saves = 0

    private fun send(op: String = "status", token: String = "", select: String = "", from: Any = owner) =
        sessions.handle(from, OwnRequest(op, select, token), mode, 10203,
            { present }, { mode = it; saves++ }, { opens++; card })

    private fun start(): String {
        send("select", select = OWN)
        return send("start").first.getString("sessionId")
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("expected rejection")
        } catch (_: IllegalStateException) {
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun defaultsToShellAndSelectionNeverStartsAnything() {
        assertEquals(SHELL, send().first.getString("mode"))
        rejects { send("start") }
        send("select", select = OWN)
        send("select", select = OWN)
        assertEquals(OWN, mode)
        assertEquals(1, saves)
        assertEquals(0, opens)
        assertFalse(send().first.getBoolean("active"))
        send("select", select = SHELL)
        assertEquals(SHELL, mode)
    }

    @Test fun oneActiveScreenWithAnExplicitOwnerAndSession() {
        val key = start()
        val info = send().first
        assertEquals(10203, info.getInt("uid"))
        assertEquals(71, info.getInt("displayId"))
        assertEquals(540, info.getInt("width"))
        assertEquals(840, info.getInt("height"))
        assertEquals(240, info.getInt("dpi"))
        assertTrue(key.isNotBlank())
        rejects { send("start") }
        rejects { send("select", select = SHELL) }
        rejects { send("stop", key, from = Any()) }
        rejects { send("status", from = Any()) }
        assertEquals(1, opens)
        assertEquals(OWN, mode)
        assertTrue(card.alive)
    }

    @Test fun advanceRequiresANewPreviewAndPreservesTheSession() {
        val key = start()
        assertNull(send("frame", key).second)
        card.image = byteArrayOf(42)
        assertArrayEquals(card.image, send("frame", key).second)
        val next = send("advance", key).first
        assertEquals(1, next.getInt("step"))
        assertEquals(key, next.getString("sessionId"))
        assertNull(send("frame", key).second)
    }

    @Test fun lateCallbacksCannotActOnAReusedDisplayNumber() {
        val old = start()
        assertFalse(send("stop", old).first.getBoolean("active"))
        assertEquals(1, card.closes)
        card = Card()
        val current = start()
        assertNotEquals(old, current)
        for (op in listOf("stop", "advance", "frame")) rejects { send(op, old) }
        assertEquals(0, card.closes)
        assertEquals(0, card.step)
        assertEquals(current, send().first.getString("sessionId"))
    }

    @Test fun cannotSwitchOrReopenWhileSystemStillReportsTheReleasedDisplay() {
        val key = start()
        present = true
        rejects { send("stop", key) }
        rejects { send("select", select = SHELL) }
        rejects { send("start") }
        assertEquals(1, card.closes)
        assertEquals(1, opens)
        present = false
        assertFalse(send().first.getBoolean("active"))
        assertEquals(SHELL, send("select", select = SHELL).first.getString("mode"))
    }

    @Test fun detachIsScopedAndIdempotent() {
        start()
        sessions.detach(Any())
        assertTrue(card.alive)
        repeat(2) { sessions.detach(owner) }
        assertEquals(1, card.closes)
        assertFalse(send().first.has("sessionId"))
        assertEquals(OWN, mode)
    }

    @Test fun aStoppedDisplayIsForgottenWithoutOpeningAnotherOne() {
        start()
        card.alive = false
        assertFalse(send().first.getBoolean("active"))
        assertEquals(1, card.closes)
        assertEquals(1, opens)
    }

    @Test fun aFailedPreviewReportsTheComponentReasonAndReleasesTheSession() {
        val key = start()
        card.alive = false
        card.failure = "preview unavailable"
        val error = runCatching { send("frame", key) }.exceptionOrNull()
        assertEquals(card.failure, error?.message)
        assertFalse(send().first.getBoolean("active"))
        assertEquals(1, card.closes)
    }

    @Test fun invalidScreenIsClosedBeforeReturningToThePage() {
        for (invalid in listOf(Card(id = 0), Card(uid = 2000), Card().apply { alive = false })) {
            card = invalid
            rejects { start() }
            assertFalse(send().first.getBoolean("active"))
            assertEquals(1, card.closes)
        }
    }

    @Test fun bridgeOnlyAcceptsExplicitCardCommands() {
        fun read(op: String, vararg extras: Pair<String, Any>) = OwnRequest.read(
            JSONObject().put("op", op).apply { for ((k, v) in extras) put(k, v) })
        assertEquals(OwnRequest("status"), read("status"))
        assertEquals(OwnRequest("select", OWN), read("select", "mode" to OWN))
        assertEquals(OwnRequest("stop", token = "a"), read("stop", "sessionId" to "a"))
        for (field in listOf("displayId", "intent", "package", "path", "content", "surface", "uid")) {
            rejects { read("start", field to "any") }
        }
        for (op in listOf("launch", "input", "startScript", "mirror", "advance", "frame", "stop")) {
            rejects { read(op) }
        }
        rejects { read("frame", "sessionId" to 1) }
        rejects { read("stop", "sessionId" to " ") }
        rejects { read("select", "mode" to "auto") }
    }

    private fun idle() = JsonObject().apply {
        addProperty("ok", true)
        add("screens", JsonArray().apply {
            for (index in 1..3) add(JsonObject().apply {
                addProperty("slot", index)
                addProperty("active", false)
                addProperty("displayId", -1)
            })
        })
        add("systemCheck", JsonObject().apply {
            addProperty("verified", true)
            add("residuals", JsonArray())
        })
    }

    @Test fun requiresAllShellSlotsAndSystemVerification() {
        checkShellIdle(idle())
        fun refuse(change: JsonObject.() -> Unit) = rejects { checkShellIdle(idle().apply(change)) }
        refuse { remove("ok") }
        refuse { remove("screens") }
        refuse { remove("systemCheck") }
        refuse { getAsJsonArray("screens").remove(1) }
        refuse { getAsJsonArray("screens")[2].asJsonObject.addProperty("slot", 1) }
        refuse { getAsJsonArray("screens")[1].asJsonObject.addProperty("active", true) }
        refuse { getAsJsonArray("screens")[0].asJsonObject.addProperty("displayId", 44) }
        refuse { getAsJsonArray("screens")[1].asJsonObject.addProperty("active", "unknown") }
        refuse { getAsJsonObject("systemCheck").addProperty("verified", false) }
        refuse { getAsJsonObject("systemCheck").getAsJsonArray("residuals").add(JsonObject()) }
    }
}
