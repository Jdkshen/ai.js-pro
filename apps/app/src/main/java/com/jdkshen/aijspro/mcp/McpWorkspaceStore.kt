package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.json.JSONObject
import java.io.File
import java.io.IOException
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
        val changedFiles: Int,
        val stagedRevision: String,
        val changedPaths: List<String>,
        val hasBackup: Boolean,
        val discarded: Boolean,
        val recoveryFailed: List<String>
    )

    fun open(path: String, create: Boolean = false): Workspace = locked {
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
        val reusable = if (!create || target.exists()) list().firstOrNull { candidate ->
            if (candidate.targetPath != entry || candidate.state != STATE_OPEN) return@firstOrNull false
            if (candidate.changedFiles == 0) return@firstOrNull true
            // An explicitly written empty file is a real change. Only the untouched placeholder
            // created by open(create=true) can be replaced when a new file appears on disk.
            val folder = File(root,candidate.id)
            val snapshot = readMeta(folder)
            target.isFile && snapshot.getJSONObject("originalHashes").length() == 0 &&
                snapshot.optString("workDir").removePrefix("work-") == snapshot.optString("baseDir").removePrefix("base-")
        } else null
        val id = reusable?.id ?: generateSequence { "ws-" + UUID.randomUUID().toString().substring(0,8) }
            .first { !File(root,it).exists() }
        val dir = File(root,id)
        val old = reusable?.let { readMeta(dir) }
        val snapshot = linkedMapOf<String,ByteArray>()
        val hashes = linkedMapOf<String,String>()
        var total = 0L
        fun copy(file: File, path: String) {
            if (file.extension.lowercase() !in TEXT_EXTENSIONS) return
            require(total+file.length() <= MAX_TOTAL_BYTES && snapshot.size < MAX_FILES) { "项目超过工作区限制" }
            val bytes = file.readBytes()
            bytes.decodeToString(throwOnInvalidSequence = true)
            total += bytes.size
            require(total <= MAX_TOTAL_BYTES) { "项目超过工作区限制" }
            snapshot[path] = bytes
            hashes[path] = sha256(bytes)
        }
        if (target.isFile) copy(target,entry)
        else if (target.isDirectory) {
            target.walkTopDown().onEnter { it.canonicalFile == it.absoluteFile }.filter { it.isFile }.forEach {
                require(it.canonicalFile == it.absoluteFile) { "项目包含链接路径" }
                copy(it,it.relativeTo(target).invariantSeparatorsPath)
            }
        }
        require(snapshot.isNotEmpty() || create) { "目标中没有可编辑文本文件：$entry" }
        if (snapshot.isEmpty()) snapshot[entry] = ByteArray(0)
        if (old != null && old.optBoolean("targetIsFile") == target.isFile) {
            val before = old.getJSONObject("originalHashes")
            if (before.length() == hashes.size && hashes.all { before.optString(it.key) == it.value }) return@locked reusable
        }
        val rev = UUID.randomUUID().toString()
        val base = File(dir,"base-$rev")
        val work = File(dir,"work-$rev")
        val now = System.currentTimeMillis()
        try {
            for ((name,bytes) in snapshot) for (folder in listOf(base,work)) {
                File(folder,name).apply { parentFile?.mkdirs(); writeBytes(bytes) }
            }
            writeMeta(dir,JSONObject().apply {
                put("id",id); put("targetPath",entry); put("entryPath",entry)
                put("targetIsFile",target.isFile || create); put("createdAt",reusable?.createdAt ?: now); put("updatedAt",now)
                put("state",STATE_OPEN); put("pendingApproval",false)
                put("originalHashes",JSONObject(hashes as Map<*,*>)); put("appliedHashes",JSONObject())
                put("stagedRevision",rev); put("baseDir",base.name); put("workDir",work.name)
                put("workHashes",JSONObject(snapshot.mapValues { sha256(it.value) } as Map<*,*>))
            })
        } catch (error: Exception) {
            base.deleteRecursively(); work.deleteRecursively()
            throw error
        }
        old?.let { baseDir(dir,it).deleteRecursively(); workDir(dir,it).deleteRecursively() }
        return@locked summary(dir)
    }

    fun list(): List<Workspace> = locked {
        cleanup()
        return@locked root.listFiles().orEmpty().filter { it.isDirectory && File(it, META).isFile }
            .mapNotNull { runCatching { summary(it) }.getOrNull() }.sortedByDescending { it.updatedAt }
    }

    fun read(id: String, path: String): ByteArray = locked {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        val resolved = clientPath(meta, path)
        val file = resolveWorkspace(workDir(dir,meta), resolved)
        if (!file.isFile || file.extension.lowercase() !in TEXT_EXTENSIONS) {
            // “请求的路径”与“快照里实际有的文件”分开列，避免出现两者一模一样却报不存在的误导信息。
            val snapshot = files(workDir(dir,meta))
            val available = if (snapshot.isEmpty()) "（快照为空：可能是 create 出来的空文件尚未写入，或快照已过期，重新 workspace_open 即可）"
                else snapshot.joinToString("、")
            throw IllegalArgumentException("工作区快照中没有此文件：$path；快照内实际文件：$available")
        }
        return@locked file.readBytes()
    }

    internal fun readSnapshot(id: String, path: String): Pair<String,ByteArray> = locked {
        revision(readMeta(workspaceDir(id))) to read(id,path)
    }

    fun write(id: String, path: String, content: ByteArray): Workspace = write(id,path,content,null)
    fun write(id: String, path: String, content: ByteArray, expected: String?): Workspace = locked {
        content.decodeToString(throwOnInvalidSequence = true)
        require(content.size <= MAX_FILE_BYTES) { "单文件超过 256 KiB" }
        val dir = workspaceDir(id)
        val meta = editable(dir,expected)
        publishStage(dir,meta,mapOf(normalize(dir,meta,path) to content))
    }

    fun delete(id: String, path: String): Workspace = delete(id,path,null)
    fun delete(id: String, path: String, expected: String?): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = editable(dir,expected)
        val relative = normalize(dir,meta,path)
        require(File(workDir(dir,meta),relative).isFile) { "工作区快照中没有此文件：$path" }
        publishStage(dir,meta,mapOf(relative to null))
    }

    private fun normalize(dir: File, meta: JSONObject, path: String): String {
        val root = workDir(dir,meta)
        val file = resolveWorkspace(root,clientPath(meta,path))
        require(file.extension.lowercase() in TEXT_EXTENSIONS && !file.isDirectory) { "不支持此文件类型：$path" }
        return file.relativeTo(root.canonicalFile).invariantSeparatorsPath
    }

    private fun editable(dir: File, expected: String?): JSONObject {
        val meta = checked(dir,expected)
        require(meta.getString("state") in setOf(STATE_OPEN,STATE_PENDING)) { "工作区已结束" }
        changes(dir,meta)
        return meta
    }

    internal class BatchConflict(val errors: JsonArray) : IllegalArgumentException("BATCH_REJECTED $errors")
    internal fun stage(id: String, expected: String, entries: JsonArray): Workspace = locked {
        require(entries.size() in 1..32) { "每批 1–32 个文件" }
        val dir = workspaceDir(id)
        val meta = editable(dir,expected)
        val pending = linkedMapOf<String,ByteArray?>()
        val errors = JsonArray()
        val seen = hashSetOf<String>()
        var written = 0L
        entries.forEachIndexed { index, element ->
            var path = ""
            try {
                val op = element.asJsonObject
                path = op.tString("path")
                val key = normalize(dir,meta,path)
                require(seen.add(key)) { "DUPLICATE_PATH 路径重复" }
                val file = File(workDir(dir,meta),key)
                val before = file.takeIf { it.isFile }?.readBytes()
                val hash = before?.let { sha256(it) } ?: MISSING
                require(op.tString("expectedFileRevision") == hash) { "FILE_REVISION_CONFLICT 当前摘要 $hash" }
                val bytes = when (op.tString("op","write")) {
                    "delete" -> { require(before != null) { "文件不存在" }; null }
                    "write" -> op.tString("content").encodeToByteArray(throwOnInvalidSequence = true).also {
                        require(it.size <= MAX_FILE_BYTES) { "整文件写入超过 256 KiB，请改用 edit" }
                    }
                    "edit" -> McpWorkspaceEdits.patch(requireNotNull(before) { "文件不存在" },op)
                    else -> throw IllegalArgumentException("op 仅支持 write/edit/delete")
                }
                written += bytes?.size ?: 0
                require(written <= MAX_TOTAL_BYTES) { "工作区超过大小限制" }
                pending[key] = bytes
            } catch (e: Exception) {
                errors.add(ToolkitIo.json("index" to index,"path" to path.take(256),"reason" to (e.message ?: "参数无效").take(400)))
            }
        }
        if (errors.size() > 0) throw BatchConflict(errors)
        publishStage(dir,meta,pending)
    }

    /** Commit a complete staged generation with one metadata rename. */
    private fun publishStage(dir: File, meta: JSONObject, pending: Map<String,ByteArray?>): Workspace {
        val prior = workDir(dir,meta)
        val keep = files(prior).filterNot { it in pending }
        val size = keep.sumOf { File(prior,it).length() } + pending.values.sumOf { it?.size?.toLong() ?: 0L }
        require(size <= MAX_TOTAL_BYTES && keep.size + pending.values.count { it != null } <= MAX_FILES) { "工作区超过大小限制" }
        val rev = UUID.randomUUID().toString()
        val next = File(dir,"work-$rev")
        try {
            check(next.mkdirs()) { "暂存目录创建失败" }
            for (path in keep) File(prior,path).copyTo(File(next,path))
            pending.forEach { (path,data) ->
                if (data != null) File(next,path).apply { parentFile?.mkdirs(); writeBytes(data) }
            }
            val hashes = files(next).associateWith { digest(File(next,it)) }
            meta.put("workHashes",JSONObject(hashes as Map<*,*>))
            meta.put("workDir",next.name).put("stagedRevision",rev)
                .put("updatedAt",System.currentTimeMillis()).put("state",STATE_OPEN).put("pendingApproval",false)
            writeMeta(dir,meta)
        } catch (error: Exception) {
            next.deleteRecursively()
            throw error
        }
        prior.deleteRecursively()
        return summary(dir)
    }

    /**
     * 取消工作区。两种语义（.4 反馈：原来只支持 PENDING，OPEN 态写过的修改无法 cancel、只能等过期 ✗）：
     *  · PENDING（有待确认的应用请求）⇒ 撤销该请求，回到可编辑的 OPEN（原行为不变 ✓）；
     *  · OPEN（已写过私有副本）⇒ **放弃这个工作区**：置为 rolledBack 并清空 changedFiles，
     *    随后可被 workspace_cleanup 回收。**注意不还原已写入的私有副本内容**（避免伪造「已恢复原状」✗），
     *    cancelNote 会把这点写清楚。
     */
    fun cancel(id: String): Workspace = locked {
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
        meta.put("updatedAt", System.currentTimeMillis()).put("stagedRevision", UUID.randomUUID().toString())
        writeMeta(dir, meta)
        return@locked summary(dir)
    }

    /**
     * 清理工作区私有副本：[applied] 为 true 时连已应用的一起删（默认保留 [keepAppliedHours] 小时，
     * 以便手机历史页还能回退），[olderThanHours] 可按最后修改时间进一步限制。
     */
    fun purge(applied: Boolean = false, olderThanHours: Int = 0, keepAppliedHours: Int = 24): Int = locked {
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
                STATE_PENDING, "RECOVERY_REQUIRED" -> false
                else -> changedCount(dir) == 0
            }
            if (removable && dir.deleteRecursively()) removed++
        }
        return@locked removed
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
    fun cleanupPolicy(
        dryRun: Boolean = true,
        keepLatest: Int = DEFAULT_CLEANUP_KEEP_LATEST,
        olderThanHours: Int = 0,
        protectApplied: Boolean = true,
        keepAppliedHours: Int = 24,
    ): JsonObject = locked {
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
        return@locked ToolkitIo.json(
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
    fun makeDirectory(path: String): String = locked {
        // Keep a leading slash so it is treated as an absolute path and must still be inside
        // scriptRoot. Stripping both ends used to silently turn "/elsewhere" into "elsewhere".
        val clean = path.replace('\\', '/').trimEnd('/')
        if (clean.isEmpty()) throw IllegalArgumentException("目录路径不能为空")
        val dir = resolveScript(clean)
        if (dir.isFile) throw IllegalArgumentException("同名文件已存在：${dir.relativeTo(scriptRoot).invariantSeparatorsPath}")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("创建目录失败：${dir.relativeTo(scriptRoot).invariantSeparatorsPath}")
        return@locked dir.relativeTo(scriptRoot).invariantSeparatorsPath
    }

    fun diff(id: String): String = diffPage(id,null,null,false)["diff"].asString

    internal fun diffPage(id: String, expected: String?, cursor: String?, structured: Boolean): JsonObject = locked {
        val dir = workspaceDir(id)
        val meta = checked(dir,expected)
        McpWorkspaceDiff.page(summary(dir),baseDir(dir,meta),workDir(dir,meta),
            meta.getJSONObject("originalHashes").keys().asSequence().toSet(),cursor,structured)
    }

    fun requestApply(id: String): Workspace = requestApply(id,null)
    fun requestApply(id: String, expected: String?): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = checked(dir,expected)
        require(meta.getString("state") == STATE_OPEN) { "工作区状态不允许申请应用" }
        require(changedCount(dir) > 0) { "工作区没有修改" }
        meta.put("stagedRevision",UUID.randomUUID().toString()).put("state",STATE_PENDING).put("pendingApproval",true).put("updatedAt",System.currentTimeMillis())
        writeMeta(dir,meta)
        summary(dir)
    }

    fun applyAuthorized(id: String): Workspace = applyAuthorized(id,null)
    fun applyAuthorized(id: String, expected: String?): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = checked(dir,expected)
        require(meta.getString("state") == STATE_OPEN) { "工作区不在可直接应用状态" }
        commit(dir,meta,false)
    }

    fun applyConfirmed(id: String): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        require(meta.getString("state") == STATE_PENDING && meta.optBoolean("pendingApproval")) { "没有待确认的应用请求" }
        commit(dir,meta,false)
    }

    internal fun review(id: String, expected: String, action: String): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = checked(dir,expected)
        val state = meta.getString("state")
        when (action) {
            "apply" -> { editable(dir,expected); commit(dir,meta,false) }
            "rollback" -> { require(state == STATE_APPLIED) { "仅能回退已应用的工作区" }; commit(dir,meta,true) }
            "cancel" -> { require(state == STATE_PENDING); cancel(id) }
            "discard" -> {
                editable(dir,expected)
                if (state == STATE_PENDING) cancel(id)
                cancel(id)
            }
            else -> throw IllegalArgumentException("不支持的审阅操作")
        }
    }

    fun rollbackConfirmed(id: String): Workspace = locked {
        val dir = workspaceDir(id)
        val meta = readMeta(dir)
        if (meta.getString("state") == STATE_APPLIED) commit(dir,meta,true)
        else review(id,revision(meta),"discard")
    }

    private fun targetFile(meta: JSONObject, path: String): File {
        val target = resolveScript(meta.getString("targetPath"))
        require(target == File(scriptRoot.canonicalFile,meta.getString("targetPath")).absoluteFile ||
            (meta.getString("targetPath").isEmpty() && target == scriptRoot.canonicalFile)) { "目标已被重定向" }
        if (meta.optBoolean("targetIsFile")) {
            require(path == entryPathOf(meta))
            return target
        }
        val file = McpPathRules.resolve(target,path)
        require(file != target && file == File(target,path).absoluteFile) { "拒绝写入链接或非法路径 $path" }
        return file
    }
    private fun digest(file: File) = when {
        !file.exists() -> MISSING
        !file.isFile || file.length() > MAX_TOTAL_BYTES -> "<invalid>"
        else -> sha256(file.readBytes())
    }
    private fun restoreFile(file: File, source: File, hash: String) {
        if (hash == MISSING) {
            if (file.exists() && (!file.isFile || !file.delete())) throw IOException("无法删除文件")
        } else {
            val data = source.readBytes()
            check(sha256(data) == hash) { "备份或暂存内容已变化" }
            file.parentFile?.mkdirs()
            atomicWrite(file,data)
        }
    }

    /** PREPARED is durable before the first real write. An interrupted apply/rollback is undone on reopen. */
    private fun commit(dir: File, meta: JSONObject, rollback: Boolean): Workspace {
        val original = meta.getJSONObject("originalHashes")
        val work = workDir(dir,meta)
        check(work.isDirectory && baseDir(dir,meta).isDirectory) { "快照目录不完整，已阻止应用" }
        val backup = File(dir,"backup")
        val paths = if (rollback) {
            val applied = meta.getJSONObject("appliedHashes")
            applied.keys().asSequence().filter { applied.getString(it) != original.optString(it,MISSING) }.toList()
        } else changes(dir,meta)
        require(paths.isNotEmpty()) { "工作区没有修改" }
        val before = JSONObject()
        val after = JSONObject()
        for (path in paths) {
            val file = targetFile(meta,path)
            val hash = if (rollback) meta.getJSONObject("appliedHashes").getString(path) else original.optString(path,MISSING)
            val actual = digest(file)
            if (hash != actual) {
                if (!rollback && meta.optBoolean("pendingApproval")) {
                    writeMeta(dir,meta.put("pendingApproval",false).put("state",STATE_OPEN).put("stagedRevision",UUID.randomUUID().toString()))
                }
                val msg = if (rollback) "应用后文件已变化，拒绝回退" else "原文件已变化，拒绝覆盖"
                error("SOURCE_CHANGED $msg $path expected=$hash actual=$actual")
            }
            if (!rollback && hash != MISSING) check(digest(File(baseDir(dir,meta),path)) == hash) { "原稿快照已损坏 $path" }
            if (!rollback && hash != MISSING) restoreFile(File(backup,path),file,hash)
            val next = if (rollback) original.optString(path,MISSING) else digest(File(work,path))
            if (rollback && next != MISSING) check(digest(File(backup,path)) == next) { "备份已丢失或损坏 $path" }
            before.put(path,hash); after.put(path,next)
        }
        val journal = JSONObject().put("before",before).put("after",after).put("rollback",rollback)
        meta.put("transaction",journal)
        writeMeta(dir,meta)
        try {
            for (path in paths) {
                val dest = targetFile(meta,path)
                check(digest(dest) == before.getString(path)) { "SOURCE_CHANGED 应用期间文件已变化 $path" }
                restoreFile(dest,File(if (rollback) backup else work,path),after.getString(path))
            }
            val now = System.currentTimeMillis()
            val complete = JSONObject(meta.toString())
            complete.remove("transaction")
            complete.put("pendingApproval",false).put("updatedAt",now)
            if (rollback) complete.put("state",STATE_ROLLED_BACK)
            else complete.put("state",STATE_APPLIED).put("appliedAt",now).put("appliedHashes",after)
            writeMeta(dir,complete)
        } catch (error: Exception) {
            recover(dir,meta)
            if (meta.optString("state") == "RECOVERY_REQUIRED")
                throw IllegalStateException("RECOVERY_REQUIRED 恢复失败 ${meta.optString("recoveryFailed")}",error)
            throw error
        }
        return summary(dir)
    }

    private fun recover(dir: File, meta: JSONObject) {
        val journal = meta.optJSONObject("transaction") ?: return
        val before = journal.getJSONObject("before"); val after = journal.getJSONObject("after")
        val rollback = journal.getBoolean("rollback")
        val prior = if (rollback) workDir(dir,meta) else File(dir,"backup")
        val failed = org.json.JSONArray()
        before.keys().asSequence().forEach { path ->
            try {
                val file = targetFile(meta,path)
                val current = digest(file)
                if (current != before.getString(path)) {
                    check(current == after.getString(path)) { "文件已另存" }
                    restoreFile(file,File(prior,path),before.getString(path))
                }
            } catch (_: Exception) { failed.put(path) }
        }
        if (failed.length() > 0) meta.put("state","RECOVERY_REQUIRED").put("recoveryFailed",failed)
        else {
            meta.remove("transaction"); meta.remove("recoveryFailed")
            meta.put("state",if (rollback) STATE_APPLIED else STATE_OPEN)
        }
        meta.put("pendingApproval",false)
        writeMeta(dir,meta)
    }

    private fun summary(dir: File): Workspace {
        val meta = readMeta(dir)
        val paths = if (meta.has("cancelNote")) emptyList() else changes(dir,meta)
        val applied = meta.optString("state") == STATE_APPLIED
        val backed = applied && paths.all { path ->
            val old = meta.getJSONObject("originalHashes").optString(path,MISSING)
            old == MISSING || digest(File(dir,"backup/$path")) == old
        }
        return Workspace(meta.getString("id"), entryPathOf(meta).ifBlank { meta.getString("targetPath") },
            meta.getLong("createdAt"),meta.getLong("updatedAt"),meta.getString("state"),
            meta.optBoolean("pendingApproval"),paths.size,revision(meta),paths,backed,meta.has("cancelNote"),
            meta.optJSONArray("recoveryFailed")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty())
    }

    private fun changes(dir: File, meta: JSONObject): List<String> {
        val original = meta.getJSONObject("originalHashes")
        val work = workDir(dir,meta)
        check(work.isDirectory && baseDir(dir,meta).isDirectory) { "快照目录不完整，已阻止应用" }
        val actual = files(work).associateWith { digest(File(work,it)) }
        meta.optJSONObject("workHashes")?.let { expected ->
            check(expected.length() == actual.size && actual.all { expected.optString(it.key) == it.value }) {
                "暂存文件缺失或已变化，请重新打开工作区"
            }
        }
        return (original.keys().asSequence().toList() + actual.keys).toSortedSet().filter { path ->
            original.optString(path,MISSING) != (actual[path] ?: MISSING)
        }
    }

    private fun changedCount(dir: File) = changes(dir,readMeta(dir)).size
    private fun workDir(dir: File, meta: JSONObject) = File(dir,meta.optString("workDir","work"))
    private fun baseDir(dir: File, meta: JSONObject) = File(dir,meta.optString("baseDir","base"))
    private fun revision(meta: JSONObject) = meta.optString("stagedRevision").ifBlank {
        meta.getString("id")+"-"+meta.getLong("updatedAt")
    }
    private fun checked(dir: File, expected: String?): JSONObject = readMeta(dir).also {
        check(expected == null || expected == revision(it)) { "STAGED_REVISION_CONFLICT 请重新审阅 ${revision(it)}" }
    }
    internal fun cancelChecked(id: String, expected: String?): Workspace = locked {
        checked(workspaceDir(id),expected)
        cancel(id)
    }
    private val rootKey by lazy { sha256(scriptRoot.canonicalPath.toByteArray()) }

    private inline fun <T> locked(block: () -> T): T {
        if (Thread.holdsLock(gate)) return block()
        return synchronized(gate) {
            root.mkdirs()
            java.io.RandomAccessFile(File(root,".lock"),"rw").use { file ->
                file.channel.lock().use { block() }
            }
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
    private fun readMeta(dir: File): JSONObject {
        val meta = JSONObject(File(dir,META).readText())
        require(meta.optString("operationRoot") == rootKey) { "工作区所属操作目录不同" }
        if (meta.has("transaction") && meta.optString("state") != "RECOVERY_REQUIRED") recover(dir,meta)
        return meta
    }
    private fun writeMeta(dir: File, json: JSONObject) {
        dir.mkdirs()
        json.put("operationRoot",rootKey)
        if (!json.has("stagedRevision")) json.put("stagedRevision",revision(json))
        atomicWrite(File(dir,META),json.toString().toByteArray())
    }
    private fun atomicWrite(file: File, bytes: ByteArray) {
        val temp = File.createTempFile(".ws-",".tmp",file.parentFile)
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            McpStagingFile.replace(temp,file)
        } finally { if (temp.exists()) temp.delete() }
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
        private val gate = Any()
        /** cleanupPolicy 默认保留最近 20 个工作区，避免一次清空。 */
        internal const val DEFAULT_CLEANUP_KEEP_LATEST = 20
        /** cleanup 返回的明细上限（计数仍是完整值）。 */
        private const val CLEANUP_ITEM_LIMIT = 100
        /** 脚本工作区默认归本机 MCP 宿主；其它 owner 视为未知并保护。 */
        private val KNOWN_WORKSPACE_OWNERS = setOf("mcp-host", "local", "script-host")
        private val TEXT_EXTENSIONS = setOf("js", "mjs", "cjs", "json", "txt", "md", "xml", "css", "html")
        private fun sha256(bytes: ByteArray) = ToolkitIo.version(bytes)
    }
}
