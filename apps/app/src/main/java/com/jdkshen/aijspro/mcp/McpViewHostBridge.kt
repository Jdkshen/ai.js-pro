package com.jdkshen.aijspro.mcp

import android.content.Context
import android.os.Looper
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jdkshen.aijspro.external.HostScripts
import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.execution.ScriptExecution
import com.stardust.autojs.execution.ScriptExecutionListener
import com.stardust.autojs.script.StringScriptSource
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/** MCP carries JSON through the existing script host. Real Views never cross Binder. */
internal class McpViewHostBridge(private val context: Context, private val root: File, private val toolkitStore: File) {
    private val lock = ReentrantLock()
    private val ownerId = UUID.randomUUID().toString()
    @Volatile private var stopped = false
    private val ownedSessions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var installed: File? = null

    fun call(args: JsonObject): JsonObject {
        check(Looper.myLooper() != Looper.getMainLooper()) { "ViewHost 等待不能运行在 UI 线程" }
        check(!stopped) { "MCP ViewHost 桥已关闭" }
        check(com.jdkshen.aijspro.BuildConfig.RHINO_COMPAT) { "ViewHost 当前需要 compat 版 Rhino / :script，不支持 lite" }
        val request = McpViewHostProtocol.parse(args)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
        if (!lock.tryLock(request.timeoutMillis, TimeUnit.MILLISECONDS)) throw ToolkitException("VIEWHOST_BUSY", "ViewHost 正在处理另一请求")
        try {
            check(!stopped) { "MCP ViewHost 桥已关闭" }
            val directory = installAssets()
            val organized = if (request.action == "snap") prepareSnapshot(request) else null
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs < 100) throw ToolkitException("VIEWHOST_TIMEOUT", "等待期间请求超时，尚未发送到脚本宿主")
            // A start with no explicit session reserves its request UUID. Keep the candidate
            // even on an unknown outcome, so teardown can close precisely that late start.
            val candidate = if (request.action == "start") request.sessionId ?: request.body.get("requestId").asString else null
            val alreadyOwned = candidate != null && !ownedSessions.add(candidate)
            request.body.addProperty("assetVersion", directory.name)
            request.body.addProperty("ownerId", ownerId)
            request.body.addProperty("timeoutMs", remainingMs)
            request.body.addProperty("deadlineMs", System.currentTimeMillis() + remainingMs)
            val response = execute(directory, request.body, remainingMs + 1500)
            val data = response.getAsJsonObject("data")
            if (response.get("ok")?.asBoolean == true && data != null) {
                if (request.action == "start") {
                    if (data.get("created")?.asBoolean == true) data.get("sessionId")?.asString?.let { ownedSessions.add(it) }
                    else if (candidate != null && !alreadyOwned) ownedSessions.remove(candidate)
                }
                if (request.action == "close" && data.get("active")?.asBoolean == false)
                    request.sessionId?.let { ownedSessions.remove(it) }
            }
            if (organized != null && data != null) data.add("organized", organized)
            if (candidate != null && !alreadyOwned && response.get("ok")?.asBoolean == false && !McpViewHostProtocol.hasUnknownOutcome(response))
                ownedSessions.remove(candidate)
            return response
        } finally { lock.unlock() }
    }

    /** Service teardown must not block Android's main thread or stop unrelated engines. */
    fun closeAsync() {
        stopped = true
        Thread({
            if (!lock.tryLock(35, TimeUnit.SECONDS)) { Log.w("McpViewHost", "清理等待超时；还原结果未知"); return@Thread }
            try {
                val directory = installed ?: return@Thread
                for (session in ownedSessions.toList()) {
                    val deadline = System.currentTimeMillis() + 17000
                    var result: JsonObject
                    do {
                        val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(500)
                        val clientTimeout = minOf(10000, remaining - 300).coerceAtLeast(100)
                        val command = ToolkitIo.json("action" to "close", "sessionId" to session,
                            "requestId" to UUID.randomUUID().toString(), "params" to JsonObject(),
                            "timeoutMs" to clientTimeout, "deadlineMs" to System.currentTimeMillis() + clientTimeout,
                            "assetVersion" to directory.name,
                            "ownerId" to ownerId, "ownerOnly" to true)
                        result = execute(directory, command, clientTimeout + 500)
                        val code = result.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.get("code")?.asString
                        val pending = McpViewHostProtocol.hasUnknownOutcome(result)
                        if (code != "SERVICE_NOT_READY" && !pending) break
                        Thread.sleep(100)
                    } while (System.currentTimeMillis() < deadline)
                    val code = result.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.get("code")?.asString
                    if ((result.get("ok")?.asBoolean == true && result.get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.get("active")?.asBoolean == false)
                        || code in setOf("SERVICE_NOT_RUNNING", "SESSION_MISMATCH", "OWNER_MISMATCH")) ownedSessions.remove(session)
                    else Log.w("McpViewHost", "ViewHost 还原/关闭未确认：$result")
                }
            } catch (e: Exception) { Log.w("McpViewHost", "ViewHost 清理失败，未停止其他脚本", e) }
            finally { lock.unlock() }
        }, "mcp-viewhost-close").apply { isDaemon = true; start() }
    }

    private fun prepareSnapshot(request: McpViewHostProtocol.Request): JsonObject? {
        val params = request.body.getAsJsonObject("params")
        val name = params.get("path")?.asString ?: "viewhost-${request.body.get("requestId").asString}.png"
        require(!File(name).isAbsolute) { "path 必须相对 MCP 操作目录" }
        val organized = ToolkitOutputOrganizers.forStore(toolkitStore, root).organize(name, true, "viewhost_control.snap")
        val file = File(organized.path).canonicalFile
        require(file.path.startsWith(root.canonicalPath + File.separator)) { "path 超出 MCP 操作目录" }
        require(!file.exists()) { "snap 不覆盖已有文件，请更换 path" }
        require(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "无法创建输出目录" }
        params.addProperty("path", file.path)
        return organized.organized
    }

    private fun installAssets(): File {
        installed?.let { return it }
        val entries = (listOf("client.js") + listOf("viewhost.js", "core.js", "host.js", "ui.js", "commands.js", "runtime.js", "ipc.js", "integration.js").map { "lib/$it" })
            .associateWith { context.assets.open("mcp/viewhost/$it").use { input -> input.readBytes() } }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        entries.forEach { (name, bytes) -> digest.update(name.toByteArray(Charsets.UTF_8)); digest.update(0.toByte()); digest.update(bytes) }
        val version = "v1-" + ToolkitIo.hex(digest.digest()).lowercase().take(16)
        val directory = File(context.filesDir, "mcp-viewhost/$version")
        val library = File(directory, "lib")
        check(library.isDirectory || library.mkdirs()) { "无法准备 ViewHost 内置资源" }
        entries.forEach { (name, bytes) ->
            val file = File(directory, name)
            if (!file.isFile || !file.readBytes().contentEquals(bytes)) {
                val temp = File.createTempFile(".${file.name}-", ".tmp", file.parentFile)
                try { temp.writeBytes(bytes); check(temp.renameTo(file)) { "无法安装 ViewHost 资源 $name" } }
                finally { temp.delete() }
            }
        }
        return directory.also { installed = it }
    }

    private fun execute(directory: File, request: JsonObject, timeoutMillis: Long): JsonObject {
        val reply = File(directory, "reply-${UUID.randomUUID()}.json")
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        // HostScripts caps returned result strings at 4096 chars. A unique private reply avoids
        // truncating node trees; it is removed after the terminal callback, including late timeouts.
        val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
        val source = McpEngines.directive("rhino") + "\n" +
            "var response=require(${com.google.gson.JsonPrimitive(File(directory, "client.js").path)}).control($request);\n" +
            "files.write(${com.google.gson.JsonPrimitive(reply.path)},JSON.stringify(response));\n'viewhost-reply-ready';"
        try {
            HostScripts.execute(context.applicationContext,
                StringScriptSource("mcp-viewhost-${UUID.randomUUID()}", source), object : ScriptExecutionListener {
                    override fun onStart(execution: ScriptExecution) { }
                    override fun onSuccess(execution: ScriptExecution, result: Any?) { done.countDown(); if (abandoned.get()) reply.delete() }
                    override fun onException(execution: ScriptExecution, error: Throwable) { failure.set(error); done.countDown(); if (abandoned.get()) reply.delete() }
                }, ExecutionConfig(workingDirectory = directory.path))
            if (!done.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                abandoned.set(true)
                if (done.count == 0L) reply.delete()
                return ToolkitIo.json("ok" to false, "error" to ToolkitIo.json("code" to "VIEWHOST_TIMEOUT",
                    "message" to "等待 ViewHost 超时；操作可能已经执行，请通过 state 查询后再决定是否重试"), "unknownOutcome" to true,
                    "requestId" to request.get("requestId"), "sessionId" to request.get("sessionId"))
            }
            failure.get()?.let { throw ToolkitException("VIEWHOST_SCRIPT_FAILED", "ViewHost 适配脚本失败：${it.localizedMessage}") }
            check(reply.isFile && reply.length() in 1..(1024 * 1024)) { "ViewHost 未生成有效回复，不能视为成功" }
            return JsonParser().parse(reply.readText(Charsets.UTF_8)).asJsonObject
        } catch (e: InterruptedException) {
            abandoned.set(true)
            Thread.currentThread().interrupt()
            throw ToolkitException("VIEWHOST_INTERRUPTED", "ViewHost 等待被中断，操作结果未知，请读取 state")
        } finally { if (done.count == 0L) reply.delete() }
    }
}
