package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.RandomAccessFile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Immutable payloads plus an atomically published manifest. No dependency on the live run map. */
internal class McpRunArtifacts private constructor(
    private val storage: File,
    private val root: File,
    private val retentionDays: Int,
    private val totalBudget: Long,
    private val now: () -> Long
) {
    constructor(context: Context, root: File) : this(
        File(context.applicationContext.noBackupFilesDir, "mcp/run-artifacts"), root,
        McpSettings.historyDays(context.applicationContext), TOTAL_BYTES, System::currentTimeMillis
    )

    companion object {
        private const val MAX_FILE = 4 * 1024 * 1024
        private const val MAX_LOGS = 512 * 1024
        private const val MAX_RECORD = 512 * 1024
        private const val MAX_ITEMS = 32
        private const val RUN_BYTES = 16L * 1024 * 1024
        private const val TOTAL_BYTES = 64L * 1024 * 1024
        private const val MAX_RUNS = 100
        private val hash = Regex("[a-f0-9]{64}")
        private val manifest = Regex("index-([0-9]+)\\.json")
        internal fun forTesting(storage: File, root: File, days: Int = 30, bytes: Long = TOTAL_BYTES,
                                clock: () -> Long = System::currentTimeMillis) =
            McpRunArtifacts(storage, root, days, bytes, clock)
    }

    private fun <T> locked(block: () -> T): T = ToolkitIo.withFileLocks(listOf(storage)) {
        check(storage.isDirectory || storage.mkdirs()) { "无法创建运行归档目录" }
        cleanup()
        block()
    }

    private fun directory(id: String): File {
        require(id.isNotBlank() && id.length <= 160) { "executionId 无效" }
        // Do not expose archives belonging to a different MCP operation root.
        val key = ToolkitIo.version((root.canonicalPath + "\u0000" + id).toByteArray())
        return File(storage, key).also { require(it.canonicalFile == File(storage.canonicalFile, key)) }
    }

    private fun index(dir: File) = dir.listFiles()?.mapNotNull { file ->
        manifest.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull()?.let { it to file }
    }?.maxByOrNull { it.first }

    private fun load(file: File) = JsonParser().parse(file.readText()).asJsonObject

    private fun current(id: String): JsonObject {
        val file = index(directory(id))?.second ?: throw ToolkitException(
            "RUN_ARCHIVE_NOT_FOUND", "未找到归档，可能尚未保存或已经过期。", "executionId")
        return load(file).also { check(it.tString("executionId") == id) { "归档记录不匹配" } }
    }

    private fun blob(dir: File, digest: String): File {
        require(hash.matches(digest)) { "归档摘要无效" }
        return File(dir, "$digest.bin")
    }

    private fun prune(dir: File, active: File, items: JsonArray) {
        val keep = items.map { blob(dir, it.asJsonObject.tString("sha256")).name }.toSet() + active.name
        dir.listFiles()?.filter { it.isFile && it.name !in keep }?.forEach { it.delete() }
    }

    /** Keep only complete generations. Remove interrupted copies before accounting for disk usage. */
    private fun cleanup(protect: File? = null) {
        val cutoff = now() - retentionDays * 86_400_000L
        var retained = 0
        var bytes = 0L
        val runs = storage.listFiles().orEmpty().filter { it.isDirectory && hash.matches(it.name) &&
            it.canonicalFile == File(storage.canonicalFile, it.name) }.map { it to index(it) }
            .sortedWith(compareByDescending<Pair<File, Pair<Long, File>?>> { it.first == protect }
                .thenByDescending { it.second?.first ?: 0L })
        for ((dir, active) in runs) {
            if (active != null && active.first >= cutoff) {
                val files = dir.listFiles().orEmpty()
                if (files.any { it.name.startsWith(".pending-") || (it != active.second && manifest.matches(it.name)) }) {
                    prune(dir, active.second, load(active.second).getAsJsonArray("items"))
                }
                val size = dir.listFiles().orEmpty().sumOf { it.length() }
                if (retained < MAX_RUNS && bytes + size <= totalBudget) {
                    retained++
                    bytes += size
                    continue
                }
            }
            check(dir != protect && dir.listFiles().orEmpty().all { it.isFile && it.delete() } && dir.delete()) {
                "无法释放已过期或超出容量的归档"
            }
        }
    }

    private fun publish(dir: File, target: File, bytes: ByteArray) {
        val tmp = File.createTempFile(".pending-", ".tmp", dir)
        try {
            tmp.outputStream().use { stream -> stream.write(bytes); stream.fd.sync() }
            check(tmp.renameTo(target)) { "归档写入失败，原版本仍可读取" }
        } finally { tmp.delete() }
    }

    private fun contentType(file: File, bytes: ByteArray): String? = when (file.extension.lowercase()) {
        "png" -> "image/png".takeIf { bytes.size >= 8 && bytes.copyOf(8).contentEquals(
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10)) }
        "jpg", "jpeg" -> "image/jpeg".takeIf { bytes.size >= 3 && bytes[0] == (-1).toByte() &&
            bytes[1] == 0xd8.toByte() && bytes[2] == (-1).toByte() }
        "json", "txt", "log", "md", "csv" -> {
            val text = runCatching { ToolkitIo.text(bytes) }.getOrNull()
            when {
                text == null || '\u0000' in text -> null
                file.extension.equals("json", true) -> "application/json".takeIf {
                    text.isNotBlank() && runCatching { JsonParser().parse(text) }.isSuccess }
                file.extension.equals("md", true) -> "text/markdown"
                file.extension.equals("csv", true) -> "text/csv"
                else -> "text/plain"
            }
        }
        else -> null
    }

    fun archive(record: JsonObject, logs: List<JsonObject>, path: String?): JsonObject = locked {
        val id = record.tString("executionId")
        val status = record.tString("status")
        val dir = directory(id)
        val previous = index(dir)
        val old = previous?.second?.let(::load)
        val items = linkedMapOf<String, JsonObject>()
        old?.getAsJsonArray("items")?.forEach {
            val entry = it.asJsonObject
            if (entry.tString("kind") == "file") items[entry.tString("name")] = entry
        }
        val skipped = JsonArray()
        val payloads = linkedMapOf<String, ByteArray>()
        fun skip(name: String, reason: String, size: Long? = null) {
            skipped.add(ToolkitIo.json("name" to name, "reason" to reason, "sizeBytes" to size))
        }
        fun add(kind: String, name: String, mime: String, bytes: ByteArray) {
            val sha = ToolkitIo.version(bytes)
            val key = if (kind == "file") name else "\u0000$kind"
            val artifactId = ToolkitIo.version(("$id\u0000$key\u0000$sha").toByteArray())
            items[key] = ToolkitIo.json("artifactId" to artifactId, "name" to name, "kind" to kind,
                "mime" to mime, "sizeBytes" to bytes.size, "sha256" to sha)
            payloads[sha] = bytes
        }
        val recordBytes = record.toString().toByteArray()
        val summary = if (recordBytes.size <= 16 * 1024) record else
            ToolkitIo.json("executionId" to id, "status" to status, "summaryOnly" to true)
        if (recordBytes.size <= MAX_RECORD) add("record", "record.json", "application/json", recordBytes)
        else {
            skip("record.json", "record_truncated", recordBytes.size.toLong())
            add("record", "record.json", "application/json", summary.toString().toByteArray())
        }
        val tail = arrayListOf<String>()
        var used = 2
        for (log in logs.asReversed()) {
            val row = log.toString()
            used += row.toByteArray().size + 1
            if (used > MAX_LOGS) break
            tail.add(row)
        }
        if (tail.size < logs.size) skip("logs.json", "older_logs_truncated")
        add("logs", "logs.json", "application/json", tail.asReversed().joinToString(",", "[", "]").toByteArray())

        if (path != null) {
            val source = ToolkitIo.resolve(root, path)
            val name = source.relativeTo(root.canonicalFile).invariantSeparatorsPath
            val size = source.length()
            when {
                !source.isFile || !source.canRead() -> skip(name, "not_readable")
                size > MAX_FILE -> skip(name, "file_too_large", size)
                name !in items && items.size >= MAX_ITEMS -> skip(name, "item_limit", size)
                items.filter { (key, value) -> key != name && value.tString("kind") == "file" }
                    .values.sumOf { it.get("sizeBytes").asLong } + size > RUN_BYTES - MAX_LOGS - MAX_RECORD ->
                    skip(name, "run_byte_limit", size)
                else -> {
                    val modified = source.lastModified()
                    val bytes = runCatching { ToolkitIo.read(source.inputStream(), MAX_FILE) }.getOrNull()
                    val mime = bytes?.let { contentType(source, it) }
                    when {
                        bytes == null -> skip(name, "read_failed")
                        bytes.size.toLong() != size || source.length() != size || source.lastModified() != modified ->
                            skip(name, "source_changed")
                        mime == null -> skip(name, "unsupported_or_invalid_content", size)
                        else -> add("file", name, mime, bytes)
                    }
                }
            }
        }
        val stamp = maxOf(now(), (previous?.first ?: 0L) + 1L)
        val info = ToolkitIo.json("executionId" to id, "status" to status, "record" to summary,
            "archivedAt" to stamp, "retentionDays" to retentionDays,
            "maxFileBytes" to MAX_FILE, "maxRunBytes" to RUN_BYTES, "maxTotalBytes" to totalBudget,
            "logCount" to tail.size, "items" to items.values, "skipped" to skipped)
        val indexBytes = info.toString().toByteArray()
        check(items.values.sumOf { it.get("sizeBytes").asLong } + indexBytes.size <= totalBudget) {
            "单次归档超过总容量，保留上一次归档" }
        check(dir.isDirectory || dir.mkdir()) { "无法创建归档" }
        val target = File(dir, "index-$stamp.json")
        try {
            for ((digest, bytes) in payloads) {
                val file = blob(dir, digest)
                if (!file.isFile) publish(dir, file, bytes)
            }
            publish(dir, target, indexBytes)
        } finally {
            val active = index(dir)?.second
            if (active != null) prune(dir, active, load(active).getAsJsonArray("items"))
        }
        cleanup(dir)
        info
    }

    fun list(executionId: String): JsonObject = locked { current(executionId) }

    @OptIn(ExperimentalEncodingApi::class)
    fun read(executionId: String, artifactId: String, offset: Int, maxBytes: Int): JsonObject = locked {
        require(maxBytes in 1..65536) { "maxBytes 必须在 1..65536 范围内" }
        val info = current(executionId)
        val item = info.getAsJsonArray("items").firstOrNull { it.asJsonObject.tString("artifactId") == artifactId }
            ?.asJsonObject ?: throw ToolkitException("ARTIFACT_NOT_FOUND", "该次运行没有此产物。", "artifactId")
        val file = blob(directory(executionId), item.tString("sha256"))
        val size = item.get("sizeBytes").asInt
        check(file.isFile && file.length() == size.toLong()) { "归档数据不完整" }
        require(offset in 0..size) { "offset 超出文件字节范围" }
        val bytes = ByteArray(minOf(size - offset, maxBytes))
        RandomAccessFile(file, "r").use { input -> input.seek(offset.toLong()); input.readFully(bytes) }
        val end = offset + bytes.size
        item.apply {
            addProperty("executionId", executionId)
            addProperty("status", info.tString("status"))
            addProperty("offset", offset)
            addProperty("offsetUnit", "bytes")
            addProperty("base64", Base64.encode(bytes))
            addProperty("hasMore", end < size)
            addProperty("nextOffset", end.takeIf { it < size })
        }
    }
}
