package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket

/**
 * SEC-01 regression: the same-app legacy vd_control HTTP path must present the
 * per-service token from VdHost.statusBinder().httpToken on the wire.
 */
class McpVdToolLoopbackAuthTest {
    private fun response(body: String): String {
        val bytes = body.toByteArray(Charsets.UTF_8)
        return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " +
            bytes.size + "\r\nConnection: close\r\n\r\n" + body
    }

    /** Runs one fake loopback server request and returns the raw request head it saw. */
    private fun capture(
        token: String?,
        reply: String,
        sendTokenToServer: Boolean = true,
        call: (Int) -> Unit
    ): String {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        var captured: String? = null
        var failure: Throwable? = null
        val thread = Thread {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream()
                    val bytes = ByteArrayOutputStream()
                    var last = 0
                    while (last != 0x0d0a0d0a) {
                        val c = input.read()
                        if (c < 0) break
                        bytes.write(c)
                        last = (last shl 8) or c
                    }
                    captured = bytes.toString("UTF-8")
                    val out = socket.getOutputStream()
                    out.write(reply.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            } catch (t: Throwable) {
                failure = t
            }
        }
        thread.isDaemon = true
        thread.start()
        val previous = McpVdTool.loopbackTokenResolver
        val previousPort = McpVdTool.loopbackTokenPort
        McpVdTool.loopbackTokenResolver = { token }
        if (sendTokenToServer) McpVdTool.loopbackTokenPort = server.localPort
        try {
            call(server.localPort)
        } finally {
            McpVdTool.loopbackTokenResolver = previous
            McpVdTool.loopbackTokenPort = previousPort
            server.close()
            thread.join(5000)
        }
        failure?.let { throw AssertionError("fake loopback server failed", it) }
        return captured ?: error("fake loopback server captured no request")
    }

    @Test fun vd2LoopbackRequestCarriesTheBinderToken() {
        var code = -1
        val raw = capture("test-token-123", response("{\"ok\":true}")) { port ->
            code = McpVdTool.request("GET", "/status", null, port).code
        }
        assertEquals(200, code)
        assertTrue(raw.startsWith("GET /status HTTP/1.1\r\n"))
        assertTrue("missing X-VD-Token: " + raw, raw.lowercase().contains("\r\nx-vd-token: test-token-123\r\n"))
    }

    @Test fun missingTokenSendsNoHeaderAndCannotPassTheServerGate() {
        var code = -1
        val raw = capture(null, "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") { port ->
            code = McpVdTool.request("GET", "/status", null, port).code
        }
        assertEquals(401, code)
        assertFalse(raw.lowercase().contains("x-vd-token"))
    }

    @Test fun tokenIsNeverSentToOtherLoopbackServices() {
        var code = -1
        val raw = capture("test-token-123", response("{\"ok\":true}"), sendTokenToServer = false) { port ->
            code = McpVdTool.request("GET", "/status", null, port).code
        }
        assertEquals(200, code)
        assertFalse("dsh.vd or another port must not receive the vd2 token", raw.lowercase().contains("x-vd-token"))
    }

    @Test fun legacyStatusOpSendsTokenAndDecodesTheResponse() {
        val body = "{\"ok\":true,\"slot\":1,\"displayId\":41}"
        var decoded: JsonObject? = null
        val raw = capture("legacy-token", response(body)) { port ->
            decoded = McpVdTool.call(JsonObject().apply {
                addProperty("op", "status")
                addProperty("port", port)
            })
        }
        assertTrue(raw.lowercase().contains("\r\nx-vd-token: legacy-token\r\n"))
        assertEquals(200, decoded!!.get("httpStatus").asInt)
        assertTrue(decoded!!.get("ok").asBoolean)
        assertEquals(41, decoded!!.get("displayId").asInt)
    }

}
