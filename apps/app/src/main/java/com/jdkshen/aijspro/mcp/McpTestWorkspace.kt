package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Only a fresh private cwd can issue a cleanup handle. No cleanup-by-path, client supplied
 * ownership flag, project scan or orphan sweep. This is not a sandbox for untrusted JS.
 */
internal class McpTestWorkspace private constructor(
    private val base: Entry,
    private val root: Entry
) {
    val directory: File = root.path.toFile()
    private val submitted = AtomicBoolean()
    private val done = CountDownLatch(1)
    @Volatile private var result = report("ACTIVE")

    fun receipt(): JsonObject = result.deepCopy()
    fun await(timeout: Long, unit: TimeUnit): Boolean = done.await(timeout, unit)

    // Only launch rejection or an engine terminal receipt can get here. In particular,
    // client disconnect, stop requests and wait timeouts do not transfer ownership.
    fun finish(failed: Boolean, confirmed: Boolean = true) {
        if (!submitted.compareAndSet(false, true)) return
        if (!confirmed) {
            result = report("RETAINED", "宿主未确认脚本退出，保留现场")
            done.countDown()
            return
        }
        result = report("PENDING")
        cleaner.execute {
            try {
                result = clean(failed)
            } catch (e: UnsafeEntry) {
                result = report("RETAINED", e.message)
            } catch (e: Exception) {
                result = report("FAILED", e.message ?: e.javaClass.simpleName)
            } finally {
                done.countDown()
            }
        }
    }

    private fun report(state: String, reason: String? = null) = JsonObject().apply {
        addProperty("state", state)
        addProperty("directory", directory.absolutePath)
        if (reason != null) addProperty("reason", reason.take(512))
    }

    private fun clean(failed: Boolean): JsonObject {
        base.verify()
        if (Files.notExists(root.path, NOFOLLOW_LINKS)) return report("CLEANED")
        root.verify()
        val evidence = root.path.resolve("evidence")
        var retainEvidence = false
        val removals = ArrayList<Entry>()
        var count = 0

        // Check the entire tree before the first deletion. Never descend through links,
        // special files or an unrecognised replacement, including at the root.
        fun collect(parent: Entry, depth: Int) {
            if (depth > 64) throw UnsafeEntry("测试目录层级过深")
            parent.verify()
            Files.newDirectoryStream(parent.path).use { entries ->
                for (path in entries) {
                    if (++count > 65536) throw UnsafeEntry("测试文件过多，未自动删除")
                    val child = inspect(path, parent)
                    if (failed && path == evidence && child.isDirectory) {
                        retainEvidence = true
                        continue
                    }
                    if (child.isDirectory) collect(child, depth + 1)
                    removals.add(child)
                }
            }
        }
        collect(root, 0)
        if (!retainEvidence) removals.add(root)
        for (entry in removals) {
            entry.verify()
            Files.delete(entry.path) // Never recursive. A newly populated directory fails closed.
        }
        if (retainEvidence) {
            root.verify()
            return report("RETAINED", "脚本失败，保留 evidence/").apply {
                addProperty("evidencePath", evidence.toString())
            }
        }
        check(Files.notExists(root.path, NOFOLLOW_LINKS)) { "无法确认测试目录已清理" }
        return report("CLEANED")
    }

    private class UnsafeEntry(message: String) : IllegalStateException(message)

    private class Entry(val path: Path, val parent: Entry?, val key: Any, val isDirectory: Boolean) {
        fun verify() {
            parent?.verify()
            val current = inspect(path, parent)
            if (key != current.key || isDirectory != current.isDirectory) {
                throw UnsafeEntry("目录或文件身份已改变，停止清理：$path")
            }
        }
    }

    companion object {
        const val HINT = "AI 自建临时测试默认用 run_test(source)，自动启用 testMode:true。只写相对路径，结束后查 testCleanup.state。运行项目或保留输出用 run_script。"
        const val RUN_HINT = "运行脚本，临时测试用 run_test 或 testMode:true。"
        const val TEST_HINT = "临时测试首选，自动启用 testMode:true 并清理。"
        private val cleaner = Executors.newSingleThreadExecutor { task ->
            Thread(task, "MCP-test-cleanup").apply { isDaemon = true }
        }

        private fun inspect(path: Path, parent: Entry?): Entry {
            val attrs = try {
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                throw UnsafeEntry("路径已改变，停止清理：$path")
            }
            if (attrs.isSymbolicLink || attrs.isOther || !(attrs.isDirectory || attrs.isRegularFile) ||
                (parent != null && path.parent != parent.path)) {
                throw UnsafeEntry("遇到链接或未知文件，停止清理：$path")
            }
            val key = attrs.fileKey() ?: throw UnsafeEntry("无法核对文件身份：$path")
            return Entry(path, parent, key, attrs.isDirectory)
        }

        fun create(privateBase: File): McpTestWorkspace {
            val base = inspect(privateBase.absoluteFile.toPath(), null)
            require(base.isDirectory) { "应用私有目录不可用" }
            // Node24Prelude looks up to five levels above the entry directory for project.json.
            require(generateSequence(privateBase.absoluteFile) { it.parentFile }.take(5)
                .none { Files.isRegularFile(File(it, "project.json").toPath(), NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(File(it, "project.json").toPath()) }) { "测试目录不能位于已有工程中" }
            val path = Files.createTempDirectory(base.path, "mcp-test-")
            return McpTestWorkspace(base, inspect(path, base))
        }
    }
}
