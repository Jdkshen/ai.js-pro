package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.math.BigInteger
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class McpFileTransfersTest {
    @get:Rule val temp = TemporaryFolder()

    private val root by lazy { temp.newFolder("scripts") }
    private val state by lazy { temp.newFolder("private") }
    private fun open() = McpFileTransfers(state, McpFileToolkit(root)::resolveTransferPath)

    private fun sha(bytes: ByteArray) =
        BigInteger(1, MessageDigest.getInstance("SHA-256").digest(bytes)).toString(16).padStart(64, '0')

    private fun McpFileTransfers.upload(path: String, data: ByteArray, version: String = "missing") =
        call("file_upload", JsonObject().apply {
            addProperty("path", path)
            addProperty("size", data.size.toLong())
            addProperty("sha256", sha(data))
            addProperty("targetVersion", version)
        })

    private fun McpFileTransfers.download(path: String) =
        call("file_download", JsonObject().apply { addProperty("path", path) })

    private fun McpFileTransfers.resume(id: String, action: String = "status") =
        call("file_resume", JsonObject().apply {
            addProperty("transferId", id)
            addProperty("action", action)
        })

    private val JsonObject.id: String get() = get("transferId").asString

    private fun rejected(block: () -> Any?) {
        val failure = runCatching(block).exceptionOrNull()
        assertTrue("Expected a transfer error, got $failure", failure is TransferFailure)
    }

    @Test fun uploadSurvivesRestartAndOnlyPublishesAfterFullHashCheck() {
        val target = root.resolve("原生 库.so")
        val chunk = ByteArray(McpFileTransfers.MAX_CHUNK) { it.toByte() }
        val tail = byteArrayOf(0, -1, 67, 0, 4)
        val payload = chunk + tail
        val first = open()
        val token = first.upload(target.name, payload)
        assertEquals("upload", token["direction"].asString)
        assertEquals("/mcp/transfer/${token.id}", token["endpoint"].asString)
        assertEquals(chunk.size, token["chunkSize"].asInt)
        assertEquals(chunk.size.toLong(), first.put(token.id, 0, chunk, sha(chunk)))
        assertFalse(target.exists())

        val restarted = open()
        val status = restarted.resume(token.id)
        assertEquals(chunk.size.toLong(), status["offset"].asLong)
        assertEquals(sha(payload), status["sha256"].asString)
        assertFalse(status["complete"].asBoolean)
        assertEquals(payload.size.toLong(), restarted.put(token.id, chunk.size.toLong(), tail, sha(tail)))
        assertFalse(target.exists())
        val result = restarted.resume(token.id, "finish")
        assertTrue(result["complete"].asBoolean)
        assertEquals(sha(payload), result["sha256"].asString)
        assertArrayEquals(payload, target.readBytes())
        assertEquals(listOf(target.name), root.list()!!.toList())
    }

    @Test fun invalidChunkNeverAdvancesOffsetOrReplacesDestination() {
        val old = "keep me".toByteArray()
        val file = root.resolve("lib.so").apply { writeBytes(old) }
        val data = byteArrayOf(1, 2, 3, 4)
        val service = open()
        val id = service.upload(file.path, data, sha(old)).id
        rejected { service.put(id, 0, data, sha(old)) }
        rejected { service.put(id, 1, byteArrayOf(1), sha(byteArrayOf(1))) }
        rejected { service.put(id, 0, data + data, sha(data + data)) }
        assertEquals(0L, service.resume(id)["offset"].asLong)
        val part = data.copyOf(2)
        service.put(id, 0, part, sha(part))
        rejected { service.put(id, 0, part, sha(part)) }
        assertEquals(2L, service.resume(id)["offset"].asLong)
        rejected { service.resume(id, "finish") }
        assertArrayEquals(old, file.readBytes())
    }

    @Test fun validChunkHashDoesNotBypassWrongWholeFileHash() {
        val file = root.resolve("preserved.so").apply { writeText("old") }
        val service = open()
        val id = service.upload(file.name, "abc".toByteArray(), sha(file.readBytes())).id
        val corrupt = "abd".toByteArray()
        service.put(id, 0, corrupt, sha(corrupt))
        rejected { service.resume(id, "finish") }
        assertEquals("old", file.readText())
    }

    @Test fun uploadChecksTargetAgainAtCommitForBothCreationAndReplacement() {
        val service = open()
        val bytes = "new".toByteArray()
        for (existing in listOf(false, true)) {
            val file = root.resolve("race-$existing.so")
            if (existing) file.writeText("old")
            val expected = if (existing) sha(file.readBytes()) else "missing"
            val id = service.upload(file.name, bytes, expected).id
            service.put(id, 0, bytes, sha(bytes))
            file.writeText("concurrent edit")
            rejected { service.resume(id, "finish") }
            assertEquals("concurrent edit", file.readText())
        }
    }

    @Test fun overwriteRequiresMatchingVersionAndKeepsOriginalUntilFinish() {
        val file = root.resolve("lib.so").apply { writeText("old") }
        val bytes = "update".toByteArray()
        val service = open()
        rejected { service.upload(file.name, bytes) }
        rejected { service.upload(file.name, bytes, sha(bytes)) }
        val id = service.upload(file.name, bytes, sha(file.readBytes())).id
        service.put(id, 0, bytes, sha(bytes))
        assertEquals("old", file.readText())
        service.resume(id, "finish")
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun emptyFileCommitsWithNoChunks() {
        val service = open()
        val id = service.upload("empty.so", byteArrayOf()).id
        assertTrue(service.resume(id, "finish")["complete"].asBoolean)
        assertArrayEquals(byteArrayOf(), root.resolve("empty.so").readBytes())
    }

    @Test fun cancelRevokesUploadAndRemovesPartialBytes() {
        val service = open()
        val part = byteArrayOf(1, 2)
        val id = service.upload("cancelled.so", part + part).id
        service.put(id, 0, part, sha(part))
        service.resume(id, "cancel")
        val restarted = open()
        rejected { restarted.put(id, 2, part, sha(part)) }
        rejected { restarted.resume(id, "finish") }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun expiredHandlesDiscardUnpublishedDataAndKeepTheOriginal() {
        val original = root.resolve("original.so").apply { writeText("original") }
        val service = open()
        val part = byteArrayOf(0, -1)
        val up = service.upload(original.name, part + part, sha(original.readBytes())).id
        service.put(up, 0, part, sha(part))
        val down = service.download(original.name).id
        val yesterday = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25)
        listOf(up, down).forEach { id ->
            assertTrue(state.resolve("$id.json").setLastModified(yesterday))
        }
        val restarted = open()
        rejected { restarted.put(up, part.size.toLong(), part, sha(part)) }
        rejected { restarted.get(down, 0, 1) }
        assertEquals(listOf(original.name), root.list()!!.toList())
        assertEquals("original", original.readText())
    }

    @Test fun lostControlAndChunkResponsesCanBeRetriedWithoutDuplicatingData() {
        val file = root.resolve("retry.so")
        val bytes = byteArrayOf(0, 1, -1, 3)
        val service = open()
        val original = service.upload(file.name, bytes)
        val retry = service.upload(file.name, bytes)
        assertEquals(original.id, retry.id)
        val head = bytes.copyOf(2)
        service.put(retry.id, 0, head, sha(head))
        // Simulate a crash with unacknowledged bytes already on disk.
        root.listFiles()!!.single { it.extension == "part" }.appendBytes(byteArrayOf(42))
        val restarted = open()
        val offset = restarted.resume(retry.id)["offset"].asLong
        assertEquals(2L, offset)
        val tail = bytes.copyOfRange(offset.toInt(), bytes.size)
        restarted.put(retry.id, offset, tail, sha(tail))
        restarted.resume(retry.id, "finish")
        assertArrayEquals(bytes, file.readBytes())
        val receipt = open().resume(retry.id, "finish")
        assertTrue(receipt["complete"].asBoolean)
        assertEquals(sha(bytes), receipt["sha256"].asString)
        assertEquals(listOf(file.name), root.list()!!.toList())
    }

    @Test fun retryAfterRenameButBeforeReceiptVerifiesPublishedContent() {
        val file = root.resolve("recovery.so")
        val bytes = "verified content".toByteArray()
        val service = open()
        val id = service.upload(file.name, bytes).id
        service.put(id, 0, bytes, sha(bytes))
        val part = root.listFiles()!!.single { it.extension == "part" }
        assertTrue(part.renameTo(file))
        assertTrue(open().resume(id)["complete"].asBoolean)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun finishDetectsChangedSourceEvenIfLengthAndTimestampWerePreserved() {
        val source = root.resolve("mutable.so").apply { writeText("same size") }
        val modified = source.lastModified()
        val service = open()
        val id = service.download(source.name).id
        service.get(id, 0, source.length().toInt())
        source.writeText("tampering")
        assertTrue(source.setLastModified(modified))
        assertEquals(modified, source.lastModified())
        rejected { service.resume(id, "finish") }
    }

    @Test fun modifiedStagingFileCannotBePublished() {
        val file = root.resolve("lib.so")
        val bytes = byteArrayOf(42, 0, -1)
        val service = open()
        val id = service.upload(file.name, bytes).id
        service.put(id, 0, bytes, sha(bytes))
        root.listFiles()!!.single { it.extension == "part" }.writeBytes(bytes.reversedArray())
        rejected { open().resume(id, "finish") }
        assertFalse(file.exists())
    }

    @Test fun uploadChunkLimitAppliesEvenWhenTheFileIsLarger() {
        val service = open()
        val data = ByteArray(McpFileTransfers.MAX_CHUNK + 1)
        val id = service.upload("large.so", data).id
        rejected { service.put(id, 0, data, sha(data)) }
        assertEquals(0L, service.resume(id)["offset"].asLong)
        assertFalse(root.resolve("large.so").exists())
    }

    @Test fun concurrentRetriesCannotAppendTheSameChunkTwice() {
        val service = open()
        val part = ByteArray(8192) { it.toByte() }
        val hash = sha(part)
        val id = service.upload("parallel.so", part + part).id
        val pool = Executors.newFixedThreadPool(2)
        val gate = CountDownLatch(1)
        try {
            val requests = List(2) {
                pool.submit<Boolean> {
                    gate.await()
                    try {
                        service.put(id, 0, part, hash) == part.size.toLong()
                    } catch (_: TransferFailure) {
                        false
                    }
                }
            }
            gate.countDown()
            val replies = requests.map { it.get(10, TimeUnit.SECONDS) }
            assertTrue("at least one write must be accepted", replies.any { it })
            assertEquals(part.size.toLong(), service.resume(id)["offset"].asLong)
            service.put(id, part.size.toLong(), part, hash)
            service.resume(id, "finish")
            assertArrayEquals(part + part, root.resolve("parallel.so").readBytes())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun downloadHasCompactMetadataAndExactRestartableRandomAccess() {
        val bytes = ByteArray(McpFileTransfers.MAX_CHUNK + 17) { (it * 31).toByte() }
        val file = root.resolve("download.so").apply { writeBytes(bytes) }
        val service = open()
        val info = service.download(file.name)
        assertEquals("download", info["direction"].asString)
        assertEquals(bytes.size.toLong(), info["size"].asLong)
        assertEquals(sha(bytes), info["sha256"].asString)
        assertTrue("file body must stay outside JSON", info.toString().length < 4096)
        val first = service.get(info.id, 0, McpFileTransfers.MAX_CHUNK)
        val restarted = open()
        val tail = restarted.get(info.id, first.size.toLong(), 17)
        assertArrayEquals(bytes, first + tail)
        assertArrayEquals(tail, restarted.get(info.id, first.size.toLong(), 17))
        assertArrayEquals(bytes.copyOfRange(5, 9), restarted.get(info.id, 5, 4))
        assertTrue(restarted.resume(info.id, "finish")["complete"].asBoolean)
    }

    @Test fun downloadStartRetryIsScopedToTheRequestAndIgnoresCorruptRecords() {
        val source = root.resolve("same.so").apply { writeText("hello") }
        state.resolve("a".repeat(64) + ".json").writeText("{")
        val service = open()
        fun start(key: String) = service.call("file_download", ToolkitIo.json(
            "requestId" to key, "path" to source.name, "targetVersion" to ToolkitIo.sha(source)))
        val first = start("client-one")
        assertEquals(first.id, start("client-one").id)
        val another = start("client-two")
        assertTrue(first.id != another.id)
        service.resume(first.id, "cancel")
        assertArrayEquals(source.readBytes(), service.get(another.id, 0, 5))
        rejected { service.resume("a".repeat(64)) }
    }

    @Test fun rejectInvalidRangesWrongDirectionAndChangedSource() {
        val bytes = byteArrayOf(0, 1, 2, 3)
        val file = root.resolve("source.so").apply { writeBytes(bytes) }
        val service = open()
        val id = service.download(file.path).id
        rejected { service.get(id, -1, 1) }
        rejected { service.get(id, Long.MAX_VALUE, 2) }
        rejected { service.get(id, 2, 3) }
        rejected { service.get(id, 0, McpFileTransfers.MAX_CHUNK + 1) }
        rejected { service.put(id, 0, bytes, sha(bytes)) }
        val upload = service.upload("target.so", bytes)
        rejected { service.get(upload.id, 0, 1) }
        file.appendBytes(bytes)
        rejected { service.get(id, 0, 1) }
        assertArrayEquals(bytes + bytes, file.readBytes())
    }

    @Test fun operationsStayInsideConfiguredRootAndRejectForgedHandles() {
        val service = open()
        val outside = temp.newFile("outside.so").apply { writeText("private") }
        rejected { service.download(outside.path) }
        rejected { service.upload("../new.so", byteArrayOf(1)) }
        rejected { service.resume("../outside.so", "cancel") }
        rejected { service.get("f".repeat(64), 0, 1) }
        assertEquals("private", outside.readText())
        assertFalse(temp.root.resolve("new.so").exists())
    }

    @Test fun staleDownloadHandleCannotBypassRevokedAccess() {
        val file = root.resolve("private.so").apply { writeText("private") }
        val toolkit = McpFileToolkit(root)
        var allowed = true
        val service = McpFileTransfers(state) { raw ->
            if (!allowed) throw SecurityException("revoked")
            toolkit.resolveTransferPath(raw)
        }
        val id = service.download(file.name).id
        allowed = false
        rejected { service.get(id, 0, 1) }
    }
}
