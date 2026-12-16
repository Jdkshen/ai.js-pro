package com.jdkshen.aijspro.mcp

import java.io.File
import java.io.IOException

/** Same-directory rename. Windows File.renameTo refuses to replace an existing file. */
internal object McpStagingFile {
    @android.annotation.SuppressLint("NewApi") // java.nio fallback is Windows JVM only.
    fun replace(temp: File, target: File) {
        if (temp.renameTo(target)) return
        if (File.separatorChar != '\\') throw IOException("无法替换文件 $target")
        java.nio.file.Files.move(temp.toPath(),target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}
