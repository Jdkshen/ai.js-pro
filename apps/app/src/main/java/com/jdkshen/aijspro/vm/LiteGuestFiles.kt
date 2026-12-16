package com.jdkshen.aijspro.vm

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A single guest instance and boot session, never rebound after a picker or MCP round-trip. */
class LiteGuestFiles(private val context: Context, private val target: AndroidGuestVm.Target) {
    companion object {
        const val ROOT = "/sdcard/Download/AIjsPro"
        const val MAX_BYTES = 512L * 1024 * 1024
        const val MAX_OFFSET = 20_000
        const val MAX_LIMIT = 200

        internal fun leaf(name: String): String {
            require(name.isNotBlank() && name.trim() == name && !name.startsWith('.') &&
                name.toByteArray(Charsets.UTF_8).size <= 180 && name.none {
                    it.isISOControl() || it in "/:\\*?\"<>|" || it in '\u202a'..'\u202e' ||
                        it in '\u2066'..'\u2069' || it == '\u200e' || it == '\u200f' || it == '\u061c'
                }) { "只能使用有效的单个文件名，最多 180 个 UTF-8 字节" }
            return name
        }

        internal fun requireActive(status: JSONObject, target: AndroidGuestVm.Target, storage: Boolean) {
            AndroidGuestVm.Target.from(status, target.instanceId, target.sessionId)
            check(status.opt("state") == "RUNNING" && status.opt("bootCompleted") == true) {
                "需要已完成启动的活动客体"
            }
            check(!storage || status.opt("storageReady") != false) { "客体共享存储尚未就绪" }
        }

        private fun count(row: JSONObject, key: String, max: Long): Long {
            val raw = row.opt(key)
            if (raw !is Int && raw !is Long) throw IOException("运行组件未返回有效的 $key")
            return (raw as Number).toLong().also {
                if (it !in 0..max) throw IOException("运行组件返回的 $key 超出范围")
            }
        }

        internal fun copyExact(input: InputStream, output: OutputStream, bytes: Long) {
            require(bytes in 0..MAX_BYTES) { "单文件上限为 512 MiB" }
            val buf = ByteArray(64 * 1024)
            var remaining = bytes
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n <= 0) throw IOException("客体文件不完整，传输已中断")
                output.write(buf, 0, n)
                remaining -= n
            }
            if (input.read() != -1) throw IOException("客体文件大小发生变化，请重新传输")
        }
    }

    @Suppress("DEPRECATION")
    private fun request(action: String, args: JSONObject, input: ParcelFileDescriptor? = null,
                        read: (JSONObject, ParcelFileDescriptor?) -> Map<String, Any?>): Map<String, Any?> {
        val storage = action != "install_apk"
        requireActive(AndroidGuestVm.reply(AndroidGuestVm.call(context, "status")), target, storage)
        val extra = input?.let { Bundle().apply { putParcelable("fd", it) } }
        val response = AndroidGuestVm.call(context, action, args, extra)
        return response.getParcelable<ParcelFileDescriptor>("fd").use { fd ->
            requireActive(AndroidGuestVm.reply(response), target, storage)
            val raw = response.getString("result") ?: throw IOException("运行组件未确认客体操作")
            val result = try { JSONObject(raw) } catch (e: Exception) { throw IOException("无法解析客体操作结果", e) }
            read(result, fd) + mapOf("instanceId" to target.instanceId, "sessionId" to target.sessionId)
        }
    }

    fun list(offset: Int, limit: Int): Map<String, Any?> {
        require(offset in 0..MAX_OFFSET && limit in 1..MAX_LIMIT) { "文件分页参数超出范围" }
        return request("files", target.args().put("offset", offset).put("limit", limit)) { result, _ ->
            val files = result.optJSONArray("files") ?: throw IOException("未收到客体文件列表")
            val total = count(result, "total", MAX_OFFSET.toLong()).toInt()
            if (result.optInt("offset", -1) != offset || files.length() != minOf(limit, (total - offset).coerceAtLeast(0)))
                throw IOException("客体文件列表分页不完整")
            val entries = List(files.length()) { index ->
                val item = files.getJSONObject(index)
                mapOf("name" to leaf(item.getString("fileName")), "directory" to false,
                    "size" to count(item, "bytes", Long.MAX_VALUE), "modifiedAt" to item.optLong("modifiedAt"))
            }
            mapOf("root" to ROOT, "entries" to entries, "offset" to offset, "total" to total,
                "nextOffset" to (offset + entries.size).takeIf { it < total })
        }
    }

    fun send(name: String, fd: ParcelFileDescriptor, install: Boolean): Map<String, Any?> {
        val size = fd.statSize
        require(size <= MAX_BYTES) { "单文件上限为 512 MiB" }
        require(!install || (name.endsWith(".apk", true) && size != 0L)) { "请选择有效的单个 APK" }
        val args = target.args().put("fileName", leaf(name))
        return request(if (install) "install_apk" else "push", args, fd) { result, _ ->
            if (install) {
                if (result.opt("installed") != true || (result.opt("packageName") as? String).isNullOrBlank())
                    throw IOException("客体未确认安装成功，请先核对应用列表")
                AndroidGuestVm.fields(result) + ("launchVerified" to false)
            } else {
                val bytes = count(result, "bytes", MAX_BYTES)
                if (result.opt("fileName") != name || size >= 0L && bytes != size)
                    throw IOException("客体写入结果与所选文件不符")
                mapOf("name" to name, "bytes" to bytes, "root" to ROOT)
            }
        }
    }

    fun pull(name: String, output: OutputStream): Map<String, Any?> =
        request("pull", target.args().put("fileName", leaf(name))) { result, fd ->
            val bytes = count(result, "bytes", MAX_BYTES)
            if (result.opt("fileName") != name || fd == null) throw IOException("客体未返回指定文件")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { copyExact(it, output, bytes) }
            mapOf("name" to name, "bytes" to bytes, "root" to ROOT)
        }
}
