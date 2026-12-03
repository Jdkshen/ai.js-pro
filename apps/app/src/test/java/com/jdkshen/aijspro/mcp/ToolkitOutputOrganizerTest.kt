package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ToolkitOutputOrganizerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun pair(): Triple<ToolkitOutputOrganizer, File, File> {
        val root = temp.newFolder("root")
        val store = temp.newFolder("store")
        return Triple(ToolkitOutputOrganizer(store, root), root, store)
    }

    private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject().apply {
        pairs.forEach { (name, value) ->
            when (value) {
                null -> add(name, com.google.gson.JsonNull.INSTANCE)
                is String -> addProperty(name, value)
                is Int -> addProperty(name, value)
                is Boolean -> addProperty(name, value)
                is com.google.gson.JsonElement -> add(name, value)
                else -> throw IllegalArgumentException("unsupported: " + name)
            }
        }
    }

    @Test
    fun bareFileAutoCreatesDatedProjectAndPersistsDefault() {
        val (organizer, root, _) = pair()
        val result = organizer.organize("out-v3.apk", true, "file_write_bytes")
        val target = File(result.path)
        assertTrue(target.parentFile.name.matches(Regex("mcp-out-[0-9]{8}")))
        assertEquals(root.path, target.parentFile.parentFile.path)
        assertTrue(target.parentFile.isDirectory)
        assertNotNull(result.organized)
        assertEquals("file_write_bytes", result.organized!!.get("label").asString)
        assertEquals(target.parentFile.path, organizer.projectDir()?.path)
        assertEquals(target.parentFile.name, organizer.state().get("name").asString)
    }

    @Test
    fun explicitProjectOverridesAutoAndBareFilesGoThere() {
        val (organizer, root, _) = pair()
        val project = organizer.ensureProject("云镜分析")
        assertEquals("云镜分析", project.name)
        assertEquals(project.path, organizer.projectDir()?.path)
        val result = organizer.organize("out-v3b.apk", true, "file_write_bytes")
        assertEquals(File(project, "out-v3b.apk").path, result.path)
        assertEquals(project.path, result.organized!!.get("projectDir").asString)
        assertFalse(organizer.organize("sub/out.txt", true).organized != null)
    }

    @Test
    fun explicitSubdirAndOrganizeFalseAreRespected() {
        val (organizer, root, _) = pair()
        organizer.ensureProject("proj")
        File(root, "sub").mkdirs()
        val sub = organizer.organize("sub/out.bin", true)
        assertEquals(File(root, "sub/out.bin").path, sub.path)
        assertNull(sub.organized)
        val disabled = organizer.organize("plain.bin", false)
        assertEquals(File(root, "plain.bin").path, disabled.path)
        assertNull(disabled.organized)
    }

    @Test
    fun existingRootTargetsStayInPlaceWithoutCreatingAProject() {
        val (organizer, root, _) = pair()
        val existing = File(root, "MCP-实测.md").apply { writeText("existing document") }
        for (path in listOf(existing.name, existing.absolutePath)) {
            val result = organizer.organize(path, true, "file_edit_text")
            assertEquals(existing.canonicalPath, result.path)
            assertNull(result.organized)
        }
        assertNull("编辑现有文件不应顺带创建默认项目", organizer.projectDir())
        assertEquals("existing document", existing.readText())
    }

    @Test
    fun existingAbsoluteDocumentEditsTheRequestedVersionAndLeavesProjectCopyUntouched() {
        val (organizer, root, store) = pair()
        val project = organizer.ensureProject("云镜APK-3.3.1")
        val original = File(root, "MCP-实测.md").apply { writeText("root document") }
        val shadow = File(project, original.name).apply { writeText("project document") }
        val toolkit = McpFileToolkit(root, store)
        val version = toolkit.call("file_stat", obj("path" to original.absolutePath))
            .getAsJsonObject("data").get("targetVersion").asString
        val result = toolkit.call("file_edit_text", obj(
            "path" to original.absolutePath, "targetVersion" to version, "encoding" to "utf-8",
            "edits" to com.google.gson.JsonParser().parse(
                """[{"mode":"replace_match","matchText":"root","writeText":"updated"}]"""
            ).asJsonArray,
        ))
        assertEquals("updated document", original.readText())
        assertEquals("project document", shadow.readText())
        assertEquals(original.canonicalPath, result.get("resolvedPath").asString)
        assertEquals(original.canonicalPath, result.getAsJsonObject("data").get("resolvedPath").asString)
        assertFalse(result.has("organized"))
    }

    @Test
    fun existingBareByteTargetAndExplicitOrganizeFalseNeverRedirect() {
        val (organizer, root, store) = pair()
        val project = organizer.ensureProject("proj")
        val existing = File(root, "existing.bin").apply { writeBytes(byteArrayOf(1)) }
        val shadow = File(project, existing.name).apply { writeBytes(byteArrayOf(9)) }
        val toolkit = McpFileToolkit(root, store)
        val result = toolkit.call("file_write_bytes", obj(
            "path" to existing.name, "targetVersion" to ToolkitIo.sha(existing), "hex" to "02", "organize" to true,
        ))
        assertEquals(existing.canonicalPath, result.get("resolvedPath").asString)
        assertEquals(2, existing.readBytes().single().toInt())
        assertEquals(9, shadow.readBytes().single().toInt())
        assertFalse(result.has("organized"))
        val fresh = File(root, "fresh.bin")
        val disabled = toolkit.call("file_write_bytes", obj(
            "path" to fresh.absolutePath, "targetVersion" to "missing", "hex" to "03", "organize" to false,
        ))
        assertEquals(fresh.canonicalPath, disabled.get("resolvedPath").asString)
        assertTrue(fresh.isFile)
        assertFalse(File(project, fresh.name).exists())
    }

    @Test
    fun staleOrMissingVersionedUpdatesReportOriginalPathAndNeverTouchProjectCopy() {
        val (organizer, root, store) = pair()
        val project = organizer.ensureProject("proj")
        val original = File(root, "MCP-实测.md").apply { writeText("before") }
        val oldVersion = ToolkitIo.sha(original)
        original.writeText("concurrent update")
        val shadow = File(project, original.name).apply { writeText("project document") }
        val toolkit = McpFileToolkit(root, store)
        for (missing in listOf(false, true)) {
            if (missing) assertTrue(original.delete())
            val failure = runCatching {
                toolkit.call("file_edit_text", obj(
                    "path" to original.absolutePath, "targetVersion" to oldVersion, "encoding" to "utf-8",
                    "edits" to com.google.gson.JsonParser().parse(
                        """[{"mode":"write_target","writeText":"wrong write"}]"""
                    ).asJsonArray,
                ))
            }.exceptionOrNull()
            assertTrue(failure is McpFileToolkit.WriteFailure)
            failure as McpFileToolkit.WriteFailure
            assertEquals("VERSION_CONFLICT", failure.reasonCode)
            assertEquals(original.canonicalPath, failure.details.get("resolvedPath").asString)
            assertTrue(failure.details.get("organized").isJsonNull)
            assertTrue(failure.cause is IOException)
            assertTrue(failure.message.orEmpty().contains("resolvedPath=" + original.canonicalPath))
            assertEquals("project document", shadow.readText())
            if (!missing) assertEquals("concurrent update", original.readText())
        }
    }

    @Test
    fun failedNewOutputReportsTheActualOrganizedTargetAndPreservesExistingContent() {
        val (organizer, root, store) = pair()
        val project = organizer.ensureProject("proj")
        val existing = File(project, "out.bin").apply { writeBytes(byteArrayOf(7)) }
        val toolkit = McpFileToolkit(root, store)
        val failure = runCatching {
            toolkit.call("file_write_bytes", obj("path" to "out.bin", "targetVersion" to "missing", "hex" to "01"))
        }.exceptionOrNull() as McpFileToolkit.WriteFailure
        assertEquals("VERSION_CONFLICT", failure.reasonCode)
        assertEquals(existing.canonicalPath, failure.details.get("resolvedPath").asString)
        assertEquals(existing.canonicalPath, failure.details.getAsJsonObject("organized").get("to").asString)
        assertEquals(7, existing.readBytes().single().toInt())
        assertFalse(File(root, "out.bin").exists())

        val missingParent = File(root, "missing/out.bin")
        val io = runCatching {
            toolkit.call("file_write_bytes", obj(
                "path" to missingParent.absolutePath, "targetVersion" to "missing", "hex" to "01",
            ))
        }.exceptionOrNull() as McpFileToolkit.WriteFailure
        assertEquals("FILE_WRITE_FAILED", io.reasonCode)
        assertEquals(missingParent.canonicalPath, io.details.get("resolvedPath").asString)
        assertTrue(io.details.get("organized").isJsonNull)
        assertFalse(missingParent.exists())
    }

    @Test
    fun concurrentWritersAcrossToolkitInstancesHaveExactlyOneVersionWinner() {
        val (organizer, root, store) = pair()
        val project = organizer.ensureProject("proj")
        val target = File(root, "shared.bin").apply { writeBytes(byteArrayOf(0)) }
        val projectCopy = File(project, target.name).apply { writeText("untouched") }
        for (creating in listOf(false, true)) {
            val name = if (creating) "created.bin" else target.name
            val resolved = if (creating) File(project, name) else target
            val version = if (creating) "missing" else ToolkitIo.sha(target)
            val gate = CyclicBarrier(8)
            val winners = ConcurrentLinkedQueue<JsonObject>()
            val failures = ConcurrentLinkedQueue<Throwable>()
            val pool = Executors.newFixedThreadPool(8)
            try {
                val pending = (1..8).map { value -> pool.submit(Callable {
                    val toolkit = McpFileToolkit(root, store)
                    gate.await(10, TimeUnit.SECONDS)
                    try {
                        winners.add(toolkit.call("file_write_bytes", obj(
                            "path" to name, "targetVersion" to version,
                            "hex" to ("0" + value).repeat(65536),
                        )))
                    } catch (error: Throwable) { failures.add(error) }
                }) }
                pending.forEach { it.get(20, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
            }
            assertEquals("只有一个 CAS 写入可以成功（creating=$creating）", 1, winners.size)
            assertEquals(7, failures.size)
            failures.forEach { error ->
                assertTrue(error.toString(), error is McpFileToolkit.WriteFailure)
                error as McpFileToolkit.WriteFailure
                assertEquals("VERSION_CONFLICT", error.reasonCode)
                assertEquals(resolved.canonicalPath, error.details.get("resolvedPath").asString)
            }
            val winner = winners.single().getAsJsonObject("data")
            assertEquals(ToolkitIo.sha(resolved), winner.get("targetVersion").asString)
            assertEquals(resolved.canonicalPath, winner.get("resolvedPath").asString)
            assertEquals(65536L, resolved.length())
            assertEquals("untouched", projectCopy.readText())
            assertTrue(resolved.parentFile.listFiles()!!.none { it.name.startsWith(".aijspro-") })
        }
    }

    @Test
    fun tidyDefaultsToDryRunAndRealMoveOnlyRenames() {
        val (organizer, root, _) = pair()
        organizer.ensureProject("proj")
        val a = File(root, "a.txt").apply { writeText("a") }
        val b = File(root, "b.txt").apply { writeText("b") }
        val preview = organizer.tidy(listOf("a.txt", "b.txt"), true)
        assertTrue(preview.get("dryRun").asBoolean)
        assertEquals(2, preview.getAsJsonArray("moved").size())
        assertTrue(a.isFile)
        assertTrue(b.isFile)
        assertFalse(File(root, "proj/_incoming/a.txt").exists())

        val moved = organizer.tidy(listOf("a.txt", "b.txt"), false)
        assertFalse(moved.get("dryRun").asBoolean)
        assertEquals(2, moved.getAsJsonArray("moved").size())
        assertFalse(a.exists())
        assertFalse(b.exists())
        assertTrue(File(root, "proj/_incoming/a.txt").isFile)
        assertTrue(File(root, "proj/_incoming/b.txt").isFile)

        File(root, "b.txt").writeText("again")
        val conflict = organizer.tidy(listOf("b.txt"), false)
        assertEquals(1, conflict.getAsJsonArray("moved").size())
        assertTrue(File(root, "proj/_incoming/b-1.txt").isFile)
    }

    @Test
    fun projectFolderStateCreateAndSetShapes() {
        val (organizer, root, _) = pair()
        val initial = organizer.state()
        assertFalse(initial.get("isDefault").asBoolean)
        assertTrue(initial.get("candidates").isJsonArray)
        val created = organizer.call(obj("action" to "create", "name" to "云镜分析"))
        assertEquals("云镜分析", created.get("name").asString)
        assertTrue(created.get("isDefault").asBoolean)
        assertEquals(File(root, "云镜分析").path, created.get("projectDir").asString)
        val set = organizer.call(obj("action" to "set", "name" to "proj2"))
        assertEquals(File(root, "proj2").path, set.get("projectDir").asString)
        assertTrue(File(root, "proj2").isDirectory)
    }

    @Test
    fun fileMoveOverwriteIsOptionalAndAliasErrorNamesCorrectFields() {
        val (_, root, store) = pair()
        val files = McpFileToolkit(root, store)
        File(root, "from.txt").writeText("x")
        val moved = files.call("file_move", obj(
            "sourcePath" to "from.txt", "destinationPath" to "to.txt",
        )).getAsJsonObject("data")
        assertTrue(moved.get("moved").asBoolean)
        assertTrue(File(root, "to.txt").isFile)
        val error = runCatching {
            files.call("file_move", obj("source" to "to.txt", "destination" to "other.txt"))
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("sourcePath"))
        assertTrue(error?.message.orEmpty().contains("destinationPath"))
    }

    @Test
    fun fileWriteBytesIntegrationOrganizesAndReports() {
        val (_, root, store) = pair()
        val files = McpFileToolkit(root, store)
        val response = files.call("file_write_bytes", obj(
            "path" to "out.bin", "targetVersion" to "missing", "hex" to "00",
        ))
        val data = response.getAsJsonObject("data")
        val target = File(data.get("path").asString)
        assertTrue(target.parentFile.name.matches(Regex("mcp-out-[0-9]{8}")))
        assertTrue(target.isFile)
        assertEquals(target.path, response.getAsJsonObject("organized").get("to").asString)
        assertEquals(target.path, data.getAsJsonObject("organized").get("to").asString)

        File(root, "sub").mkdirs()
        val explicit = files.call("file_write_bytes", obj(
            "path" to "sub/explicit.bin", "targetVersion" to "missing", "hex" to "00",
        )).getAsJsonObject("data")
        assertEquals(File(root, "sub/explicit.bin").path, explicit.get("path").asString)

        val disabled = files.call("file_write_bytes", obj(
            "path" to "plain.bin", "targetVersion" to "missing", "hex" to "00", "organize" to false,
        )).getAsJsonObject("data")
        assertEquals(File(root, "plain.bin").path, disabled.get("path").asString)

        val edits = com.google.gson.JsonParser().parse(
            """[{"mode":"write_target","matchText":"","writeText":"hello"}]"""
        ).asJsonArray
        val edited = files.call("file_edit_text", obj(
            "path" to "note.txt", "targetVersion" to "missing", "encoding" to "utf-8", "edits" to edits,
        ))
        val editedPath = File(edited.getAsJsonObject("data").get("path").asString)
        assertTrue(editedPath.parentFile.name.matches(Regex("mcp-out-[0-9]{8}")))
        assertTrue(editedPath.isFile)
        assertNotNull(edited.getAsJsonObject("organized"))
    }
}
