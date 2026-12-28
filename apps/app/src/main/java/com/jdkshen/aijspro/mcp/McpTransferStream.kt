package com.jdkshen.aijspro.mcp

import java.io.EOFException
import java.io.InputStream
import java.net.Socket

/** Same-origin binary transport for file_upload / file_download. No paths or JSON bodies. */
internal class McpTransferStream(
    private val store: McpFileTransfers,
    private val socket: Socket,
    private val id: String,
    private val headers: Map<String, String>,
    private val progress: () -> Unit
) {
    init {
        if ("transfer-encoding" in headers || "content-encoding" in headers || "x-chunk-sha256" in headers)
            invalid("Unsupported stream headers")
    }

    private fun invalid(message: String): Nothing = throw TransferFailure(400, "INVALID_TRANSFER_REQUEST", message)
    private fun badRange(): Nothing = throw TransferFailure(416, "INVALID_RANGE", "请核对续传位置和文件长度")

    private fun number(value: String): Long {
        if (value.isEmpty() || value.any { it !in '0'..'9' }) invalid("Expected byte count")
        return value.toLongOrNull() ?: invalid("Invalid byte count")
    }

    fun upload(input: InputStream): Long {
        if ("range" in headers) invalid("Use Content-Range for uploads")
        val expect = headers["expect"]
        if (expect != null && !expect.equals("100-continue", ignoreCase = true))
            throw TransferFailure(417, "EXPECTATION_FAILED", "Unsupported expectation")
        val length = number(headers["content-length"]
            ?: throw TransferFailure(411, "LENGTH_REQUIRED", "Content-Length required"))
        val info = store.streamInfo(id, upload = true)
        val range = headers["content-range"]
        val offset = if (range == null) 0L else {
            // curl -C <offset> -T <file> sends exactly the remaining suffix.
            val parts = UPLOAD.matchEntire(range)?.groupValues ?: badRange()
            if (number(parts[2]) != info.size - 1 || number(parts[3]) != info.size) badRange()
            number(parts[1]).also { if (it >= info.size) badRange() }
        }
        if (offset != info.offset)
            throw TransferFailure(409, "OFFSET_MISMATCH", "请按 file_resume 的 offset 续传")
        if (length != info.size - offset) badRange()
        if (expect != null) socket.getOutputStream().apply {
            write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            flush()
        }
        var next = offset
        while (next < info.size) {
            val bytes = ByteArray(minOf(info.size - next, McpFileTransfers.MAX_CHUNK.toLong()).toInt())
            var read = 0
            while (read < bytes.size) {
                val count = input.read(bytes, read, bytes.size - read)
                if (count < 0) invalid("Incomplete body")
                read += count
                progress()
            }
            // Only acknowledge complete durable blocks. Interrupted tails are retried.
            next = store.putStreamBlock(id, next, bytes)
        }
        return next
    }

    fun download(head: Boolean) {
        if ("expect" in headers || "content-range" in headers || (headers["content-length"] ?: "0") != "0")
            invalid("Unexpected download headers")
        val info = store.streamInfo(id, upload = false)
        val range = headers["range"]
        val etag = "\"${info.sha256}\""
        if ("if-range" in headers && headers["if-range"] != etag)
            throw TransferFailure(412, "SOURCE_CHANGED", "请核对下载源版本")
        val offset = if (range == null) 0L else {
            val match = DOWNLOAD.matchEntire(range) ?: badRange()
            number(match.groupValues[1]).also { if (it >= info.size) badRange() }
        }
        val response = buildString {
            append(if (range == null) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 206 Partial Content\r\n")
            append("Content-Length: ${info.size - offset}\r\n")
            if (range != null) append("Content-Range: bytes $offset-${info.size - 1}/${info.size}\r\n")
            append("Accept-Ranges: bytes\r\nETag: $etag\r\n")
            append("Content-Type: application/octet-stream\r\nConnection: close\r\nCache-Control: no-store\r\n")
            append("Cross-Origin-Resource-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\n\r\n")
        }
        // Never append a second response (e.g. JSON errors) to a partial download.
        // Closing short of Content-Length is a failed, resumable request in curl.
        try {
            val out = socket.getOutputStream()
            out.write(response.toByteArray(Charsets.US_ASCII))
            var next = offset
            while (!head && next < info.size) {
                val length = minOf(info.size - next, McpFileTransfers.MAX_CHUNK.toLong()).toInt()
                val block = store.get(id, next, length)
                out.write(block)
                next += length
                progress()
            }
            out.flush()
        } catch (e: Exception) {
            throw EOFException("Download interrupted").apply { initCause(e) }
        }
    }

    companion object {
        private val UPLOAD = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
        private val DOWNLOAD = Regex("bytes=([0-9]+)-", RegexOption.IGNORE_CASE)
    }
}
