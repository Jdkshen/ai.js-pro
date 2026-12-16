package com.jdkshen.aijspro.vm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream

/** Owns one user-mediated file selection. Retain the original guest session across the picker. */
class GuestDocument(context: Context, args: JSONObject) {
    private val app = context.applicationContext
    private val action = args.getString("action")
    private val backend = args.getString("backend")
    private val directory = args.optString("directory", "")
    private val name = args.optString("name", "")
    init {
        require(action in setOf("install", "push", "pull") && backend in setOf("internal", "vmos")) {
            "不支持的虚拟机文件操作"
        }
    }
    // Constructed on the UI thread. Capture the requested identity here and check it
    // against the live provider on the document worker after the picker returns.
    private val lite = if (backend == "internal") {
        require(!args.has("directory")) { "轻量客体只支持共享目录内的单个文件" }
        if (action == "pull") LiteGuestFiles.leaf(name)
        LiteGuestFiles(app, AndroidGuestVm.Target(args.opt("instanceId") as? String ?: "",
            args.opt("sessionId") as? String ?: ""))
    } else null
    private val transfer = if (backend == "vmos") GuestTransfer(app, backend) else null

    fun intent(): Intent {
        val creating = action == "pull"
        val picker = Intent(if (creating) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
        picker.addCategory(Intent.CATEGORY_OPENABLE)
        picker.type = "*/*"
        picker.addFlags(if (creating) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (creating) {
            val title = documentTitle(action, name)
            picker.putExtra(Intent.EXTRA_TITLE, title)
        }
        return picker
    }

    fun complete(uri: Uri): JSONObject {
        require(uri.scheme == "content") { "请使用系统文件选择器" }
        if (action == "pull") {
            return JSONObject(write(app, uri) {
                lite?.pull(name, it) ?: checkNotNull(transfer).pull(directory, name, it)
            })
        }
        val resolver = app.contentResolver
        var display = ""
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                val ni = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = it.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) display = it.getString(ni).orEmpty()
                if (si >= 0 && !it.isNull(si)) size = it.getLong(si)
            }
        }
        if (action == "install") require(display.endsWith(".apk", true)) { "请选择单个 .apk 安装包" }
        if (lite != null) {
            require(size <= LiteGuestFiles.MAX_BYTES) { "单文件上限为 512 MiB" }
            val fd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("无法读取所选文件")
            return JSONObject(fd.use { lite.send(display, it, action == "install") })
        }
        val session = checkNotNull(transfer)
        val stream = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        return JSONObject(stream.use {
            if (action == "install") session.install(it, size) else session.push(directory, display, it, size)
        })
    }

    companion object {
        // The requested operation is distinct from the Android Intent.action.
        internal fun documentTitle(operation: String, name: String): String {
            require(operation == "pull" && name.isNotBlank() &&
                name.none { it == '/' || it == '\\' || it.isISOControl() }) { "请选择有效文件" }
            return name
        }

        // Only ACTION_CREATE_DOCUMENT grants reach this method. Never delete a caller-provided URI.
        internal fun <T> write(context: Context, uri: Uri, operation: (OutputStream) -> T): T {
            val fd = context.contentResolver.openFileDescriptor(uri, "w") ?: throw IOException("无法写入所选位置")
            fd.use {
                val stream = ParcelFileDescriptor.AutoCloseOutputStream(fd)
                try {
                    val result = operation(stream)
                    stream.flush()
                    stream.close()
                    return result
                } catch (ex: Exception) {
                    runCatching { fd.closeWithError("操作中断，文件不完整") }
                    throw IOException("写入失败，所选位置可能有不完整文件 · " + ex.message, ex)
                }
            }
        }
    }
}
