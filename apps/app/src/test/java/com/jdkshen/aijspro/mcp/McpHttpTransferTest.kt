package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Socket
import java.util.concurrent.Semaphore

/** Real TCP and disk. Neither the handler nor a JSON string sees the binary payload. */
class McpHttpTransferTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var store: McpFileTransfers
    private lateinit var server: McpHttpServer
    private lateinit var files: File

    @Before fun start() {
        files = temp.newFolder("files")
        store = McpFileTransfers(temp.newFolder("state"), McpFileToolkit(files)::resolveTransferPath)
        server = McpHttpServer("127.0.0.1", 0, "test", transfers = store) {
            throw AssertionError("Raw bytes reached RPC handler")
        }
        server.start()
    }

    @After fun stop() = server.stop()

    @Test fun binaryUploadAndDownloadByOffsetDoNotRaiseRpcLimit() {
        val first = ByteArray(McpFileTransfers.MAX_CHUNK) { it.toByte() }
        val tail = byteArrayOf(0, -1, 0, 10, 13, 32, 127)
        val data = first + tail
        val session = startUpload(data)
        val path = session["endpoint"].asString
        val firstAck = put(path, 0, first)
        assertEquals(200, firstAck.status)
        assertEquals("no-store", firstAck.headers["cache-control"])
        assertEquals(first.size.toLong(), firstAck.json()["offset"].asLong)
        assertTrue(firstAck.body.size < 100)
        assertFalse(File(files, "libprobe.so").exists())
        val tailAck = put(path, first.size, tail)
        assertEquals(data.size.toLong(), tailAck.json()["offset"].asLong)
        resume(session, "finish")
        assertArrayEquals(data, File(files, "libprobe.so").readBytes())

        val read = store.call("file_download", ToolkitIo.json("path" to "libprobe.so"))
        val endpoint = read["endpoint"].asString
        for ((offset, bytes) in listOf(first.size to tail, 0 to first)) {
            val response = request("GET", "$endpoint?length=${bytes.size}&offset=$offset")
            assertEquals(200, response.status)
            assertEquals("no-store", response.headers["cache-control"])
            assertEquals("application/octet-stream", response.headers["content-type"])
            assertEquals(ToolkitIo.version(bytes), response.headers["x-chunk-sha256"])
            assertArrayEquals(bytes, response.body)
        }
        resume(read, "finish")
        val rpc = request("POST", "/mcp",
            "Content-Type: application/json\r\nAccept: application/json\r\nContent-Length: 262145")
        assertEquals(413, rpc.status)
    }

    @Test fun interruptedChunkAndIncorrectChecksumDoNotAdvanceOffset() {
        val data = ByteArray(8192) { it.toByte() }
        val session = startUpload(data)
        val endpoint = session["endpoint"].asString
        val short = request("PUT", "$endpoint?offset=0", putHeaders(data), data.copyOf(71))
        assertEquals(400, short.status)
        assertEquals(0L, resume(session, "status")["offset"].asLong)
        val wrong = request("PUT", "$endpoint?offset=0", putHeaders(data), data.reversedArray())
        assertTrue(wrong.status in 400..499)
        assertEquals("no-store", wrong.headers["cache-control"])
        assertTrue(wrong.json().has("code") && wrong.json().has("message"))
        assertEquals(0L, resume(session, "status")["offset"].asLong)
        assertEquals(200, put(endpoint, 0, data).status)
        resume(session, "finish")
        assertArrayEquals(data, File(files, "libprobe.so").readBytes())
    }

    @Test fun onlyExactRoutesAndExplicitFramingAreAccepted() {
        val data = byteArrayOf(1)
        val session = startUpload(data)
        val path = session["endpoint"].asString
        val target = "$path?offset=0"
        assertEquals(403, request("PUT", target, host = "attacker.invalid").status)
        val browser = request("GET", "$target&length=1", "Origin: http://localhost")
        assertEquals(403, browser.status)
        assertFalse(browser.headers.containsKey("access-control-allow-origin"))
        assertEquals(404, request("GET", "$path/x?offset=0&length=1").status)
        assertEquals(405, request("POST", target).status)
        for (query in listOf("offset=-1", "offset=1&offset=0", "offset=0&length=1", "offset=+0",
                "offset=0&path=x", "offset=9223372036854775807", "offset=1.5", "offset=%30")) {
            assertEquals(400, request("PUT", "$path?$query", putHeaders(data)).status)
        }
        assertEquals(400, request("GET", target).status)
        assertEquals(400, request("GET", "$target&length=0").status)
        assertEquals(413, request("GET", "$target&length=1048577").status)
        assertEquals(411, request("PUT", target).status)
        assertEquals(400, request("PUT", target, "Content-Length: 1").status)
        assertEquals(413, request("PUT", target, "Content-Length: 1048577").status)
        assertEquals(400, request("PUT", target, "Transfer-Encoding: chunked\r\n" + putHeaders(data)).status)
        assertEquals(0L, resume(session, "status")["offset"].asLong)
        resume(session, "cancel")
    }

    @Test fun slowUploadsLeaveRoomForControlRequestsAndReleaseSlotsOnDisconnect() {
        val bytes = byteArrayOf(1, 2, 3)
        val session = startUpload(bytes)
        val path = session["endpoint"].asString
        val pending = "PUT $path?offset=0 HTTP/1.1\r\nHost: 127.0.0.1\r\n${putHeaders(bytes)}\r\n\r\n"
        fun stall() = Socket("127.0.0.1", server.localPort).apply {
            soTimeout = 5000
            getOutputStream().apply { write(pending.toByteArray()); write(1); flush() }
        }
        stall().use { a ->
            stall().use { b ->
                // A probe sent before both headers are parsed could itself take the last slot.
                val field = McpHttpServer::class.java.getDeclaredField("transferSlots").apply { isAccessible = true }
                val slots = field.get(server) as Semaphore
                val deadline = System.nanoTime() + 2_000_000_000L
                while (slots.availablePermits() > 0) {
                    assertTrue("Slow uploads did not start", System.nanoTime() < deadline)
                    Thread.sleep(10)
                }
                val busy = request("GET", "$path?offset=0&length=1")
                assertEquals(503, busy.status)
                assertEquals("TRANSFER_BUSY", busy.json()["code"].asString)
                assertEquals(200, request("GET", "/").status)
                for (socket in listOf(a, b)) {
                    socket.shutdownOutput()
                    assertTrue(socket.getInputStream().readBytes().toString(Charsets.US_ASCII)
                        .startsWith("HTTP/1.1 400"))
                }
            }
        }
        assertEquals(0L, resume(session, "status")["offset"].asLong)
        assertEquals(200, put(path, 0, bytes).status)
        resume(session, "cancel")
    }

    private fun startUpload(bytes: ByteArray) = store.call("file_upload", ToolkitIo.json(
        "path" to "libprobe.so", "size" to bytes.size, "sha256" to ToolkitIo.version(bytes),
        "targetVersion" to "missing"))

    private fun resume(session: JsonObject, action: String) = store.call("file_resume",
        ToolkitIo.json("transferId" to session["transferId"].asString, "action" to action))

    private fun putHeaders(bytes: ByteArray) = "Content-Type: application/octet-stream\r\n" +
        "Content-Length: ${bytes.size}\r\nX-Chunk-SHA256: ${ToolkitIo.version(bytes)}"

    private fun put(path: String, offset: Int, bytes: ByteArray) =
        request("PUT", "$path?offset=$offset", putHeaders(bytes), bytes)

    private data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun json() = JsonParser().parse(body.toString(Charsets.UTF_8)).asJsonObject
    }

    private fun request(method: String, target: String, fields: String = "",
                        bytes: ByteArray = ByteArray(0), host: String = "127.0.0.1"): Response =
        Socket("127.0.0.1", server.localPort).use { client ->
            client.soTimeout = 5000
            val prefix = "$method $target HTTP/1.1\r\nHost: $host\r\n" +
                (if (fields.isEmpty()) "" else "$fields\r\n") + "\r\n"
            client.getOutputStream().apply { write(prefix.toByteArray()); write(bytes); flush() }
            client.shutdownOutput()
            val raw = client.getInputStream().readBytes()
            val header = String(raw, 0, minOf(raw.size, 4096), Charsets.US_ASCII).substringBefore("\r\n\r\n")
            val lines = header.split("\r\n")
            val headers = lines.drop(1).associate {
                it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
            }
            val body = raw.copyOfRange(header.length + 4, raw.size)
            assertEquals(body.size.toString(), headers["content-length"])
            Response(lines.first().split(' ')[1].toInt(), headers, body)
        }
}
