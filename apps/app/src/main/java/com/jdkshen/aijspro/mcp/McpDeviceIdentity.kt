package com.jdkshen.aijspro.mcp

import android.content.Context
import java.io.File
import java.util.UUID

/** Random install identity, excluded from backups. It is not a credential. */
object McpDeviceIdentity {
    @Volatile private var cache: String? = null
    @JvmStatic @Synchronized fun id(context: Context): String =
        cache ?: load(context.noBackupFilesDir).also { cache = it }

    @Synchronized internal fun load(root: File): String {
        root.mkdirs()
        return java.io.RandomAccessFile(File(root,"mcp-device.lock"),"rw").use { lock ->
            lock.channel.lock().use {
                val file = File(root,"mcp-device.id")
                if (file.exists()) UUID.fromString(file.readText()).toString()
                else UUID.randomUUID().toString().also { value ->
                    val pending = File(root,"mcp-device.tmp")
                    pending.writeText(value)
                    check(pending.renameTo(file)) { "保存设备标识失败" }
                }
            }
        }
    }
}
