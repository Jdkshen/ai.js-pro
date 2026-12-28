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
import java.io.InputStream
import java.net.Socket
import kotlin.random.Random

/** Exercise curl-style requests over TCP, including the handshake before sending a PUT body. */
class McpHttpStreamTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("scripts") }
    private val file by lazy { root.resolve("stream.bin") }
    private val store by lazy {
        McpFileTransfers(temp.newFolder("state"), McpFileToolkit(root)::resolveTransferPath)
    }
    private val server by lazy {
        McpHttpServer("127.0.0.1", 0, "test", transfers = store) {
            throw AssertionError("Binary request reached JSON-RPC")
        }
    }

    @Before fun start() = server.start()
    @After fun stop() = server.stop()

    @Test fun transferLinkUsesValidatedClientAuthorityForBothContentFormats() {
        file.writeBytes(byteArrayOf(9))
        val session = download()
        val local = McpHttpServer("127.0.0.1", 0, "test", transfers = store) {
            ToolkitIo.json("jsonrpc" to "2.0", "id" to 1, "result" to McpToolResultShapes.success(session))
        }
        local.start()
        try {
            val body = """{"jsonrpc":"2.0","method":"tools/call","id":1,"params":{"name":"file_download","arguments":{"path":"stream.bin"}}}""".toByteArray()
            val result = request("POST", "/mcp",
                "Content-Type: application/json\r\nAccept: application/json\r\nContent-Length: ${body.size}\r\nX-Forwarded-Host: invalid.example",
                body, host = "127.0.0.1:18765", port = local.localPort).json().getAsJsonObject("result")
            val url = "http://127.0.0.1:18765" + streamPath(session)
            assertEquals(url, result.getAsJsonObject("structuredContent").getAsJsonObject("data")["streamUrl"].asString)
            val text = result.getAsJsonArray("content")[0].asJsonObject["text"].asString
            assertEquals(url, JsonParser().parse(text).asJsonObject["streamUrl"].asString)
        } finally {
            local.stop()
        }
    }

    @Test fun onePutStagesMultipleChunksUntilFinish() {
        val data = Random(1).nextBytes(2 * McpFileTransfers.MAX_CHUNK + 17)
        val session = upload(data)
        val path = streamPath(session)
        val response = request("PUT", path, "Content-Length: ${data.size}", data, expectContinue = true)
        assertEquals(200, response.status)
        assertEquals("no-store", response.headers["cache-control"])
        assertEquals(data.size.toLong(), response.json()["offset"].asLong)
        val staged = resume(session)
        assertEquals(path, streamPath(staged))
        assertEquals(data.size.toLong(), staged["offset"].asLong)
        assertFalse(staged["complete"].asBoolean)
        assertFalse(file.exists())
        assertTrue(resume(session, "finish")["complete"].asBoolean)
        assertArrayEquals(data, file.readBytes())
    }

    @Test fun interruptedPutResumesOnlyFromTheLastCommittedChunk() {
        val chunk = McpFileTransfers.MAX_CHUNK
        val data = Random(2).nextBytes(2 * chunk + 43)
        val session = upload(data)
        val path = streamPath(session)
        val short = request("PUT", path, "Content-Length: ${data.size}", data.copyOf(chunk + 97))
        assertEquals(400, short.status)
        val staged = resume(session)
        assertEquals(chunk.toLong(), staged["offset"].asLong)
        val incomplete = runCatching { resume(session, "finish") }.exceptionOrNull()
        assertEquals("TRANSFER_INCOMPLETE", (incomplete as? TransferFailure)?.code)
        assertFalse(file.exists())

        // A retry from byte zero must be rejected before the client sends any more bytes.
        val stale = request("PUT", path, "Content-Length: ${data.size}\r\nExpect: 100-continue")
        assertEquals(409, stale.status)
        assertEquals("OFFSET_MISMATCH", stale.json()["code"].asString)
        assertEquals(chunk.toLong(), resume(session)["offset"].asLong)
        val tail = data.copyOfRange(chunk, data.size)
        val fields = "Content-Length: ${tail.size}\r\nContent-Range: bytes $chunk-${data.lastIndex}/${data.size}"
        assertEquals(200, request("PUT", streamPath(staged), fields, tail, expectContinue = true).status)
        assertEquals(data.size.toLong(), resume(session)["offset"].asLong)
        assertFalse(file.exists())
        resume(session, "finish")
        assertArrayEquals(data, file.readBytes())
    }

    @Test fun finishRejectsCorruptStreamAndPreservesPreviousFile() {
        val old = "preserved".toByteArray()
        file.writeBytes(old)
        val session = upload(byteArrayOf(1, 2, 3), ToolkitIo.version(old))
        val put = request("PUT", streamPath(session), "Content-Length: 3", byteArrayOf(1, 2, 4))
        assertEquals(200, put.status)
        assertArrayEquals(old, file.readBytes())
        val error = runCatching { resume(session, "finish") }.exceptionOrNull()
        assertEquals("CHECKSUM_MISMATCH", (error as? TransferFailure)?.code)
        assertArrayEquals(old, file.readBytes())
    }

    @Test fun invalidFramingAndIncorrectContentRangesFailBeforeContinue() {
        val session = upload(byteArrayOf(1, 2, 3))
        val path = streamPath(session)
        assertEquals(411, request("PUT", path).status)
        for (fields in listOf(
            "Content-Length: 2",
            "Content-Length: 4",
            "Content-Length: 3\r\nTransfer-Encoding: chunked",
            "Content-Length: 3\r\nX-Chunk-SHA256: ${session["sha256"].asString}",
            "Content-Length: 3\r\nContent-Range: bytes 0-1/3",
            "Content-Length: 3\r\nContent-Range: bytes 0-2/4",
            "Content-Length: 2\r\nContent-Range: bytes 1-2/3"
        )) {
            val rejected = request("PUT", path, "$fields\r\nExpect: 100-continue")
            assertTrue("$fields returned ${rejected.status}", rejected.status in 400..499)
        }
        assertEquals(0L, resume(session)["offset"].asLong)
        assertFalse(file.exists())
    }

    @Test fun headAndGetSupportAFullDownloadAndAnUnalignedRestart() {
        val data = Random(3).nextBytes(2 * McpFileTransfers.MAX_CHUNK + 11)
        file.writeBytes(data)
        val session = download()
        val path = streamPath(session)
        val head = request("HEAD", path)
        assertEquals(200, head.status)
        assertEquals(data.size.toString(), head.headers["content-length"])
        assertEquals("bytes", head.headers["accept-ranges"])
        val etag = "\"${session["sha256"].asString}\""
        assertEquals(etag, head.headers["etag"])
        assertTrue(head.body.isEmpty())
        val full = request("GET", path)
        assertEquals(200, full.status)
        assertEquals("application/octet-stream", full.headers["content-type"])
        assertEquals("no-store", full.headers["cache-control"])
        assertArrayEquals(data, full.body)
        val offset = McpFileTransfers.MAX_CHUNK - 23
        val tail = request("GET", path, "Range: bytes=$offset-\r\nIf-Range: $etag")
        assertEquals(206, tail.status)
        assertEquals("bytes $offset-${data.lastIndex}/${data.size}", tail.headers["content-range"])
        assertArrayEquals(data.copyOfRange(offset, data.size), tail.body)
        assertTrue(resume(session, "finish")["complete"].asBoolean)
        assertEquals(409, request("GET", path).status)
    }

    @Test fun invalidRangesAndChangedSourceNeverReturnFileBytes() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        val path = streamPath(download())
        for (range in listOf("3-", "4-", "1-0", "9223372036854775808-")) {
            val response = request("GET", path, "Range: bytes=$range")
            assertTrue("$range returned ${response.status}", response.status in 400..499)
        }
        assertEquals(412, request("GET", path, "Range: bytes=1-\r\nIf-Range: \"stale\"").status)
        file.appendBytes(byteArrayOf(4))
        assertEquals(409, request("GET", path).status)
    }

    @Test fun emptyFileHasNoBodyOrSatisfiableRange() {
        val session = upload(byteArrayOf())
        assertEquals(200, request("PUT", streamPath(session), "Content-Length: 0").status)
        assertFalse(file.exists())
        resume(session, "finish")
        assertTrue(file.isFile)
        assertEquals(0L, file.length())
        val path = streamPath(download())
        for (method in listOf("HEAD", "GET")) {
            val response = request(method, path)
            assertEquals(200, response.status)
            assertEquals("0", response.headers["content-length"])
            assertTrue(response.body.isEmpty())
        }
        assertTrue(request("GET", path, "Range: bytes=0-").status in 400..499)
    }

    @Test fun contentRouteEnforcesHostOriginAndSessionScope() {
        file.writeBytes(byteArrayOf(7))
        val session = download()
        val path = streamPath(session)
        assertEquals(403, request("GET", path, host = "invalid.example").status)
        val browser = request("GET", path, "Origin: http://localhost")
        assertEquals(403, browser.status)
        assertFalse(browser.headers.containsKey("access-control-allow-origin"))
        assertEquals(404, request("GET", "$path/extra").status)
        assertTrue(request("GET", "$path?offset=0").status in 400..499)
        assertEquals(405, request("POST", path).status)
        assertTrue(request("PUT", path, "Content-Length: 1\r\nExpect: 100-continue").status in 400..499)
        resume(session, "cancel")
        assertEquals(404, request("GET", path).status)
    }

    private fun upload(data: ByteArray, version: String = "missing") = store.call("file_upload",
        ToolkitIo.json("path" to file.name, "size" to data.size, "sha256" to ToolkitIo.version(data),
            "targetVersion" to version))

    private fun download() = store.call("file_download", ToolkitIo.json("path" to file.name))

    private fun resume(session: JsonObject, action: String = "status") = store.call("file_resume",
        ToolkitIo.json("transferId" to session["transferId"].asString, "action" to action))

    private fun streamPath(session: JsonObject): String {
        val path = session["streamPath"].asString
        assertEquals("/mcp/transfer/${session["transferId"].asString}/content", path)
        return path
    }

    private data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun json() = JsonParser().parse(body.toString(Charsets.UTF_8)).asJsonObject
    }

    private fun request(method: String, path: String, fields: String = "", bytes: ByteArray = byteArrayOf(),
                        expectContinue: Boolean = false, host: String = "127.0.0.1", port: Int = server.localPort): Response =
        Socket("127.0.0.1", port).use { client ->
            client.soTimeout = 5000
            val input = client.getInputStream().buffered()
            val output = client.getOutputStream()
            val prefix = buildString {
                append("$method $path HTTP/1.1\r\nHost: $host\r\n")
                if (fields.isNotEmpty()) append("$fields\r\n")
                if (expectContinue) append("Expect: 100-continue\r\n")
                append("\r\n")
            }
            output.write(prefix.toByteArray())
            output.flush()
            if (expectContinue) assertEquals(100, input.readHead().first)
            output.write(bytes)
            client.shutdownOutput()
            val (status, headers) = input.readHead()
            val body = input.readBytes()
            if (method != "HEAD") assertEquals(body.size.toString(), headers["content-length"])
            Response(status, headers, body)
        }

    private fun InputStream.readHead(): Pair<Int, Map<String, String>> {
        val header = buildString {
            while (!endsWith("\r\n\r\n")) {
                val next = read()
                check(next >= 0) { "Incomplete HTTP response header" }
                append(next.toChar())
            }
        }
        val lines = header.dropLast(4).split("\r\n")
        return lines.first().split(' ')[1].toInt() to lines.drop(1).associate {
            it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
        }
    }
}
