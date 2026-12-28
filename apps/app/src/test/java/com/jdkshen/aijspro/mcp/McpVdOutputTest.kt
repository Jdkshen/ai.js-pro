package com.jdkshen.aijspro.mcp

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpVdOutputTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("scripts").canonicalFile }
    private val store by lazy { temp.newFolder("state") }
    private val output by lazy { McpVdOutput(root, store, retain = 2) }

    @Test fun nestedPathsUseSelectedProjectAndExplicitProjectIsNotDoubled() {
        val project = ToolkitOutputOrganizers.forStore(store, root).ensureProject("测试项目")
        val target = output.target("子目录/photo 1.jpg")
        assertEquals(File(project, "子目录/photo 1.jpg"), target.file)
        assertTrue(target.file.parentFile!!.isDirectory)
        assertEquals(target, output.target("测试项目/子目录/photo 1.jpg"))
        assertEquals(target, output.target(target.file.absolutePath))
        assertThrows(IOException::class.java) { output.afterSave(target, 1L) }
        target.file.writeText("a")
        assertThrows(IOException::class.java) { output.afterSave(target, 2L) }
        output.afterSave(target, 1L)
        assertThrows(IOException::class.java) { output.target("子目录/photo 1.jpg/missing.jpg") }
    }

    @Test fun rejectsTraversalAndOnlyAcceptsDownloadsWhenGranted() {
        val allowed = temp.newFolder("Download", "AIjsPro").canonicalFile
        val target = File(allowed, "nested/x.jpg")
        val withDownloads = McpVdOutput(root, store, downloads = allowed)
        for (name in listOf("../x.jpg", "a\\..\\x.jpg", "content://source/x", "x/", "a\n.jpg")) {
            assertThrows(IllegalArgumentException::class.java) { output.target(name) }
        }
        assertThrows(SecurityException::class.java) { output.target(target.path) }
        assertThrows(SecurityException::class.java) { withDownloads.target(File(allowed.parentFile,"AIjsPro2/x.jpg").path) }
        val granted = withDownloads.target(target.path)
        target.writeText("jpg")
        withDownloads.afterSave(granted, 3)
    }

    @Test fun cannotWriteOutsideProjectThroughAnExistingLink() {
        val project = ToolkitOutputOrganizers.forStore(store, root).ensureProject(null)
        val other = temp.newFolder("other")
        val link = File(project, "alias")
        try { Files.createSymbolicLink(link.toPath(), other.toPath()) }
        catch (e: IOException) { Assume.assumeNoException(e) }
        try { assertThrows(SecurityException::class.java) { output.target("alias/x.jpg") } }
        finally { Files.deleteIfExists(link.toPath()) }
    }

    @Test fun automaticRetentionPreservesUserFilesAndArchivesOnlyLegacyJpegs() {
        val legacy = File(root, "_vd_1701234567890.jpg").apply { writeBytes(byteArrayOf(-1, -40, -1, -39)) }
        val untouched = File(root, "_vd_1701234567891.jpg").apply { writeText("not jpeg") }
        val manual = output.target("_vd/my frame.jpg").file.apply { writeText("mine") }
        val shots = (1..3).map { n ->
            val target = output.target("")
            target.file.writeText("x")
            target.file.setLastModified(1700000000000L + n * 10000L)
            output.afterSave(target, 1)
            target.file
        }
        assertFalse(shots.first().exists())
        assertTrue(shots.drop(1).all { it.isFile })
        assertEquals("mine", manual.readText())
        assertTrue(untouched.exists())
        assertFalse(legacy.exists())
        assertTrue(File(shots.last().parentFile, "legacy/" + legacy.name).isFile)
    }

    @Test fun resolveOnlyExpectedPackageAndDescribeActualProfile() {
        assertNull(McpVdTool.pickResolvedComponent("/system/bin/sh: failed\npkg2/.Main", "pkg"))
        assertEquals("pkg/.Main", McpVdTool.pickResolvedComponent("match=ok\npkg/.Main\n", "pkg"))
        assertFalse(McpVdTool.userNote(0, true).contains("user 0 与 user 0"))
        assertTrue(McpVdTool.userNote(999, false).contains("999"))
    }
}
