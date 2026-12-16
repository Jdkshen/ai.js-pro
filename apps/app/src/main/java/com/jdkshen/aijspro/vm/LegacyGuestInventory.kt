package com.jdkshen.aijspro.vm

import java.io.File
import java.nio.file.Files

/** Read-only inventory. Never pass old disk paths or descriptors to the Lite runtime. */
internal object LegacyGuestInventory {
    private val idPattern = Regex("image[0-9a-f]{1,80}")
    private val disks = listOf("efi_vars.fd", "vda.qcow2", "vdb.qcow2")

    private fun plainFile(file: File) = !Files.isSymbolicLink(file.toPath()) && file.isFile

    fun count(root: File): Int {
        if (Files.isSymbolicLink(root.toPath()) || !root.isDirectory) return 0
        val marker = File(root, "image")
        val selected = if (plainFile(marker) && marker.length() in 1..100)
            runCatching { marker.readText().trim() }.getOrNull() else null
        return root.listFiles().orEmpty().count { dir ->
            idPattern.matches(dir.name) && !Files.isSymbolicLink(dir.toPath()) && dir.isDirectory &&
                (dir.name == selected || plainFile(File(dir, "instance.name"))) &&
                disks.all { plainFile(File(dir, it)) }
        }
    }
}
