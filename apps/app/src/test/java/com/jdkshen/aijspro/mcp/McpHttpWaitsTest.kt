package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class McpHttpWaitsTest {
    @Test fun saturatedWaitersDoNotBlockPingStatusStopOrNonWaitingStarts() {
        val waiterEntries = AtomicInteger()
        val occupied = CountDownLatch(2)
        val release = CountDownLatch(1)
        val handler: (JsonObject) -> JsonObject = { request ->
            if (McpRequestWaits.mayBlock(request)) {
                waiterEntries.incrementAndGet()
                occupied.countDown()
                release.await(8, TimeUnit.SECONDS)
            }
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                add("id", request.get("id"))
                add("result", JsonObject())
            }
        }
        val server = McpHttpServer("127.0.0.1", 0, "local-test", handler = handler, coreHandler = handler)
        val clients = Executors.newFixedThreadPool(2)
        server.start()
        try {
            val port = server.localPort
            val waiting = clients.submit<Response> { send(port, call(1, "wait_execution"), "/mcp/core") }
            val terminal = clients.submit<Response> { send(port, call(2, "terminal_read", """{"waitMillis":9000}""")) }
            assertTrue("both waiting slots entered", occupied.await(5, TimeUnit.SECONDS))

            val rejected = send(port, call(3, "run_script", """{"wait":true}"""))
            assertEquals(503, rejected.status)
            assertEquals("1", rejected.retryAfter)
            assertEquals("wait_busy", rejected.body.get("errorCode").asString)
            assertEquals(2, rejected.body.getAsJsonObject("error").get("maxWaiters").asInt)
            assertEquals(2, waiterEntries.get())

            val ping = """{"jsonrpc":"2.0","id":4,"method":"ping"}"""
            for (request in listOf(ping, call(5, "get_execution"), call(6, "stop_script"),
                call(7, "run_script", """{"wait":false}"""), call(8, "get_status"))) {
                assertEquals(200, send(port, request).status)
            }
            assertFalse(waiting.isDone)
            assertFalse(terminal.isDone)
            release.countDown()
            assertEquals(1, waiting.get(5, TimeUnit.SECONDS).body.get("id").asInt)
            assertEquals(2, terminal.get(5, TimeUnit.SECONDS).body.get("id").asInt)
        } finally {
            release.countDown()
            server.stop()
            clients.shutdownNow()
        }
    }

    @Test fun stoppingServerClosesAndInterruptsItsActiveWaiters() {
        val waiting = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val parked = CountDownLatch(1)
        val server = McpHttpServer("127.0.0.1", 0, "local-test") { request ->
            if (McpRequestWaits.mayBlock(request)) {
                waiting.countDown()
                try { parked.await() } catch (e: InterruptedException) {
                    interrupted.countDown()
                    throw e
                }
            }
            JsonObject().apply { add("id", request.get("id")) }
        }
        val client = Executors.newSingleThreadExecutor()
        server.start()
        try {
            val port = server.localPort
            val abandoned = client.submit { runCatching { send(port, call(1, "wait_execution")) } }
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            server.stop()
            assertTrue(interrupted.await(5, TimeUnit.SECONDS))
            abandoned.get(5, TimeUnit.SECONDS)
            server.start()
            assertEquals(200, send(server.localPort, """{"jsonrpc":"2.0","id":2,"method":"ping"}""").status)
        } finally {
            parked.countDown()
            server.stop()
            client.shutdownNow()
        }
    }

    /**
     * P0-02 T1：客户端断开后必须释放同步等待槽。
     * 2 个 wait_execution 进入 handler 后直接关掉 socket（不读响应）→ 5 秒内第 3 个 wait 应进入 handler。
     * 修复前两个 waiter 会一直等到 timeout，第 3 个只能拿到 503 wait_busy。
     */
    @Test fun disconnectedWaitersReleaseTheirWaitSlots() {
        val waiterEntries = AtomicInteger()
        val occupied = CountDownLatch(2)
        val release = CountDownLatch(1)
        val interrupted = CountDownLatch(2)
        val handler: (JsonObject) -> JsonObject = { request ->
            if (McpRequestWaits.mayBlock(request)) {
                val entry = waiterEntries.incrementAndGet()
                if (entry <= 2) {
                    occupied.countDown()
                    try {
                        release.await(20, TimeUnit.SECONDS)
                    } catch (e: InterruptedException) {
                        interrupted.countDown()
                        throw e
                    }
                }
            }
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                add("id", request.get("id"))
                add("result", JsonObject())
            }
        }
        val server = McpHttpServer("127.0.0.1", 0, "local-test", handler = handler, coreHandler = handler)
        server.start()
        val sockets = ArrayList<Socket>()
        try {
            val port = server.localPort
            repeat(2) { index ->
                val socket = Socket("127.0.0.1", port)
                socket.soTimeout = 5000
                sockets.add(socket)
                writeWaitRequest(socket, port, index + 1)
            }
            assertTrue("both wait slots entered the handler", occupied.await(5, TimeUnit.SECONDS))

            // 客户端放弃等待：直接关闭两条连接，此时服务端 handler 仍阻塞在 wait 里。
            for (socket in sockets) socket.close()
            sockets.clear()

            // 修复前：每次都会立刻 503 wait_busy，直到 5 秒窗口结束都没有一次进入 handler。
            var lastStatus = -1
            var lastErrorCode = ""
            var admittedAt = 0L
            val startedAt = System.nanoTime()
            val deadline = startedAt + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                val response = send(port, call(3, "wait_execution"))
                lastStatus = response.status
                lastErrorCode = response.body.get("errorCode")?.asString.orEmpty()
                if (response.status == 200) {
                    admittedAt = System.nanoTime()
                    break
                }
                assertEquals("第 3 个 wait 若被拒只能是 wait_busy", "wait_busy", lastErrorCode)
                Thread.sleep(50)
            }
            assertTrue(
                "断连 2 个 wait 后 5 秒内第 3 个 wait 仍未进入 handler（lastStatus=$lastStatus, errorCode=$lastErrorCode, waiterEntries=${waiterEntries.get()}）",
                admittedAt > 0
            )
            assertEquals("3 个 wait 请求都进入了 handler", 3, waiterEntries.get())
            assertTrue("断连的 2 个 waiter 应被中断释放槽位", interrupted.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            sockets.forEach { runCatching { it.close() } }
            server.stop()
        }
    }

    private data class Response(val status: Int, val body: JsonObject, val retryAfter: String?)

    private fun call(id: Int, tool: String, args: String = "{}"): String =
        """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$tool","arguments":$args}}"""

    /** 直接写一条 wait_execution 请求但不读响应：模拟进入 handler 后客户端放弃等待。 */
    private fun writeWaitRequest(socket: Socket, port: Int, id: Int) {
        val body = call(id, "wait_execution").toByteArray(Charsets.UTF_8)
        val header = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
            "Accept: application/json, text/event-stream\r\nContent-Type: application/json\r\n" +
            "MCP-Protocol-Version: 2025-06-18\r\nContent-Length: ${body.size}\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    private fun send(port: Int, request: String, endpoint: String = "/mcp"): Response {
        val connection = URL("http://127.0.0.1:$port$endpoint").openConnection() as HttpURLConnection
        try {
            val bytes = request.toByteArray(Charsets.UTF_8)
            connection.requestMethod = "POST"
            connection.connectTimeout = 3000
            connection.readTimeout = 5000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val input = if (status >= 400) connection.errorStream else connection.inputStream
            val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return Response(status, JsonParser().parse(text).asJsonObject, connection.getHeaderField("Retry-After"))
        } finally {
            connection.disconnect()
        }
    }
}
