package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.jdkshen.aijspro.vm.GuestCapabilities
import com.jdkshen.aijspro.vm.GuestHardware
import com.jdkshen.aijspro.vm.LiteGuestFiles
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

/** Public VM protocol. Unknown arguments must never silently retarget the command. */
internal object McpGuestControls {
    val required = GuestCapabilities.required
    val transfers = GuestCapabilities.transfers
    val identity = GuestCapabilities.identity
    val scoped = GuestCapabilities.scoped
    val connectionScoped = GuestCapabilities.connectionScoped
    val readOnly = GuestCapabilities.readOnly
    val internalOnly = GuestCapabilities.internalOnly
    val vmosOnly = GuestCapabilities.vmosOnly
    val actions = GuestCapabilities.actions
    val keys = GuestCapabilities.keys
    fun capabilities(backend: String): Map<String, Any> = GuestCapabilities.capabilities(backend)

    fun validate(args: JsonObject, action: String, backend: String) {
        if (backend !in listOf("internal", "vmos")) throw McpToolArgException("未知的客体类型")
        if (action !in actions) throw McpToolArgException("未知的 android_vm 操作。")
        if (action !in GuestCapabilities.supported(backend)) {
            if (action in internalOnly) throw McpToolArgException("$action 仅支持内置虚拟机。请在 VMOS+ 管理实例。")
            throw McpToolArgException("$action 需要 VMOS+ 客体 ADB，轻量运行时不支持该操作。")
        }
        val needed = GuestCapabilities.needed(action, backend)
        val allowed = needed + GuestCapabilities.allowedOptions(action, backend) + listOf("backend", "action")
        args.keySet().firstOrNull { it !in allowed }?.let { throw McpToolArgException("$action 不支持 $it") }
        needed.firstOrNull { !args.has(it) }?.let { throw McpToolArgException("$action 缺少 $it") }
        if (args.has("show") && args.get("show").let { !it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean })
            throw McpToolArgException("show 需要布尔值")
        for (field in listOf("name", "path", "directory", "graphics", "localeMode", "resolution", "instanceId", "sessionId", "connectionId", "key", "command")) {
            val v = args.get(field) ?: continue
            if (!v.isJsonPrimitive || !v.asJsonPrimitive.isString || (field != "directory" && v.asString.isBlank()))
                throw McpToolArgException("$field 需要有效字符串")
        }
        if (action == "create" || action == "rename") {
            val title = args.get("name").asString.trim()
            if (title.length !in 1..40 || title.any { it.isISOControl() }) throw McpToolArgException("实例名称需要 1～40 个字符")
        }
        if (args.has("key") && args.get("key").asString !in keys) throw McpToolArgException("客体按键无效")
        if (args.has("localeMode") && args.get("localeMode").asString !in GuestHardware.initialLocales)
            throw McpToolArgException("localeMode 需要 phone、zh-CN 或 image")
        if (args.has("graphics") && args.get("graphics").asString !in GuestHardware.graphicsOptions)
            throw McpToolArgException("graphics 需要 auto、software 或 gfxstream")
        if (args.has("resolution") && args.get("resolution").asString !in GuestHardware.resolutions)
            throw McpToolArgException("resolution 需要 ${GuestHardware.resolutions.joinToString()}")
        if (args.has("memoryMiB") && integer(args, "memoryMiB", 0, 1..4096) !in GuestHardware.memoryOptions)
            throw McpToolArgException("memoryMiB 需要 2048、3072 或 4096")
        if (backend == "internal" && action in transfers && args.has("name")) {
            try { LiteGuestFiles.leaf(args.get("name").asString) }
            catch (e: IllegalArgumentException) { throw McpToolArgException(e.message ?: "客体文件名无效") }
        }
        integer(args, "offset", 0, 0..(if (backend == "internal") LiteGuestFiles.MAX_OFFSET else 499))
        integer(args, "limit", 32, 1..(if (backend == "internal") LiteGuestFiles.MAX_LIMIT else 100))
    }

    fun integer(args: JsonObject, name: String, fallback: Int, range: IntRange): Int {
        val v = args.get(name) ?: return fallback
        if (v.isJsonPrimitive && v.asJsonPrimitive.isNumber) v.asString.toIntOrNull()?.takeIf { it in range }?.let { return it }
        throw McpToolArgException("$name 需要 ${range.first} 到 ${range.last} 之间的整数")
    }

    /** Use a sibling temporary file. Never expose or overwrite the destination on a failed pull. */
    fun <T> receive(target: File, read: (OutputStream) -> T): T = ToolkitIo.withFileLocks(listOf(target)) {
        val parent = target.parentFile
        if (parent == null || !parent.isDirectory) throw IOException("请先创建保存目录")
        if (target.exists()) throw IOException("目标文件已存在，请换一个保存名称")
        val tmp = File.createTempFile(".vm-pull-", ".part", parent)
        try {
            val result = tmp.outputStream().buffered().use(read)
            Files.move(tmp.toPath(), target.toPath())
            result
        } finally {
            tmp.delete()
        }
    }
}

