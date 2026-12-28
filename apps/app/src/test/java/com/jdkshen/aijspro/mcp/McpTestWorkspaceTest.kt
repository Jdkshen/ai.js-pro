package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

class McpTestWorkspaceTest {
    @get:Rule val temp: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    private fun rootKey() = Files.readAttributes(temp.root.toPath(), BasicFileAttributes::class.java,
        LinkOption.NOFOLLOW_LINKS).fileKey()

    // Windows JDK 17 supplies no fileKey. Run the lifecycle cases on Android/Linux,
    // and verify refusal before allocation on providers without identity support.
    private fun createWorkspace(): McpTestWorkspace {
        assumeNotNull(rootKey())
        return McpTestWorkspace.create(temp.root)
    }

    @Test fun allocationRequiresDirectoryIdentity() {
        val existing = temp.newFile("original").apply { writeText("keep") }
        if (rootKey() == null) {
            assertThrows(IllegalStateException::class.java) { McpTestWorkspace.create(temp.root) }
        } else {
            val run = createWorkspace()
            run.finish(failed = false)
            run.awaitState("CLEANED")
        }
        assertEquals(listOf(existing), temp.root.listFiles()!!.toList())
        assertEquals("keep", existing.readText())
    }

    private fun McpTestWorkspace.assertState(expected: String) {
        val result = receipt()
        assertEquals(result.toString(), expected, result.get("state").asString)
        assertEquals(directory.absoluteFile, File(result.get("directory").asString).absoluteFile)
    }

    private fun McpTestWorkspace.awaitState(expected: String) {
        assertTrue("Cleanup did not finish", await(10, TimeUnit.SECONDS))
        assertState(expected)
    }

    private fun McpTestWorkspace.write(path: String, data: String): File {
        assertTrue(directory.toPath().startsWith(temp.root.toPath()))
        return File(directory, path).apply {
            parentFile!!.mkdirs()
            writeText(data)
        }
    }

    @Test fun concurrentRunsWithIdenticalPathsAreIsolatedFromEachOtherAndExistingFiles() {
        val original = temp.newFile("result.txt").apply { writeText("original") }
        val first = createWorkspace()
        val second = createWorkspace()
        assertNotEquals(first.directory, second.directory)
        first.assertState("ACTIVE")
        first.write("result.txt", "one")
        first.write("evidence/nested/output.log", "success")
        val other = second.write("result.txt", "two")
        assertFalse(first.await(0, TimeUnit.MILLISECONDS))
        first.finish(failed = false)
        first.awaitState("CLEANED")
        assertFalse(first.directory.exists())
        second.assertState("ACTIVE")
        assertEquals("two", other.readText())
        assertEquals("original", original.readText())
        second.finish(failed = false)
        second.awaitState("CLEANED")
        assertFalse(second.directory.exists())
        assertEquals("original", original.readText())
    }

    @Test fun failedRunWithoutEvidenceCleansScratchFiles() {
        val run = createWorkspace()
        run.write("nested/subdir/cache.bin", "scratch")
        run.finish(failed = true)
        run.awaitState("CLEANED")
        assertFalse(run.directory.exists())
    }

    @Test fun failureRetainsOnlyEvidenceAndDuplicateCompletionCannotEraseIt() {
        val run = createWorkspace()
        val log = run.write("evidence/logs/error.log", "diagnostics")
        val scratch = run.write("cache/scratch.txt", "scratch")
        run.finish(failed = true)
        run.finish(failed = false)
        run.awaitState("RETAINED")
        assertFalse(scratch.exists())
        assertFalse(scratch.parentFile!!.exists())
        assertEquals("diagnostics", log.readText())
    }

    @Test fun unconfirmedTerminationDoesNotDeletePotentiallyLiveFiles() {
        val run = createWorkspace()
        val active = run.write("in-progress.txt", "writing")
        run.finish(failed = true, confirmed = false)
        run.awaitState("RETAINED")
        assertEquals("writing", active.readText())
    }

    @Test fun replacedRunDirectoryIsNotOwnedEvenAtTheSamePath() {
        val run = createWorkspace()
        run.write("result.txt", "first")
        val moved = File(run.directory.parentFile, "moved")
        assertTrue(run.directory.renameTo(moved))
        assertTrue(run.directory.mkdir())
        val replacement = run.write("result.txt", "replacement")
        run.finish(failed = false)
        run.awaitState("RETAINED")
        assertEquals("first", File(moved, "result.txt").readText())
        assertEquals("replacement", replacement.readText())
    }
}
