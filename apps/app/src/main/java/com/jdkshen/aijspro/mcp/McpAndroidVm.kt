package com.jdkshen.aijspro.mcp

import android.content.Context
import android.os.ParcelFileDescriptor
import com.jdkshen.aijspro.vm.LiteGuestFiles
import android.util.Base64
import com.jdkshen.aijspro.vm.GuestBackend
import com.jdkshen.aijspro.vm.GuestAdb
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

internal class McpAndroidVm(private val context: Context, private val operationRoot: File) {

    private fun backend(arguments: JsonObject, action: String): GuestBackend {
        val id = if (arguments.has("backend")) string(arguments, "backend") else "internal"
        McpGuestControls.validate(arguments, action, id)
        return when (id) {
            "internal" -> GuestBackend.Internal(context, arguments.get("instanceId")?.asString,
                arguments.get("sessionId")?.asString)
            "vmos" -> GuestBackend.Vmos(context, arguments.get("connectionId")?.asString)
            else -> throw McpToolArgException("backend 必须是 internal 或 vmos。")
        }
    }

    fun action(arguments: JsonObject, action: String): JsonObject {
        val backend = backend(arguments, action)
        if (backend is GuestBackend.Internal) {
            if (action in McpGuestControls.transfers) {
                return try { liteTransfer(arguments, action, backend) } catch (e: IllegalArgumentException) {
                    throw McpToolArgException(e.message ?: "文件参数无效")
                }
            }
            when (action) {
                "install_runtime", "download_rom" -> return state(backend, backend.download(action))
                "create", "select", "rename" -> return state(backend, backend.profile(action,
                    arguments.get("instanceId")?.asString.orEmpty(), arguments.get("name")?.asString.orEmpty(),
                    arguments.get("localeMode")?.asString))
                "start" -> return state(backend, backend.start(arguments.get("memoryMiB")?.asInt,
                    arguments.get("resolution")?.asString, arguments.get("graphics")?.asString))
                "stop", "pause", "resume" -> return state(backend, backend.session(action))
            }
        }
        if (backend is GuestBackend.Vmos) {
            when (action) {
                "files", "push", "pull" -> return transfer(arguments, action, backend)
                "cast_settings", "display_settings" -> return success("backend" to backend.id,
                    *backend.files().openSettings(action).toList().toTypedArray())
                "shell" -> {
                    val command = string(arguments, "command")
                    if (command.length > 8192 || '\u0000' in command) throw McpToolArgException("客体命令过长或包含空字符。")
                    return backend.connection().use(DEFAULT_TIMEOUT) { adb ->
                        shellResult(adb.shell(command), "backend" to backend.id)
                    }
                }
                "install_apk" -> return install(string(arguments, "path"), backend)
            }
        }
        return when (action) {
            "status" -> state(backend, backend.status())
            "capabilities" -> success("backend" to backend.id, *backend.capabilities().toList().toTypedArray())
            "diagnose" -> success("backend" to backend.id, "diagnostics" to
                if (backend is GuestBackend.Internal) diagnosticSummary(backend.diagnose()) else backend.diagnose())
            "float" -> {
                backend.floating(arguments.get("show").asBoolean)
                state(backend, backend.status())
            }
            "tap" -> {
                val x = coordinate(arguments, "x")
                val y = coordinate(arguments, "y")
                try {
                    backend.tap(x, y)
                } catch (failure: IllegalArgumentException) {
                    throw McpToolArgException(failure.message ?: "虚拟机坐标无效。")
                }
                success("backend" to backend.id, "tapped" to true)
            }
            "swipe" -> {
                sendSwipe(arguments, backend.id) { x, y, endX, endY ->
                    backend.swipe(x, y, endX, endY)
                }
                success("backend" to backend.id, "sent" to true)
            }
            "key" -> {
                val key = string(arguments, "key")
                backend.key(key)
                success("backend" to backend.id, "sent" to true)
            }
            else -> throw McpToolArgException("未知的 android_vm 操作。")
        }
    }

    fun screenshot(arguments: JsonObject): JsonObject {
        val backend = backend(arguments, "screenshot")
        val target = (backend as? GuestBackend.Internal)?.target
        val png = backend.screen()
        McpScreenshotOutput.checkSize(png.size.toLong())
        if (png.size < 24) throw IOException("虚拟机没有返回完整的屏幕截图。")
        val dimensions = ByteBuffer.wrap(png, 16, 8)
        val metadata = ToolkitIo.json("target" to "android_vm", "backend" to backend.id,
            "width" to dimensions.int, "height" to dimensions.int)
        if (target != null) {
            metadata.addProperty("instanceId", target.instanceId)
            metadata.addProperty("sessionId", target.sessionId)
        }
        return McpScreenshotOutput.response(
            McpScreenshotOutput.Plan("image", image = true, dataUri = false), metadata,
            null,
            "image/png",
            Base64.encodeToString(png, Base64.NO_WRAP),
        )
    }

    private fun install(path: String, backend: GuestBackend.Vmos): JsonObject {
        val apk = try {
            ToolkitIo.resolve(operationRoot, path)
        } catch (failure: IllegalArgumentException) {
            throw McpToolArgException(failure.message ?: "APK 路径无效。")
        }
        val size = apk.length()
        if (!apk.isFile || !apk.extension.equals("apk", ignoreCase = true) || size !in 1..ToolkitIo.MAX_APK) {
            throw McpToolArgException("请选择操作目录内的 APK 文件（不超过 512 MiB）。")
        }
        val guestPath = "/data/local/tmp/aijs-vm-${ToolkitIo.fresh()}.apk"
        val session = backend.connection()
        return session.use(INSTALL_TIMEOUT) { adb ->
            try {
                apk.inputStream().buffered().use { adb.push(it, size, guestPath) }
                val result = adb.shell("pm install -r $guestPath")
                shellResult(result, "backend" to backend.id, "installed" to (result.exitCode == 0 && !result.truncated && result.stdout.lineSequence().any { it.trim() == "Success" }))
            } finally {
                // Use a fresh deadline and retain the original guest selection during cleanup.
                runCatching { session.use(CLEANUP_TIMEOUT) { it.shell("rm -f $guestPath") } }
            }
        }
    }

    private fun liteTransfer(args: JsonObject, op: String, backend: GuestBackend.Internal): JsonObject {
        val session = backend.files()
        val data = if (op == "files") {
            session.list(args.get("offset")?.asInt ?: 0, args.get("limit")?.asInt ?: 32)
        } else {
            val file = ToolkitIo.resolve(operationRoot, string(args, "path"))
            require(file != operationRoot.canonicalFile) { "请指定操作目录内的文件" }
            val result = if (op == "pull") {
                McpGuestControls.receive(file) { session.pull(string(args, "name"), it) }
            } else {
                require(file.isFile && file.length() <= LiteGuestFiles.MAX_BYTES) { "请选择 512 MiB 以内的普通文件" }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    session.send(args.get("name")?.asString ?: file.name, it, op == "install_apk")
                }
            }
            result + ("path" to file.relativeTo(operationRoot.canonicalFile).invariantSeparatorsPath)
        }
        return success("backend" to backend.id, *data.toList().toTypedArray())
    }

    private fun transfer(args: JsonObject, op: String, backend: GuestBackend.Vmos): JsonObject {
        val directory = args.get("directory")?.asString.orEmpty()
        val session = backend.files()
        val data = if (op == "files") {
            val listing = session.list(directory)
            val entries = listing.getValue("entries") as List<*>
            val offset = args.get("offset")?.asInt ?: 0
            val limit = args.get("limit")?.asInt ?: 32
            val page = entries.drop(offset).take(limit)
            listing + mapOf("offset" to offset, "entries" to page, "listed" to entries.size,
                "nextOffset" to (offset + page.size).takeIf { it < entries.size })
        } else {
            val file = ToolkitIo.resolve(operationRoot, string(args, "path"))
            require(file != operationRoot.canonicalFile) { "请指定操作目录内的文件" }
            val result = if (op == "push") {
                require(file.isFile) { "选中的手机文件不存在" }
                file.inputStream().buffered().use {
                    session.push(directory, args.get("name")?.asString ?: file.name, it, file.length())
                }
            } else {
                val name = string(args, "name")
                McpGuestControls.receive(file) { session.pull(directory, name, it) }
            }
            result + ("path" to file.relativeTo(operationRoot.canonicalFile).invariantSeparatorsPath)
        }
        return success("backend" to backend.id, *data.toList().toTypedArray())
    }

    private fun state(backend: GuestBackend, state: Map<String, Any?>): JsonObject =
        success(*backend.describe(state).toList().toTypedArray())

    private fun shellResult(result: GuestAdb.ShellResult, vararg details: Pair<String, Any?>): JsonObject =
        success("exitCode" to result.exitCode, "stdout" to result.stdout, "stderr" to result.stderr,
            "truncated" to result.truncated, *details)

    private fun success(vararg values: Pair<String, Any?>): JsonObject =
        ToolkitIo.ok(ToolkitIo.json("target" to "android_vm", *values))

    private fun string(arguments: JsonObject, name: String): String {
        val value = arguments.get(name)
        if (value?.isJsonPrimitive == true && value.asJsonPrimitive.isString && value.asString.isNotBlank()) {
            return value.asString
        }
        throw McpToolArgException("请提供 $name。")
    }

    companion object {
        private const val DEFAULT_TIMEOUT = 25L
        private const val INSTALL_TIMEOUT = 45L
        private const val CLEANUP_TIMEOUT = 5L

        internal fun diagnosticSummary(details: Map<String, Any?>): Map<String, Any?> {
            val log = details["log"] as? String ?: throw IOException("没有收到客体启动日志")
            val limit = 4096
            return details + mapOf("log" to log.takeLast(limit), "truncated" to (log.length > limit))
        }

        private fun coordinate(arguments: JsonObject, name: String): Int {
            val value = arguments.get(name)
            if (value?.isJsonPrimitive == true && value.asJsonPrimitive.isNumber) {
                value.asString.toIntOrNull()?.takeIf { it >= 0 }?.let { return it }
            }
            throw McpToolArgException("$name 必须是非负整数。")
        }

        internal fun sendSwipe(
            arguments: JsonObject,
            backend: String,
            send: (Int, Int, Int, Int) -> Unit,
        ) {
            if (backend !in listOf("internal", "vmos")) throw McpToolArgException("未知的客体类型")
            val x = coordinate(arguments, "x")
            val y = coordinate(arguments, "y")
            val endX = coordinate(arguments, "endX")
            val endY = coordinate(arguments, "endY")
            if (x == endX && y == endY) throw McpToolArgException("滑动起点和终点必须不同。点击请用 tap。")
            try {
                send(x, y, endX, endY)
            } catch (failure: IllegalArgumentException) {
                throw McpToolArgException(failure.message ?: "虚拟机滑动坐标无效。")
            }
        }
    }
}
