package com.jdkshen.aijspro.mcp

import java.io.File
import java.io.IOException
import java.util.UUID

/** Resolve in the app process. A shell-UID export must never decide what a relative path means. */
internal class McpVdOutput(root: File, store: File, private val retain: Int = 20, downloads: File? = null) {
    private val root = root.canonicalFile
    private val files = McpFileToolkit(this.root)
    private val downloadRoot = downloads?.absoluteFile
    private fun toolkit(path: File): McpFileToolkit {
        val base = downloadRoot ?: return files
        if (!path.startsWith(base) || path == base) return files
        require(base == base.canonicalFile) { "下载目录不能是链接" }
        return McpFileToolkit(base)
    }
    private val organizer = ToolkitOutputOrganizers.forStore(store, this.root)
    data class Target(val file: File, val automatic: Boolean)

    init { require(retain >= 1) }

    fun target(raw: String): Target {
        val automatic = raw.isBlank()
        val path = raw.replace('\\', '/')
        require(!path.contains('\u0000') && path.length <= 4096 && !path.contains('\n') && !path.contains('\r'))
        require(".." !in path.split('/') && !path.endsWith('/') && !path.contains("://")) { "路径不能上跳、以斜杠结尾或包含 URI" }
        val absolute = if (!automatic && File(path).isAbsolute) {
            val alias = "/sdcard/"
            if (path.startsWith(alias)) File(File("/sdcard").canonicalFile, path.removePrefix(alias)) else File(path)
        } else {
            val base = organizer.ensureProject(null)
            val relative = if (automatic) "_vd/vd_${System.currentTimeMillis()}_${UUID.randomUUID()}.jpg" else path
            // Explicit <project>/... stays relative to the operation root, not <project>/<project>/...
            if (relative.startsWith(base.name + "/")) File(root, relative) else File(base, relative)
        }
        val policy = toolkit(absolute)
        val verified = policy.resolveTransferPath(absolute.path)
        require(verified != root && !verified.isDirectory) { "截图需要文件路径" }
        val parent = verified.parentFile ?: throw IOException("无父目录")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("无法创建截图目录")
        require(policy.resolveTransferPath(verified.path) == verified)
        return Target(verified, automatic)
    }

    /** Count only our own generated names. Explicit paths and unrelated project files never expire. */
    fun afterSave(target: Target, bytes: Long) {
        val file = toolkit(target.file).resolveTransferPath(target.file.path)
        if (bytes <= 0 || !file.isFile || !file.canRead() || file.length() != bytes) throw IOException("截图落盘字节数不一致")
        if (!target.automatic) return
        val dir = file.parentFile ?: return
        // Old root screenshots have no ownership index. Archive their exact timestamp names
        // without overwriting or removing unrecognised files; keep them outside the retention set.
        val legacy = root.listFiles { f -> LEGACY.matches(f.name) }.orEmpty()
        for (item in legacy) {
            runCatching {
                if (files.resolveTransferPath(item.path) != item || !item.isFile) return@runCatching
                if (!item.inputStream().use { it.read() == 255 && it.read() == 216 }) return@runCatching
                val archive = files.resolveTransferPath(File(dir, "legacy/" + item.name).path)
                if (!archive.exists() && (archive.parentFile!!.isDirectory || archive.parentFile!!.mkdirs())) {
                    item.renameTo(archive)
                }
            }
        }
        val stale = dir.listFiles { f -> GENERATED.matches(f.name) && f != file }.orEmpty()
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .drop(retain - 1)
        for (old in stale) {
            runCatching { if (files.resolveTransferPath(old.path) == old && old.isFile) old.delete() }
        }
    }

    companion object {
        private val GENERATED = Regex("vd_[0-9]{13}_[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}[.]jpg")
        private val LEGACY = Regex("_vd_[0-9]{13}[.]jpg")
    }
}
