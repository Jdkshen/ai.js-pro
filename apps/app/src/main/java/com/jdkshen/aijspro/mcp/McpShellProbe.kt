package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Selected-backend PATH observation. Does not install tools or execute discovered commands. */
internal object McpShellProbe {
    internal val commands = listOf("node", "python3", "grep", "cat", "zip", "jar", "7z", "tar",
        "sed", "awk", "logcat", "ps", "pidof", "java", "javac", "d8")

    internal fun command(): String = commands.joinToString("\n") { name ->
        "p=\$(command -v '$name' 2>/dev/null || :); " +
            "if [ -n \"\$p\" ] && { [ -x \"\$p\" ] || [ \"\$p\" = '$name' ]; }; " +
            "then printf 'aijs-shell-v1\\t$name\\t%s\\n' \"\$p\"; " +
            "else printf 'aijs-shell-v1\\t$name\\t\\n'; fi"
    }

    fun inspect(launcher: (String, File, Map<String, String>) -> McpTerminalJobs.RunningCommand,
                directory: File, backend: String, embeddedNodeAvailable: Boolean?): JsonObject {
        val started = System.currentTimeMillis()
        return try {
            val running = launcher(command(), directory, mapOf(McpTerminalJobs.INTERNAL_BACKEND_ENV to backend))
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (runCatching { running.process.exitValue(); true }.getOrDefault(false).not()) {
                    check(System.nanoTime() < deadline) { "PATH 探测超时" }
                    Thread.sleep(10)
                }
                check(running.process.exitValue() == 0) { "PATH 探测未正常完成" }
                val output = running.process.inputStream.bufferedReader().use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(2048)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        check(result.length + count <= 65536) { "PATH 探测输出超过预算" }
                        result.append(buffer, 0, count)
                    }
                    result.toString()
                }
                fromOutput(output, backend, started, directory.path, embeddedNodeAvailable)
            } finally { running.terminate() }
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            fromOutput(null, backend, started, directory.path, embeddedNodeAvailable).apply {
                addProperty("queryError", error.message ?: error.javaClass.simpleName)
            }
        }
    }

    internal fun fromOutput(output: String?, backend: String, checkedAt: Long,
                            projectRoot: String, embeddedNodeAvailable: Boolean?): JsonObject {
        val found = linkedMapOf<String, String>()
        output?.lineSequence()?.forEach { line ->
            val fields = line.split('\t', limit = 3)
            if (fields.size == 3 && fields[0] == "aijs-shell-v1" && fields[1] in commands) {
                found[fields[1]] = fields[2]
            }
        }
        return ToolkitIo.json(
            "backend" to backend,
            "checkedAt" to checkedAt,
            "source" to "selected-backend-command-v-and-executable-presence",
            "projectRoot" to projectRoot,
            "commands" to JsonObject().apply {
                commands.forEach { name -> add(name, ToolkitIo.json(
                    "available" to found[name]?.isNotEmpty(),
                    "path" to found[name]?.takeIf { it.isNotEmpty() },
                    "status" to when {
                        name !in found -> "unknown"
                        found[name].isNullOrEmpty() -> "not_on_path"
                        else -> "located_not_executed"
                    },
                    "verified" to false,
                    "source" to "command-v-and-executable-presence"
                )) }
            },
            "embeddedEngines" to ToolkitIo.json("nodejs" to ToolkitIo.json(
                "available" to embeddedNodeAvailable,
                "source" to "bundled-node-runtime-metadata",
                "executionVerified" to false,
                "scope" to "application-engine-not-shell-cli"
            )),
            "note" to "仅定位所选后端 PATH 中的命令并检查可执行位；不执行编译器、不验证动态链接及版本。" +
                "命令选项差异仍需实际验证，历史 busybox 限制不能代表当前系统。不会提取或安装 Node CLI。"
        )
    }
}
