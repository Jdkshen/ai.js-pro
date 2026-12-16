package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64

class McpRunArtifactsTest {
    @get:Rule val temp = TemporaryFolder()
    private val home by lazy { temp.newFolder("root") }
    private val storage by lazy { temp.newFolder("private") }
    private val failed = ToolkitIo.json("executionId" to "mcp-failed-1", "status" to "FAILED", "error" to "测试错误")
    private fun store() = McpRunArtifacts.forTesting(storage, home)
    private fun byName(record: JsonObject, name: String) = record.getAsJsonArray("items")
        .first { it.asJsonObject.tString("name") == name }.asJsonObject

    @Test fun failedRunSurvivesRestartAndReadsFrozenBytesInPages() {
        val source = File(home, "report.json")
        val bytes = """{"result":"中文😀"}""".toByteArray()
        source.writeBytes(bytes)
        val result = store().archive(failed, listOf(ToolkitIo.json("content" to "error")), "report.json")
        assertEquals("FAILED", result.tString("status"))
        assertEquals(3, result.getAsJsonArray("items").size())
        assertTrue(source.delete())
        val restarted = store()
        val record = restarted.list("mcp-failed-1")
        assertEquals("测试错误", record.getAsJsonObject("record").tString("error"))
        val file = byName(record, "report.json")
        assertEquals("application/json", file.tString("mime"))
        assertEquals(ToolkitIo.version(bytes), file.tString("sha256"))
        val read = ByteArrayOutputStream()
        var offset = 0
        while (true) {
            val page = restarted.read("mcp-failed-1", file.tString("artifactId"), offset, 3)
            read.write(Base64.getDecoder().decode(page.tString("base64")))
            if (page.get("nextOffset").isJsonNull) break
            offset = page.get("nextOffset").asInt
        }
        assertArrayEquals(bytes, read.toByteArray())
        val logs = restarted.read("mcp-failed-1", byName(record, "logs.json").tString("artifactId"), 0, 1024)
        val rows = JsonParser().parse(String(Base64.getDecoder().decode(logs.tString("base64")))).asJsonArray
        assertEquals("error", rows[0].asJsonObject.tString("content"))
    }

    @Test fun repeatedImportsKeepImagesAndReportLimitsWithoutDeletingOtherItems() {
        val store = store()
        val png = File(home, "capture.png")
        png.writeBytes(Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="))
        store.archive(failed, emptyList(), "capture.png")
        File(home, "summary.txt").writeText("报告")
        val updated = store.archive(failed, emptyList(), "summary.txt")
        assertEquals("image/png", byName(updated, "capture.png").tString("mime"))
        assertEquals("text/plain", byName(updated, "summary.txt").tString("mime"))
        RandomAccessFile(File(home, "huge.txt"), "rw").use { it.setLength(4 * 1024 * 1024L + 1) }
        val over = store.archive(failed, emptyList(), "huge.txt")
        assertEquals("file_too_large", over.getAsJsonArray("skipped")[0].asJsonObject.tString("reason"))
        assertEquals(4, over.getAsJsonArray("items").size())
        File(home, "fake.jpg").writeText("not an image")
        val invalid = store.archive(failed, emptyList(), "fake.jpg")
        assertEquals("unsupported_or_invalid_content", invalid.getAsJsonArray("skipped")[0].asJsonObject.tString("reason"))
    }

    @Test fun refusesOutsidePathsCrossRootAccessAndUnknownOrStaleIds() {
        val store = store()
        val data = store.archive(failed, emptyList(), null)
        val outside = temp.newFile("outside.txt")
        outside.writeText("should not be archived")
        assertTrue(runCatching { store.archive(failed, emptyList(), "../outside.txt") }.isFailure)
        val other = McpRunArtifacts.forTesting(storage, temp.newFolder("other"))
        assertTrue(runCatching { other.list("mcp-failed-1") }.isFailure)
        assertTrue(runCatching { store.read("mcp-failed-1", "../outside.txt", 0, 1) }.isFailure)
        val item = byName(data, "record.json").tString("artifactId")
        assertTrue(runCatching { store.read("mcp-failed-1", item, 0, 65537) }.isFailure)
        assertTrue(runCatching { store.read("mcp-failed-1", item, -1, 1) }.isFailure)
        assertEquals("should not be archived", outside.readText())
    }

    @Test fun retentionAndQuotaRemoveOldRunsFirst() {
        var now = 1700000000000L
        val store = McpRunArtifacts.forTesting(storage, home, days = 1, bytes = 8_192L) { now }
        File(home, "model.txt").writeText("a".repeat(4000))
        store.archive(failed, emptyList(), "model.txt")
        now++
        val passed = ToolkitIo.json("executionId" to "mcp-passed-2", "status" to "SUCCEEDED")
        store.archive(passed, emptyList(), "model.txt")
        assertTrue(runCatching { store.list("mcp-failed-1") }.isFailure)
        assertEquals("SUCCEEDED", store.list("mcp-passed-2").tString("status"))
        now += 86_400_001L
        assertTrue(runCatching { store.list("mcp-passed-2") }.isFailure)
        assertTrue(storage.listFiles().orEmpty().isEmpty())
    }
}
