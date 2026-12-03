package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * Private copy-on-write workspaces. MCP clients edit only [work]. Applying to the real script
 * directory requires the phone-side write authorization and always keeps conflict checks/backups.
 */
class McpWorkspaceStore private constructor(
    private val root: File,
    private val scriptRoot: File,
    private val retentionDays: Int
) {
    constructor(context: Context, scriptRoot: File) : this(
        File(context.applicationContext.filesDir, "mcp/workspaces"),
        scriptRoot,
        McpSettings.historyDays(context.applicationContext)
    )

    data class Workspace(
        val id: String,
        val targetPath: String,
        val createdAt: Long,
        val updatedAt: Long,
        val state: String,
        val pendingApproval: Boolean,
        val changedFiles: Int
    )

    @Synchronized fun open(path: String, create: Boolean = false): Workspace {
        cleanup()
        val target = resolveScript(path)
        val entry = target.relativeTo(scriptRoot).invariantSeparatorsPath
        if (create && target.exists() && target.isDirectory) {
            throw IllegalArgumentException("目标已存在且是目录：$entry（用 workspace_mkdir 或在路径后写文件名）")
        }
        if (!target.exists() && !create) throw IllegalArgumentException("目标不存在：$entry（新建文本文件请传 create=true）")
        if (create) {
            if (path.isBlank()) throw IllegalArgumentException("新建文件路径不能为空")
            if (target.extension.lowercase() !in TEXT_EXTENSIONS) throw IllegalArgumentException("只能新建支持的文本文件：$entry")
            // 注意：不在这里建真实目录。目录与文件都在 apply 时一起落盘，
            // 否则“不 apply”会留下空目录半成品（·用户反馈 P1-1）。
        }
        // 同一目标已有未修改的工作区时复用（旧工作区会无限累积）；
        // 但快照必须仍与磁盘一致，否则重新抓一次快照（·用户反馈 P1-3：复用旧 ID 却拿着旧快照）。
        if (!create || target.exists()) {
            list().firstOrNull { it.targetPath == entry && it.state == STATE_OPEN && it.changedFiles == 0 }
                ?.let { candidate ->
                    val dir = File(root, candidate.id)
                    return if (snapshotMatches(dir, target)) candidate
                    else resnapshot(dir, target, entry, target.isFile)
                }
        }
        val targetIsFile = target.isFile || create
        val id = "ws-" + UUID.randomUUID().toString().substring(0, 8)
        val dir = File(root, id)
        val base = File(dir, "base")
        val work = File(dir, "work")
        val hashes = linkedMapOf<String, String>()
        var total = 0L
        var count = 0
        fun copyOne(source: File, relative: String) {
            if (!source.isFile || source.extension.lowercase() !in TEXT_EXTENSIONS) return
            val bytes = source.readBytes()
            total += bytes.size
            count++
            if (total > MAX_TOTAL_BYTES || count > MAX_FILES) throw IllegalArgumentException("项目超过工作区限制")
            hashes[relative] = sha256(bytes)
            File(base, relative).apply { parentFile?.mkdirs(); writeBytes(bytes) }
            File(work, relative).apply { parentFile?.mkdirs(); writeBytes(bytes) }
        }
        try {
            // 单文件工作区必须按「相对脚本目录的完整路径」存放，否则子目录文件
            // （如 悬浮球项目/README.md）读写时会找不到（·用户反馈 P0-1）。
            if (target.isFile) copyOne(target, entry)
            else target.walkTopDown().filter { it.isFile }.forEach { file ->
                val canonical = file.canonicalFile
                if (!inside(target, canonical)) throw IllegalArgumentException("项目包含越界路径")
                copyOne(canonical, canonical.relativeTo(target).invariantSeparatorsPath)
            }
            if (count == 0 && !create) throw IllegalArgumentException("目标中没有可编辑文本文件：$entry")
            if (count == 0 && create) {
                // create 出来的空文件：base/work 各放一个空文件 ——
                // ① read 返回空串而不是“不存在”；② changedFiles 仍为 0（快照不算已修改，能被复用）。
                // 不进 originalHashes，apply 时仍按“新建”处理（·用户反馈 P2-1）。
                File(base, entry).apply { parentFile?.mkdirs(); writeBytes(ByteArray(0)) }
                File(work, entry).apply { parentFile?.mkdirs(); writeBytes(ByteArray(0)) }
            }
            val now = System.currentTimeMillis()
            writeMeta(dir, JSONObject().apply {
                put("id", id); put("targetPath", entry); put("entryPath", entry)
                put("targetIsFile", targetIsFile); put("createdAt", now); put("updatedAt", now)
                put("state", STATE_OPEN); put("pendingApproval", false)
                put("originalHashes", JSONObject(hashes as Map<*, *>)); put("appliedHashes", JSONObject())
            })
            return summary(dir)
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    @Synchronized fun list(): List<Workspace> {
        cleanup()
        return root.listFiles().orEmpty().filter { it.isDirectory && File(it, META).isFile }
            .mapNotNull { runCatching { summary(it) }.getOrNull() }.sortedByDescending { it.updatedAt }
    }

    @Synchronized fun read(id: String, path: String): ByteArray {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        val resolved = clientPath(meta, path)
        val file = resolveWorkspace(File(dir, "work"), resolved)
        if (!file.isFile || file.extension.lowercase() !in TEXT_EXTENSIONS) {
            // “请求的路径”与“快照里实际有的文件”分开列，避免出现两者一模一样却报不存在的误导信息。
            val snapshot = files(File(dir, "work"))
            val available = if (snapshot.isEmpty()) "（快照为空：可能是 create 出来的空文件尚未写入，或快照已过期，重新 workspace_open 即可）"
                else snapshot.joinToString("、")
            throw IllegalArgumentException("工作区快照中没有此文件：$path；快照内实际文件：$available")
        }
        return file.readBytes()
    }

    @Synchronized fun write(id: String, path: String, content: ByteArray): Workspace {
        if (content.size > MAX_FILE_BYTES) throw IllegalArgumentException("单文件超过 256 KiB")
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") !in setOf(STATE_OPEN, STATE_PENDING)) throw IllegalArgumentException("工作区已结束")
        val file = resolveWorkspace(File(dir, "work"), clientPath(meta, path))
        if (file.extension.lowercase() !in TEXT_EXTENSIONS) throw IllegalArgumentException("不支持此文件类型：${path}")
        val workRoot = File(dir, "work")
        val existingSize = if (file.isFile) file.length() else 0L
        val totalAfter = workRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() } - existingSize + content.size
        val filesAfter = workRoot.walkTopDown().count { it.isFile } + if (file.exists()) 0 else 1
        if (totalAfter > MAX_TOTAL_BYTES || filesAfter > MAX_FILES) throw IllegalArgumentException("工作区超过大小限制")
        file.parentFile?.mkdirs()
        atomicWrite(file, content)
        meta.put("updatedAt", System.currentTimeMillis()).put("state", STATE_OPEN).put("pendingApproval", false)
        writeMeta(dir, meta)
        return summary(dir)
    }

    @Synchronized fun delete(id: String, path: String): Workspace {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") !in setOf(STATE_OPEN, STATE_PENDING)) throw IllegalArgumentException("工作区已结束")
        val file = resolveWorkspace(File(dir, "work"), clientPath(meta, path))
        if (!file.isFile) {
            val snapshot = files(File(dir, "work"))
            throw IllegalArgumentException("工作区快照中没有此文件：$path；快照内实际文件："
                + (if (snapshot.isEmpty()) "（空）" else snapshot.joinToString("、")))
        }
        if (!file.delete()) throw IOException("删除失败")
        meta.put("updatedAt", System.currentTimeMillis()).put("state", STATE_OPEN).put("pendingApproval", false)
        writeMeta(dir, meta)
        return summary(dir)
    }

    /**
     * 取消工作区。两种语义（.4 反馈：原来只支持 PENDING，OPEN 态写过的修改无法 cancel、只能等过期 ✗）：
     *  · PENDING（有待确认的应用请求）⇒ 撤销该请求，回到可编辑的 OPEN（原行为不变 ✓）；
     *  · OPEN（已写过私有副本）⇒ **放弃这个工作区**：置为 rolledBack 并清空 changedFiles，
     *    随后可被 workspace_cleanup 回收。**注意不还原已写入的私有副本内容**（避免伪造「已恢复原状」✗），
     *    cancelNote 会把这点写清楚。
     */
    @Synchronized fun cancel(id: String): Workspace {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        val state = meta.getString("state")
        when {
            state == STATE_PENDING && meta.optBoolean("pendingApproval") ->
                meta.put("state", STATE_OPEN).put("pendingApproval", false)
            state == STATE_OPEN -> {
                meta.put("state", STATE_ROLLED_BACK).put("pendingApproval", false)
                meta.put("changedFiles", org.json.JSONArray())
                meta.put("cancelNote",
                    "OPEN 态 cancel = 放弃该工作区（不还原已写入的私有副本内容）；要真正丢弃请随后调 workspace_cleanup")
            }
            else -> throw IllegalArgumentException("此工作区当前状态（" + state + "）不可取消")
        }
        meta.put("updatedAt", System.currentTimeMillis())
        writeMeta(dir, meta)
        return summary(dir)
    }

    /**
     * 清理工作区私有副本：[applied] 为 true 时连已应用的一起删（默认保留 [keepAppliedHours] 小时，
     * 以便手机历史页还能回退），[olderThanHours] 可按最后修改时间进一步限制。
     */
    @Synchronized fun purge(applied: Boolean = false, olderThanHours: Int = 0, keepAppliedHours: Int = 24): Int {
        val now = System.currentTimeMillis()
        val olderCutoff = if (olderThanHours > 0) now - olderThanHours.toLong() * 3_600_000L else Long.MAX_VALUE
        val appliedCutoff = now - keepAppliedHours.coerceAtLeast(0).toLong() * 3_600_000L
        var removed = 0
        root.listFiles().orEmpty().filter { it.isDirectory && File(it, META).isFile }.forEach { dir ->
            val meta = runCatching { readMeta(dir) }.getOrNull() ?: return@forEach
            val state = meta.optString("state")
            val updatedAt = meta.optLong("updatedAt", dir.lastModified())
            if (updatedAt > olderCutoff) return@forEach
            val removable = when (state) {
                STATE_APPLIED -> applied && updatedAt <= appliedCutoff
                STATE_ROLLED_BACK -> true
                STATE_PENDING -> false
                else -> changedCount(dir) == 0
            }
            if (removable && dir.deleteRecursively()) removed++
        }
        return removed
    }

    /**
     * 策略式工作区回收（默认 dryRun=true，只预览不动手）。
     *
     * 安全边界：只删除 ROLLED_BACK 与无修改的 OPEN。
     * 以下一律保护并给出原因：APPLIED（protectApplied）、PENDING_APPROVAL/pendingApproval/saved（保存/待确认）、
     * OPEN 有修改或 referenced（被引用/未保存）、元数据不可读或 owner 未知、最近 keepLatest 个、
     * 未超过 olderThanHours、未知 state。
     *
     * dryRun=true 只计算 wouldDelete 与 reclaimedBytes（预估）；dryRun=false 才真删。
     */
    @Synchronized fun cleanupPolicy(
        dryRun: Boolean = true,
        keepLatest: Int = DEFAULT_CLEANUP_KEEP_LATEST,
        olderThanHours: Int = 0,
        protectApplied: Boolean = true,
        keepAppliedHours: Int = 24,
    ): JsonObject {
        root.mkdirs()
        val now = System.currentTimeMillis()
        val keep = keepLatest.coerceIn(0, 10_000)
        val olderHours = olderThanHours.coerceIn(0, 24 * 365)
        val appliedHours = keepAppliedHours.coerceIn(0, 24 * 365)
        val olderCutoff = if (olderHours > 0) now - olderHours.toLong() * 3_600_000L else Long.MAX_VALUE
        val appliedCutoff = now - appliedHours.toLong() * 3_600_000L
        val infos = root.listFiles().orEmpty().filter { it.isDirectory }.map { cleanupInfo(it) }
        val keepIds = infos.sortedWith(compareByDescending<CleanupInfo> { it.updatedAt }.thenByDescending { it.id })
            .take(keep).mapTo(HashSet<String>()) { it.id }
        val protectedByReason = LinkedHashMap<String, Int>()
        val protectedItems = ArrayList<Pair<CleanupInfo, String>>()
        val candidates = ArrayList<CleanupInfo>()
        infos.forEach { info ->
            val reason = when {
                !info.readable -> "unknown_metadata"
                info.id in keepIds -> "keep_latest"
                info.owner !in KNOWN_WORKSPACE_OWNERS -> "unknown_owner"
                info.referenced -> "referenced"
                info.saved -> "saved_pending_approval"
                info.state == STATE_PENDING -> "saved_pending_approval"
                info.state == STATE_APPLIED && protectApplied -> "applied_protected"
                info.state == STATE_APPLIED && info.updatedAt > appliedCutoff -> "applied_rollback_window"
                info.state == STATE_OPEN && info.changedFiles != 0 -> "open_modified"
                info.state !in setOf(STATE_OPEN, STATE_ROLLED_BACK, STATE_APPLIED) -> "unknown_state"
                info.updatedAt > olderCutoff -> "newer_than_older_than_hours"
                else -> null
            }
            if (reason != null) {
                protectedByReason[reason] = (protectedByReason[reason] ?: 0) + 1
                if (protectedItems.size < CLEANUP_ITEM_LIMIT) protectedItems.add(info to reason)
            } else {
                candidates.add(info)
            }
        }
        val wouldDeleteBytes = candidates.sumOf { it.bytes }
        val deletedItems = ArrayList<CleanupInfo>()
        val failedItems = ArrayList<CleanupInfo>()
        var reclaimedBytes = 0L
        if (!dryRun) {
            candidates.forEach { info ->
                if (info.dir.deleteRecursively()) {
                    deletedItems.add(info)
                    reclaimedBytes += info.bytes
                } else {
                    failedItems.add(info)
                }
            }
        }
        val protectedCount = protectedByReason.values.sum()
        val remaining = root.listFiles().orEmpty().count { it.isDirectory }
        return ToolkitIo.json(
            "dryRun" to dryRun,
            "policy" to ToolkitIo.json(
                "keepLatest" to keep,
                "olderThanHours" to olderHours,
                "protectApplied" to protectApplied,
                "keepAppliedHours" to appliedHours,
            ),
            "scanned" to infos.size,
            "wouldDelete" to candidates.size,
            "wouldDeleteItems" to cleanupItems(candidates),
            "wouldDeleteTruncated" to (candidates.size > CLEANUP_ITEM_LIMIT),
            "wouldDeleteBytes" to wouldDeleteBytes,
            "deleted" to deletedItems.size,
            "deletedItems" to cleanupItems(deletedItems),
            "reclaimedBytes" to if (dryRun) wouldDeleteBytes else reclaimedBytes,
            "protectedCount" to protectedCount,
            "protected" to protectedArray(protectedItems),
            "protectedTruncated" to (protectedCount > CLEANUP_ITEM_LIMIT),
            "protectedByReason" to JsonObject().apply { protectedByReason.forEach { (key, count) -> addProperty(key, count) } },
            "failedCount" to failedItems.size,
            "failed" to cleanupItems(failedItems),
            "remaining" to remaining,
            "removed" to deletedItems.size,
            "note" to if (dryRun) {
                "dryRun=true：未删除任何目录；wouldDelete/reclaimedBytes 为按当前策略的预估值。确认后把 dryRun 改为 false。"
            } else {
                "只删除无修改 OPEN 与已回退工作区；applied/saved/被引用/未知 owner 已保护，详情见 protectedByReason。"
            },
        )
    }

    private data class CleanupInfo(
        val dir: File,
        val id: String,
        val targetPath: String,
        val state: String,
        val changedFiles: Int,
        val updatedAt: Long,
        val bytes: Long,
        val owner: String,
        val saved: Boolean,
        val referenced: Boolean,
        val readable: Boolean,
    )

    private fun cleanupInfo(dir: File): CleanupInfo {
        val meta = runCatching { readMeta(dir) }.getOrNull()
        if (meta == null) {
            return CleanupInfo(dir, dir.name, "", "UNKNOWN", -1, dir.lastModified(), directorySize(dir), "", false, false, false)
        }
        val changed = runCatching { changedCount(dir) }.getOrNull()
        val state = meta.optString("state", "UNKNOWN")
        val owner = meta.optString("owner", "").trim().ifBlank { "mcp-host" }
        val saved = meta.optBoolean("saved", false) || meta.optBoolean("pendingApproval", false)
        return CleanupInfo(
            dir = dir,
            id = meta.optString("id", dir.name).ifBlank { dir.name },
            targetPath = meta.optString("targetPath", ""),
            state = state,
            changedFiles = changed ?: -1,
            updatedAt = meta.optLong("updatedAt", dir.lastModified()),
            bytes = directorySize(dir),
            owner = owner,
            saved = saved,
            referenced = meta.optBoolean("referenced", false),
            readable = changed != null,
        )
    }

    private fun cleanupItems(items: List<CleanupInfo>): JsonArray = JsonArray().apply {
        items.take(CLEANUP_ITEM_LIMIT).forEach { info ->
            add(ToolkitIo.json(
                "workspaceId" to info.id,
                "targetPath" to info.targetPath,
                "state" to info.state,
                "changedFiles" to (info.changedFiles.takeIf { it >= 0 }),
                "updatedAt" to info.updatedAt,
                "bytes" to info.bytes,
                "owner" to info.owner,
            ))
        }
    }

    private fun protectedArray(items: List<Pair<CleanupInfo, String>>): JsonArray = JsonArray().apply {
        items.forEach { (info, reason) ->
            add(ToolkitIo.json(
                "workspaceId" to info.id,
                "targetPath" to info.targetPath,
                "state" to info.state,
                "changedFiles" to (info.changedFiles.takeIf { it >= 0 }),
                "owner" to info.owner,
                "reason" to reason,
            ))
        }
    }

    private fun directorySize(dir: File): Long {
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** 在真实脚本目录下创建目录（需写入授权，由调用方校验）。 */
    @Synchronized fun makeDirectory(path: String): String {
        // Keep a leading slash so it is treated as an absolute path and must still be inside
        // scriptRoot. Stripping both ends used to silently turn "/elsewhere" into "elsewhere".
        val clean = path.replace('\\', '/').trimEnd('/')
        if (clean.isEmpty()) throw IllegalArgumentException("目录路径不能为空")
        val dir = resolveScript(clean)
        if (dir.isFile) throw IllegalArgumentException("同名文件已存在：${dir.relativeTo(scriptRoot).invariantSeparatorsPath}")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("创建目录失败：${dir.relativeTo(scriptRoot).invariantSeparatorsPath}")
        return dir.relativeTo(scriptRoot).invariantSeparatorsPath
    }

    @Synchronized fun diff(id: String): String {
        val dir = workspaceDir(id)
        val base = File(dir, "base")
        val work = File(dir, "work")
        val paths = (files(base) + files(work)).toSortedSet()
        val output = StringBuilder()
        paths.forEach { path ->
            val old = File(base, path).takeIf { it.isFile }?.readText(Charsets.UTF_8)
            val new = File(work, path).takeIf { it.isFile }?.readText(Charsets.UTF_8)
            if (old == new) return@forEach
            output.append("--- a/").append(path).append('\n').append("+++ b/").append(path).append('\n')
            if (old == null) output.append("@@ 新建文件 @@\n")
            else if (new == null) output.append("@@ 删除文件 @@\n")
            else output.append("@@ 修改 @@\n")
            old?.lineSequence()?.take(MAX_DIFF_LINES).orEmpty().forEach { output.append('-').append(it).append('\n') }
            new?.lineSequence()?.take(MAX_DIFF_LINES).orEmpty().forEach { output.append('+').append(it).append('\n') }
            if (output.length > MAX_DIFF_CHARS) return output.substring(0, MAX_DIFF_CHARS) + "\n...Diff 已截断"
        }
        return output.toString().ifEmpty { "无修改" }
    }

    @Synchronized fun requestApply(id: String): Workspace {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") != STATE_OPEN) throw IllegalArgumentException("工作区状态不允许申请应用")
        if (changedCount(dir) == 0) throw IllegalArgumentException("工作区没有修改")
        meta.put("state", STATE_PENDING).put("pendingApproval", true).put("updatedAt", System.currentTimeMillis())
        writeMeta(dir, meta)
        return summary(dir)
    }

    /** Applies an authorized MCP request without a second prompt. */
    @Synchronized fun applyAuthorized(id: String): Workspace {
        requestApply(id)
        return applyConfirmed(id)
    }

    /** Checks every original hash before touching the script directory. */
    @Synchronized fun applyConfirmed(id: String): Workspace {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") != STATE_PENDING || !meta.optBoolean("pendingApproval")) {
            throw IllegalArgumentException("没有待确认的应用请求")
        }
        val base = File(dir, "base"); val work = File(dir, "work"); val backup = File(dir, "backup")
        backup.deleteRecursively(); backup.mkdirs()
        val original = meta.getJSONObject("originalHashes")
        val target = resolveScript(meta.getString("targetPath"))
        val targetIsFile = meta.optBoolean("targetIsFile")
        val paths = (files(base) + files(work)).toSortedSet()
        paths.forEach { path ->
            val destination = if (targetIsFile) target else File(target, path)
            val expected = original.optString(path, MISSING)
            val actual = if (destination.isFile) sha256(destination.readBytes()) else MISSING
            if (actual != expected) throw IllegalStateException("原文件已变化，拒绝覆盖：$path")
        }
        val applied = JSONObject()
        paths.forEach { path ->
            val destination = if (targetIsFile) target else File(target, path)
            if (destination.isFile) File(backup, path).apply { parentFile?.mkdirs(); writeBytes(destination.readBytes()) }
        }
        try {
            paths.forEach { path ->
                val destination = if (targetIsFile) target else File(target, path)
                val source = File(work, path)
                if (source.isFile) {
                    val bytes = source.readBytes(); destination.parentFile?.mkdirs(); atomicWrite(destination, bytes)
                    applied.put(path, sha256(bytes))
                } else {
                    if (destination.exists() && !destination.delete()) throw IOException("无法删除：$path")
                    applied.put(path, MISSING)
                }
            }
        } catch (error: Exception) {
            paths.forEach { path ->
                val destination = if (targetIsFile) target else File(target, path); val saved = File(backup, path)
                runCatching {
                    if (saved.isFile) { destination.parentFile?.mkdirs(); atomicWrite(destination, saved.readBytes()) }
                    else if (destination.exists()) destination.delete()
                }
            }
            throw error
        }
        meta.put("state", STATE_APPLIED).put("pendingApproval", false).put("updatedAt", System.currentTimeMillis())
            .put("appliedAt", System.currentTimeMillis()).put("appliedHashes", applied)
        writeMeta(dir, meta)
        return summary(dir)
    }

    /** Local UI only. Applied workspaces restore backups; unapplied ones are simply discarded. */
    @Synchronized fun rollbackConfirmed(id: String): Workspace {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") == STATE_APPLIED) {
            val target = resolveScript(meta.getString("targetPath")); val targetIsFile = meta.optBoolean("targetIsFile")
            val applied = meta.getJSONObject("appliedHashes"); val backup = File(dir, "backup")
            val paths = applied.keys().asSequence().toList()
            paths.forEach { path ->
                val destination = if (targetIsFile) target else File(target, path)
                val actual = if (destination.isFile) sha256(destination.readBytes()) else MISSING
                if (actual != applied.getString(path)) throw IllegalStateException("应用后文件已变化，拒绝回退：$path")
            }
            paths.forEach { path ->
                val destination = if (targetIsFile) target else File(target, path); val saved = File(backup, path)
                if (saved.isFile) { destination.parentFile?.mkdirs(); atomicWrite(destination, saved.readBytes()) }
                else if (destination.exists() && !destination.delete()) throw IOException("无法回退：$path")
            }
        }
        meta.put("state", STATE_ROLLED_BACK).put("pendingApproval", false).put("updatedAt", System.currentTimeMillis())
        writeMeta(dir, meta)
        return summary(dir)
    }

    private fun summary(dir: File): Workspace {
        val meta = readMeta(dir)
        return Workspace(meta.getString("id"), entryPathOf(meta).ifBlank { meta.getString("targetPath") },
            meta.getLong("createdAt"),
            meta.getLong("updatedAt"), meta.getString("state"), meta.optBoolean("pendingApproval"), changedCount(dir))
    }

    private fun changedCount(dir: File): Int {
        val base = File(dir, "base"); val work = File(dir, "work")
        return (files(base) + files(work)).toSet().count { path ->
            val a = File(base, path); val b = File(work, path)
            a.isFile != b.isFile || (a.isFile && !a.readBytes().contentEquals(b.readBytes()))
        }
    }

    private fun files(dir: File): List<String> = if (!dir.isDirectory) emptyList() else dir.walkTopDown()
        .filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.toList()

    private fun workspaceDir(id: String): File {
        if (!id.matches(Regex("ws-[a-f0-9]{8}"))) throw IllegalArgumentException("工作区 ID 无效")
        return File(root, id).also { if (!File(it, META).isFile) throw IllegalArgumentException("工作区不存在") }
    }
    private fun resolveScript(path: String): File =
        McpPathRules.resolve(scriptRoot, path, "路径超出脚本目录")
    private fun resolveWorkspace(base: File, path: String): File {
        if (path.isBlank()) throw IllegalArgumentException("路径无效")
        return McpPathRules.resolve(base, path, "路径超出工作区")
    }
    /** 工作区里的入口文件：优先 entryPath，旧工作区回退到 targetPath。 */
    private fun entryPathOf(meta: JSONObject): String =
        meta.optString("entryPath").ifBlank { meta.optString("targetPath") }

    /**
     * 判断已有工作区的快照是否仍与磁盘一致（·用户反馈 P1-3：复用旧 ID 却拿着旧快照）。
     * 单文件工作区只比对入口文件；目录工作区比对整棵树的哈希集合。
     */
    private fun snapshotMatches(dir: File, target: File): Boolean {
        val meta = runCatching { readMeta(dir) }.getOrNull() ?: return false
        val recorded = meta.optJSONObject("originalHashes") ?: return false
        val expected = linkedMapOf<String, String>()
        recorded.keys().asSequence().forEach { key -> expected[key] = recorded.optString(key) }
        val actual = linkedMapOf<String, String>()
        if (target.isFile) {
            if (target.extension.lowercase() in TEXT_EXTENSIONS) {
                actual[entryPathOf(meta)] = sha256(target.readBytes())
            }
        } else if (target.isDirectory) {
            target.walkTopDown().filter { it.isFile && it.extension.lowercase() in TEXT_EXTENSIONS }
                .forEach { file -> actual[file.relativeTo(target).invariantSeparatorsPath] = sha256(file.readBytes()) }
        }
        return expected == actual
    }

    /** 刷新已有工作区的快照（保留 workspaceId，重置 base/work 与哈希）。 */
    private fun resnapshot(dir: File, target: File, entry: String, targetIsFile: Boolean): Workspace {
        val meta = readMeta(dir)
        File(dir, "base").deleteRecursively()
        File(dir, "work").deleteRecursively()
        val base = File(dir, "base")
        val work = File(dir, "work")
        val hashes = linkedMapOf<String, String>()
        fun copyOne(source: File, relative: String) {
            if (!source.isFile || source.extension.lowercase() !in TEXT_EXTENSIONS) return
            val bytes = source.readBytes()
            hashes[relative] = sha256(bytes)
            File(base, relative).apply { parentFile?.mkdirs(); writeBytes(bytes) }
            File(work, relative).apply { parentFile?.mkdirs(); writeBytes(bytes) }
        }
        if (target.isFile) copyOne(target, entry)
        else if (target.isDirectory) target.walkTopDown().filter { it.isFile }.forEach { file ->
            val canonical = file.canonicalFile
            if (inside(target, canonical)) copyOne(canonical, canonical.relativeTo(target).invariantSeparatorsPath)
        }
        meta.put("targetIsFile", targetIsFile).put("entryPath", entry)
            .put("originalHashes", JSONObject(hashes as Map<*, *>))
            .put("appliedHashes", JSONObject())
            .put("updatedAt", System.currentTimeMillis())
        writeMeta(dir, meta)
        return summary(dir)
    }

    /**
     * 把客户端传来的 path 映射到工作区内真正的位置：
     * 单文件工作区允许传「完整相对路径」或「文件名」（旧客户端兼容），
     * 其他路径给带完整路径的清晰报错（旧文案“不能新建其他文件”会让人排查到错方向）。
     */
    private fun clientPath(meta: JSONObject, path: String): String {
        if (!meta.optBoolean("targetIsFile")) return path
        val entry = entryPathOf(meta)
        val resolved = McpPathRules.resolve(scriptRoot, path, "路径超出脚本目录")
        if (resolved.relativeTo(scriptRoot.canonicalFile).invariantSeparatorsPath == entry) return entry
        // Legacy clients may send just the basename. Only a single plain segment qualifies;
        // traversal/absolute inputs never fall back to matching the entry filename.
        val normalizedInput = path.replace('\\', '/')
        if (!normalizedInput.contains('/') && normalizedInput == File(entry).name) return entry
        throw IllegalArgumentException("单文件工作区（$entry）只能编辑该文件，收到：$path；子目录文件请用 workspace_open('$path') 单独打开")
    }
    private fun inside(base: File, child: File) = child == base || child.path.startsWith(base.path + File.separator)
    private fun readMeta(dir: File) = JSONObject(File(dir, META).readText(Charsets.UTF_8))
    private fun writeMeta(dir: File, json: JSONObject) { dir.mkdirs(); atomicWrite(File(dir, META), json.toString().toByteArray(Charsets.UTF_8)) }
    private fun atomicWrite(file: File, bytes: ByteArray) {
        val temp = File(file.parentFile, ".${file.name}.${System.nanoTime()}.tmp")
        val old = File(file.parentFile, ".${file.name}.${System.nanoTime()}.old")
        try {
            temp.writeBytes(bytes)
            if (file.exists() && !file.renameTo(old)) throw IOException("无法备份原文件")
            if (!temp.renameTo(file)) {
                if (old.exists()) old.renameTo(file)
                throw IOException("无法替换文件")
            }
            if (old.exists()) old.delete()
        } finally {
            if (temp.exists()) temp.delete()
            if (old.exists() && !file.exists()) old.renameTo(file)
        }
    }
    /**
     * 旧的 retention 自动清理：只处理超过保留天数的目录，但同样受安全边界约束——
     * 只删已回退或没有修改的 OPEN；applied/pending/有修改/owner 未知/元数据不可读一律留下。
     * 这样 list()/open() 不会绕过 cleanupPolicy 的保护策略。
     */
    private fun cleanup() {
        root.mkdirs()
        val cutoff = System.currentTimeMillis() - retentionDays.toLong() * 86_400_000L
        root.listFiles().orEmpty().filter { it.isDirectory && it.lastModified() < cutoff }.forEach { dir ->
            val info = runCatching { cleanupInfo(dir) }.getOrNull() ?: return@forEach
            if (!info.readable || info.owner !in KNOWN_WORKSPACE_OWNERS) return@forEach
            val safe = when (info.state) {
                STATE_ROLLED_BACK -> true
                STATE_OPEN -> info.changedFiles == 0
                else -> false
            }
            if (safe) dir.deleteRecursively()
        }
    }
    companion object {
        /** JVM-test entry point; production callers must use the Context constructor. */
        internal fun forTesting(storageRoot: File, scriptRoot: File) =
            McpWorkspaceStore(storageRoot, scriptRoot, retentionDays = 30)

        private const val META = "workspace.json"
        private const val STATE_OPEN = "OPEN"
        private const val STATE_PENDING = "PENDING_APPROVAL"
        private const val STATE_APPLIED = "APPLIED"
        private const val STATE_ROLLED_BACK = "ROLLED_BACK"
        private const val MISSING = "<missing>"
        private const val MAX_FILES = 500
        private const val MAX_FILE_BYTES = 256 * 1024
        private const val MAX_TOTAL_BYTES = 4 * 1024 * 1024
        private const val MAX_DIFF_LINES = 1000
        private const val MAX_DIFF_CHARS = 128 * 1024
        /** cleanupPolicy 默认保留最近 20 个工作区，避免一次清空。 */
        internal const val DEFAULT_CLEANUP_KEEP_LATEST = 20
        /** cleanup 返回的明细上限（计数仍是完整值）。 */
        private const val CLEANUP_ITEM_LIMIT = 100
        /** 脚本工作区默认归本机 MCP 宿主；其它 owner 视为未知并保护。 */
        private val KNOWN_WORKSPACE_OWNERS = setOf("mcp-host", "local", "script-host")
        private val TEXT_EXTENSIONS = setOf("js", "json", "txt", "md", "xml", "css", "html")
        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
