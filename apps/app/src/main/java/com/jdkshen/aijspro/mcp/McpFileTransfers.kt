package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.concurrent.Semaphore

class TransferFailure(val status: Int, val code: String, message: String) : RuntimeException(message)

/**
 * Only opaque IDs, lengths and digests travel through JSON-RPC. State is private to
 * the configured script root and survives restarts. Unpublished bytes stay beside
 * the destination so publication needs one rename, not a second large copy.
 */
class McpFileTransfers(private val stateDir: File, private val resolvePath: (String) -> File) {
    companion object {
        const val MAX_CHUNK = 1024 * 1024
        private const val TTL = 24 * 60 * 60 * 1000L
        private const val MAX_ACTIVE = 16
        private val hex = Regex("[0-9a-f]{64}")
        private val rng = SecureRandom()
        // Whole-file hashes must not exhaust the HTTP workers.
        private val controls = Semaphore(2)
        private fun fail(status: Int, code: String, message: String): Nothing =
            throw TransferFailure(status, code, message)
        private fun invalid(message: String): Nothing = fail(400, "INVALID_ARGUMENT", message)
        private fun changed(): Nothing = fail(409, "SOURCE_CHANGED", "下载源文件已变化，请重新发起下载")
        private fun conflict(): Nothing = fail(409, "VERSION_CONFLICT", "目标已变化，请重新核对文件版本")
        private fun checksum(): Nothing = fail(422, "CHECKSUM_MISMATCH", "SHA-256 校验失败")
    }

    private inline fun <T> checked(operation: () -> T): T = try {
        operation()
    } catch (error: SecurityException) {
        fail(403, "PERMISSION_DENIED", "路径或权限不允许")
    } catch (error: IllegalArgumentException) {
        invalid(error.message ?: "参数错误")
    } catch (error: IOException) {
        fail(500, "IO_ERROR", "文件读写失败，请检查目录、权限及可用空间")
    }

    private fun JsonObject.string(name: String, fallback: String? = null): String {
        val v = get(name) ?: return fallback ?: invalid("缺少参数 $name")
        if (!v.isJsonPrimitive || !v.asJsonPrimitive.isString || v.asString.isBlank()) invalid("$name 需要非空字符串")
        return v.asString
    }

    fun call(name: String, args: JsonObject): JsonObject = checked {
        if (!controls.tryAcquire()) fail(503, "TRANSFER_BUSY", "传输控制繁忙，请稍后重试")
        try {
            val allowed = when (name) {
                "file_upload" -> setOf("path", "size", "sha256", "targetVersion")
                "file_download" -> setOf("path", "targetVersion", "requestId")
                "file_resume" -> setOf("transferId", "action")
                else -> invalid("未知传输操作")
            }
            if (args.entrySet().any { it.key !in allowed }) invalid("仅接受 " + allowed.joinToString())
            when (name) {
                "file_resume" -> resume(args.string("transferId"), args.string("action", "status"))
                else -> start(args, name == "file_upload")
            }
        } finally {
            controls.release()
        }
    }

    private fun start(args: JsonObject, upload: Boolean): JsonObject {
        val file = resolvePath(args.string("path"))
        if (file.parentFile?.isDirectory != true) invalid("目标父目录不存在")
        val version = args.string("targetVersion", "missing")
        val requestId = args.string("requestId", "")
        if (requestId.length > 128) invalid("requestId 过长")
        val size: Long
        val sha: String
        val mtime = file.lastModified()
        if (upload) {
            val raw = args.get("size") ?: invalid("缺少文件大小")
            if (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isNumber) invalid("size 需要非负整数字节数")
            size = raw.asString.toLongOrNull()?.takeIf { it in 0..9007199254740991L }
                ?: invalid("size 超出范围")
            sha = args.string("sha256").lowercase()
            if (!hex.matches(sha) || version != "missing" && !hex.matches(version)) invalid("SHA-256 格式无效")
            checkDestination(file, version)
        } else {
            if (!file.isFile) fail(404, "FILE_NOT_FOUND", "下载源必须是已存在的普通文件")
            size = file.length()
            sha = ToolkitIo.sha(file)
            if (size != file.length() || mtime != file.lastModified() ||
                (args.has("targetVersion") && sha != version)) changed()
        }
        val direction = if (upload) "upload" else "download"
        return ToolkitIo.withFileLocks(listOf(stateDir)) {
            if (!stateDir.isDirectory && !stateDir.mkdirs()) throw IOException()
            val files = stateDir.listFiles { f -> f.extension == "json" && hex.matches(f.nameWithoutExtension) }
                ?: throw IOException()
            var active = 0
            val done = mutableListOf<File>()
            for (entry in files) {
                val existing = ToolkitIo.withFileLocks(listOf(entry)) inspect@{
                    if (!entry.exists()) return@inspect null
                    val s = try {
                        read(entry)
                    } catch (error: TransferFailure) {
                        // A damaged private record must not block unrelated transfers.
                        if (error.code != "TRANSFER_CORRUPT") throw error
                        return@inspect null
                    }
                    if (expired(entry)) {
                        discard(entry, s)
                    } else if (s["complete"].asBoolean) {
                        done.add(entry)
                    } else {
                        active++
                        // Reuse retries, but keep independent readers on separate handles.
                        val sameRequest = upload || (requestId.isNotEmpty() && s.string("requestId", "") == requestId &&
                            s["mtime"].asLong == mtime)
                        if (sameRequest && s.string("direction") == direction && s.string("path") == file.path &&
                            s.string("sha256") == sha && s["size"].asLong == size && s.string("version") == version) {
                            return@inspect describe(entry, s)
                        }
                    }
                    null
                }
                if (existing != null) return@withFileLocks existing
            }
            done.sortedByDescending { it.lastModified() }.drop(63).forEach { it.delete() }
            if (active >= MAX_ACTIVE) fail(429, "TRANSFER_LIMIT", "传输会话过多，请先完成或取消未完成的传输")
            val id = ToolkitIo.hex(ByteArray(32).also(rng::nextBytes)).lowercase()
            val entry = File(stateDir, "$id.json")
            val s = ToolkitIo.json("direction" to direction, "path" to file.path, "size" to size,
                "sha256" to sha, "offset" to 0L, "complete" to false, "mtime" to mtime, "version" to version)
            if (requestId.isNotEmpty()) s.addProperty("requestId", requestId)
            val temp = if (upload) File.createTempFile(".aijs-transfer-", ".part", file.parentFile) else null
            try {
                if (temp != null) s.addProperty("part", temp.name)
                save(entry, s)
            } catch (e: Exception) {
                temp?.delete()
                throw e
            }
            describe(entry, s)
        }
    }

    private fun checkDestination(file: File, version: String) {
        if (version == "missing") {
            if (file.exists()) conflict()
        } else if (!file.isFile || ToolkitIo.sha(file) != version) conflict()
    }

    private fun describe(entry: File, s: JsonObject): JsonObject {
        val complete = s["complete"].asBoolean
        val id = entry.nameWithoutExtension
        return ToolkitIo.json("transferId" to id, "direction" to s.string("direction"),
            "path" to s.string("path"), "size" to s["size"], "sha256" to s["sha256"],
            "offset" to s["offset"], "complete" to complete, "chunkSize" to MAX_CHUNK,
            "state" to if (complete) "complete" else "active",
            "endpoint" to "/mcp/transfer/$id", "streamPath" to "/mcp/transfer/$id/content",
            "expiresAt" to entry.lastModified() + TTL)
    }

    private fun read(entry: File): JsonObject = try {
        val s = JsonParser().parse(entry.readText()).asJsonObject
        val upload = s.string("direction") == "upload"
        require(upload || s.string("direction") == "download")
        require(s.has("part") == upload && hex.matches(s.string("sha256")))
        require(File(s.string("path")).isAbsolute && s["mtime"].asJsonPrimitive.isNumber &&
            s["complete"].asJsonPrimitive.isBoolean)
        require(s["offset"].asLong in 0..s["size"].asLong)
        if (upload) {
            val part = s.string("part")
            require(part.startsWith(".aijs-transfer-") && part.endsWith(".part") && File(part).name == part)
            require(s.string("version") == "missing" || hex.matches(s.string("version")))
        }
        s
    } catch (error: RuntimeException) {
        fail(409, "TRANSFER_CORRUPT", "传输记录损坏，请重新发起")
    }

    private fun save(entry: File, s: JsonObject) {
        val temp = File.createTempFile("transfer-", ".tmp", stateDir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(s.toString().toByteArray())
                out.fd.sync()
            }
            McpStagingFile.replace(temp, entry)
        } finally {
            temp.delete()
        }
    }

    private fun expired(entry: File) = System.currentTimeMillis() - entry.lastModified() >= TTL

    private fun part(s: JsonObject): File {
        val target = resolvePath(s.string("path"))
        return resolvePath(File(target.parentFile, s.string("part")).path)
    }

    private fun discard(entry: File, s: JsonObject) {
        if (s.has("part") && !s["complete"].asBoolean) {
            val temp = part(s)
            if (temp.exists() && !temp.delete()) throw IOException()
        }
        if (!entry.delete()) throw IOException()
    }

    private fun <T> session(id: String, fn: (File, JsonObject) -> T): T {
        if (!hex.matches(id)) invalid("transferId 无效")
        val entry = File(stateDir, "$id.json")
        return ToolkitIo.withFileLocks(listOf(entry)) {
            if (!entry.isFile) fail(404, "TRANSFER_NOT_FOUND", "传输不存在或已取消")
            val s = read(entry)
            if (expired(entry)) {
                discard(entry, s)
                fail(410, "TRANSFER_EXPIRED", "传输已过期，请重新发起")
            }
            fn(entry, s)
        }
    }

    private fun source(s: JsonObject): File {
        val file = resolvePath(s.string("path"))
        if (!file.isFile || file.length() != s["size"].asLong || file.lastModified() != s["mtime"].asLong) changed()
        return file
    }

    private fun resume(id: String, action: String) = session(id) { entry, s ->
        if (action !in setOf("status", "finish", "cancel")) invalid("action 必须是 status、finish 或 cancel")
        if (s["complete"].asBoolean) return@session describe(entry, s)
        if (action == "cancel") {
            discard(entry, s)
            return@session describe(entry, s).apply { addProperty("state", "cancelled") }
        }
        val size = s["size"].asLong
        val sha = s.string("sha256")
        if (s.string("direction") == "upload") {
            val temp = part(s)
            val target = resolvePath(s.string("path"))
            if (!temp.isFile) {
                // Crash between atomic publish and persisting the receipt.
                if (s["offset"].asLong != size || !target.isFile || target.length() != size ||
                    ToolkitIo.sha(target) != sha) fail(409, "PART_MISSING", "临时文件丢失，请取消后重新上传")
            } else {
                if (temp.length() < s["offset"].asLong) fail(409, "PART_MISSING", "临时文件已截断")
                if (action == "status") return@session describe(entry, s)
                if (s["offset"].asLong != size) fail(409, "TRANSFER_INCOMPLETE", "尚有文件块未上传")
                ToolkitIo.withFileLocks(listOf(target)) {
                    if (temp.length() != size || ToolkitIo.sha(temp) != sha) checksum()
                    checkDestination(resolvePath(s.string("path")), s.string("version"))
                    ToolkitIo.ensureActive()
                    McpStagingFile.replace(part(s), target)
                }
            }
        } else {
            val file = source(s)
            if (action == "status") return@session describe(entry, s)
            if (ToolkitIo.sha(file) != sha) changed()
            source(s)
        }
        s.addProperty("complete", true)
        s.addProperty("offset", size)
        save(entry, s)
        describe(entry, s)
    }

    internal data class StreamInfo(val size: Long, val offset: Long, val sha256: String)

    // Validate before accepting a body or sending download headers. Never keep a
    // session lock while waiting on the network. Every block rechecks the state.
    internal fun streamInfo(id: String, upload: Boolean): StreamInfo = checked {
        session(id) { _, s ->
            checkDirection(s, if (upload) "upload" else "download")
            val offset = s["offset"].asLong
            if (upload) {
                val temp = part(s)
                if (!temp.isFile || temp.length() < offset) fail(409, "PART_MISSING", "临时文件丢失或已截断")
            } else source(s)
            StreamInfo(s["size"].asLong, offset, s.string("sha256"))
        }
    }

    private fun checkDirection(s: JsonObject, direction: String) {
        if (s.string("direction") != direction || s["complete"].asBoolean)
            fail(409, "TRANSFER_STATE", "传输方向不符或会话已结束")
    }

    private fun checkRange(s: JsonObject, offset: Long, length: Int, direction: String) {
        checkDirection(s, direction)
        if (length !in 1..MAX_CHUNK || offset < 0L || offset > s["size"].asLong - length)
            fail(416, "INVALID_RANGE", "分块范围无效")
    }

    fun put(transferId: String, offset: Long, bytes: ByteArray, sha256: String): Long =
        writeBlock(transferId, offset, bytes, sha256)

    // Standard curl sends one body without per-block digests. finish still checks
    // the mandatory whole-file SHA-256 before any upload becomes visible.
    internal fun putStreamBlock(id: String, offset: Long, bytes: ByteArray): Long =
        writeBlock(id, offset, bytes, null)

    private fun writeBlock(transferId: String, offset: Long, bytes: ByteArray, sha256: String?): Long = checked {
        session(transferId) { entry, s ->
            checkRange(s, offset, bytes.size, "upload")
            if (offset != s["offset"].asLong) fail(409, "OFFSET_MISMATCH", "请按 file_resume 的 offset 续传")
            if (sha256 != null && ToolkitIo.version(bytes) != sha256.lowercase()) checksum()
            val temp = part(s)
            if (!temp.isFile || temp.length() < offset) fail(409, "PART_MISSING", "临时文件丢失或已截断")
            RandomAccessFile(temp, "rw").use { out ->
                // Ignore a partial write left behind by a process death before acknowledgement.
                if (out.length() != offset) out.setLength(offset)
                out.seek(offset)
                out.write(bytes)
                out.fd.sync()
            }
            val next = offset + bytes.size
            s.addProperty("offset", next)
            save(entry, s)
            next
        }
    }

    fun get(transferId: String, offset: Long, length: Int): ByteArray = checked {
        session(transferId) { entry, s ->
            checkRange(s, offset, length, "download")
            val bytes = ByteArray(length)
            RandomAccessFile(source(s), "r").use { input ->
                input.seek(offset)
                input.readFully(bytes)
            }
            source(s)
            // A successful GET does not imply the client committed this range.
            entry.setLastModified(System.currentTimeMillis())
            bytes
        }
    }
}
