package com.jdkshen.aijspro.vm

import android.content.Context
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bind before opening the system file picker. A restarted guest or a different
 * VMOS+ selection cannot receive the queued operation. Call on a worker thread.
 * All streams remain owned by the caller.
 */
class GuestTransfer internal constructor(private val connection: Connection) {
    constructor(context: Context, backend: String) : this(bind(context.applicationContext, backend))

    internal interface Connection {
        fun <T> use(seconds: Long, task: (GuestAdb) -> T): T
    }

    // Use only the selected guest transport, never an Intent on the physical phone.
    fun openSettings(action: String): Map<String, Any> {
        val intent = when (action) {
            "cast_settings" -> "android.settings.CAST_SETTINGS"
            "display_settings" -> "android.settings.DISPLAY_SETTINGS"
            else -> throw IllegalArgumentException("未知的客体设置")
        }
        return connection.use(LIST_TIMEOUT) { adb ->
            val result = adb.shell("am start -W -a $intent")
            check(confirmedSettings(result)) { "客体未确认打开设置。请检查镜像支持情况和系统启动状态。" }
            mapOf("opened" to true, "intent" to intent)
        }
    }

    fun list(directory: String): Map<String, Any?> {
        val folder = Folder(directory)
        return connection.use(LIST_TIMEOUT) { adb ->
            val available = adb.shell(folder.check())
            val items = mutableListOf<Map<String, Any>>()
            var truncated = false
            // On an empty guest Download may not exist until the first upload.
            if (directory.isNotEmpty() || available.exitCode != MISSING_ROOT) {
                requireSuccess(available)
                adb.listFiles(folder.path) { name, isDirectory, size ->
                    if (!safeName(name) || TEMP_FILE.matches(name)) return@listFiles
                    if (items.size >= MAX_ENTRIES) {
                        truncated = true
                    } else {
                        items.add(mapOf("name" to name, "directory" to isDirectory, "size" to size))
                    }
                }
            }
            items.sortWith(compareBy({ it["directory"] != true }, { it["name"].toString().lowercase() }))
            mapOf("directory" to directory, "entries" to items, "truncated" to truncated)
        }
    }

    fun push(directory: String, name: String, input: InputStream, size: Long): Map<String, Any?> {
        val folder = Folder(directory)
        val target = leaf(name)
        val guard = folder.check(createRoot = true) +
            "[ ! -e $target ] && [ ! -L $target ] || exit $DUPLICATE; "
        val temp = "${folder.path}/.aijs-${UUID.randomUUID()}.part"
        return upload(input, size, FILE_LIMIT, temp, guard) { adb, bytes ->
            // Revalidate after a long copy. Some toybox versions report success
            // for a skipped mv -n, so also check that the temporary name is gone.
            requireSuccess(adb.shell(guard +
                "mv -n ${quote(temp)} $target && [ ! -e ${quote(temp)} ] && [ -f $target ] || exit $PUBLISH_FAILED"))
            mapOf("directory" to directory, "name" to name, "bytes" to bytes)
        }
    }

    fun pull(directory: String, name: String, output: OutputStream): Map<String, Any?> {
        val folder = Folder(directory)
        val target = leaf(name)
        return connection.use(COPY_TIMEOUT) { adb ->
            val result = adb.shell(folder.check() +
                "[ ! -L $target ] && [ -f $target ] || exit $MISSING_FILE; stat -c %s $target")
            requireSuccess(result)
            val size = result.stdout.trim().toLongOrNull()
            require(size != null && size in 0L..FILE_LIMIT) { "无法确认文件大小，或文件超过 2 GiB。" }
            val bytes = adb.receiveFile("${folder.path}/$name", output, size)
            mapOf("directory" to directory, "name" to name, "bytes" to bytes)
        }
    }

    fun install(input: InputStream, size: Long): Map<String, Any?> {
        require(size != 0L) { "不能安装空 APK。" }
        val temp = "/data/local/tmp/aijs-${UUID.randomUUID()}.apk"
        return upload(input, size, APK_LIMIT, temp, null) { adb, bytes ->
            require(bytes != 0L) { "不能安装空 APK。" }
            val response = adb.shell("pm install -r $temp")
            require(response.exitCode == 0 && !response.truncated &&
                response.stdout.lineSequence().any { it.trim() == "Success" }) {
                val detail = response.stderr.ifBlank { response.stdout }.trim().take(512)
                "客体 APK 安装未确认成功。${detail.ifEmpty { "退出码 ${response.exitCode}" }}"
            }
            mapOf("installed" to true, "bytes" to bytes)
        }
    }

    private fun upload(
        input: InputStream, size: Long, limit: Long, temp: String, guard: String?,
        publish: (GuestAdb, Long) -> Map<String, Any?>,
    ): Map<String, Any?> {
        require(size in -1L..limit) {
            if (limit == APK_LIMIT) "请选择不超过 512 MiB 的 APK。" else "请选择不超过 2 GiB 的文件。"
        }
        val path = quote(temp)
        return connection.use(COPY_TIMEOUT) { adb ->
            if (guard != null) requireSuccess(adb.shell(guard + "true"))
            var moved = false
            var cleanupFailed = false
            val result = try {
                val bytes = adb.sendFile(input, size, temp, limit)
                publish(adb, bytes).also { moved = guard != null }
            } finally {
                if (!moved) {
                    // A failed or timed out transfer must never reissue pm install.
                    // Keep the same instance identity even on the cleanup path.
                    cleanupFailed = runCatching {
                        connection.use(CLEANUP_TIMEOUT) { it.shell("rm -f $path").exitCode != 0 }
                    }.getOrDefault(true)
                }
            }
            if (cleanupFailed) result + ("cleanupWarning" to "安装已完成，未确认客体临时文件已清理。") else result
        }
    }

    private class Folder(directory: String) {
        val path = if (directory.isEmpty()) ROOT else "$ROOT/$directory"
        private val parts = if (directory.isEmpty()) emptyList() else directory.split('/')

        init {
            require(parts.size <= 16 && directory.toByteArray().size <= 512 && parts.all(::safeName)) {
                "请在客体 Download 内选择有效的相对目录。"
            }
        }

        fun check(createRoot: Boolean = false): String = buildString {
            if (createRoot) append("mkdir -p $ROOT || exit $BAD_FOLDER; ")
            else append("[ -e $ROOT ] || exit $MISSING_ROOT; ")
            append("[ ! -L $ROOT ] && cd $ROOT || exit $BAD_FOLDER; ")
            for (part in parts) {
                val dir = leaf(part)
                append("[ ! -L $dir ] && cd $dir || exit $BAD_FOLDER; ")
            }
            append("[ -r . ] && [ -x . ] || exit $BAD_FOLDER; ")
        }
    }

    internal companion object {
        fun confirmedSettings(result: GuestAdb.ShellResult) =
            result.exitCode == 0 && !result.truncated &&
                result.stdout.lineSequence().any { it.trim() == "Status: ok" } &&
                (result.stdout + "\n" + result.stderr).lineSequence().none {
                    it.trimStart().startsWith("Error", true) || it.contains("SecurityException")
                }

        const val ROOT = "/sdcard/Download"
        const val APK_LIMIT = 512L * 1024 * 1024
        const val FILE_LIMIT = 2L * 1024 * 1024 * 1024
        const val MAX_ENTRIES = 500
        const val LIST_TIMEOUT = 25L
        const val COPY_TIMEOUT = 300L
        const val CLEANUP_TIMEOUT = 8L
        const val MISSING_ROOT = 41
        const val BAD_FOLDER = 42
        const val MISSING_FILE = 43
        const val DUPLICATE = 44
        const val PUBLISH_FAILED = 45
        val TEMP_FILE = Regex("""\.aijs-[\da-f-]{36}\.part""")

        fun safeName(value: String) =
            value.isNotBlank() && value != "." && value != ".." &&
                value.none { it.isISOControl() || it == '/' || it == '\\' } &&
                value.toByteArray().let { it.size <= 255 && it.toString(Charsets.UTF_8) == value }

        fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

        fun leaf(name: String): String {
            require(safeName(name)) { "请选择有效文件名，不能包含子路径或控制字符。" }
            return quote("./$name")
        }

        fun requireSuccess(response: GuestAdb.ShellResult) {
            require(response.exitCode == 0 && !response.truncated) {
                when (response.exitCode) {
                    MISSING_ROOT, BAD_FOLDER -> "请检查客体 Download 目录和存储权限，不能访问符号链接。"
                    MISSING_FILE -> "客体文件不存在或不是普通文件。"
                    DUPLICATE -> "客体已有同名文件，请先改名。"
                    PUBLISH_FAILED -> "无法完成客体文件写入，请检查空间和同名文件。"
                    else -> "客体文件操作失败。${response.stderr.trim().take(512)}"
                }
            }
        }

        fun bind(context: Context, backend: String, connectionId: String? = null): Connection = when (backend) {
            "vmos" -> object : Connection {
                private val instance = VmosGuestVm.instance(connectionId)
                override fun <T> use(seconds: Long, task: (GuestAdb) -> T) =
                    VmosGuestVm.withAdb(context, instance, seconds, task)
            }
            "internal" -> throw IllegalArgumentException("轻量运行时尚不支持客体 ADB 文件操作。")
            else -> throw IllegalArgumentException("未知的虚拟机类型。")
        }
    }
}
