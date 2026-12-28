package com.jdkshen.aijspro.mcp

import android.content.Context
import android.content.IntentFilter
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jdkshen.aijspro.external.HostScripts
import com.jdkshen.aijspro.vd.VdHost
import com.jdkshen.aijspro.vd.VdScriptLauncher
import com.jdkshen.aijspro.vd.VdScriptTasks
import com.jdkshen.runtime.contract.RunRequest
import com.stardust.autojs.execution.ScriptExecution
import com.stardust.autojs.execution.ScriptExecutionListener
import com.stardust.autojs.runtime.api.ShizukuShell
import org.json.JSONArray
import java.io.File

/** executionId is local to MCP. A display-scoped runId can also identify a run from the phone. */
internal object McpVdScript {
    class Launch(val displayId: Int, val job: VdScriptLauncher.Prepared, private val showPreview: Boolean = false) {
        private val result = VdScriptLauncher.Result(displayId, job.isUi)

        fun observe(owner: ScriptExecutionListener) = object : ScriptExecutionListener {
            override fun onStart(execution: ScriptExecution) {
                owner.onStart(execution)
                result.onStart(execution)
            }
            override fun onSuccess(execution: ScriptExecution, value: Any?) {
                try { owner.onSuccess(execution, value) } finally { result.onSuccess(execution, value) }
            }
            override fun onException(execution: ScriptExecution, error: Throwable) {
                try { owner.onException(execution, error) } finally { result.onException(execution, error) }
            }
        }

        fun run(context: Context, submit: () -> JsonObject, state: (String) -> String?, stop: (String) -> Boolean): JsonObject {
            val app = context.applicationContext
            check(Looper.myLooper() != Looper.getMainLooper()) { "请在工作线程执行 vdscript" }
            check(HostScripts.isAvailable()) { "当前版本未启用隔离脚本宿主" }
            val display = checkNotNull(job.config.uiDisplay)
            display.checkAvailable(app)
            if (job.isUi) ContextCompat.registerReceiver(app, result, IntentFilter(display.action(app)),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            try {
                // An explicit request is checked before submission so a failed show cannot duplicate a script.
                val preview = if (!showPreview) null else McpVdTool.call(ToolkitIo.json(
                    "op" to "vdfloat", "displayId" to displayId, "mode" to "show")).also {
                    if (it["ok"]?.asBoolean != true) throw ToolkitException(
                        it["code"]?.asString ?: "VD_FLOAT_UNAVAILABLE",
                        it["error"]?.asString ?: "小窗未打开，未提交脚本")
                    // A visible preview for a sibling display cannot authorize this launch.
                    checkScreen(displayId, it)
                }
                // Never wait for a JS callback under the VD lifecycle lock. The last screen check
                // and the actual submit are one critical section with vdstop though: after an
                // explicit stop has returned, a late launch fails that check instead of submitting.
                val (ticket, record) = McpVdScriptGate.launch(
                    displayId, { VdHost.statusForDisplay(displayId) }, submit)
                return try {
                    confirm(record, displayId, job.isUi, result::await,
                        { VdHost.statusForDisplay(displayId) }, state, stop, ticket).apply {
                        if (preview != null) add("preview", preview)
                    }
                } finally {
                    McpVdScriptGate.release(ticket)
                }
            } finally {
                if (job.isUi) app.unregisterReceiver(result)
            }
        }
    }

    fun matches(args: JsonObject): Boolean = args["op"]?.let {
        it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.trim().equals("vdscript", true)
    } == true

    fun taskOperation(args: JsonObject): Boolean = args["op"]?.let {
        it.isJsonPrimitive && it.asJsonPrimitive.isString && when (it.asString.trim().lowercase()) {
            "vdscripts", "vdscriptstop" -> true
            else -> false
        }
    } == true

    private fun positiveDisplayId(args: JsonObject): Int? =
        args["displayId"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.takeIf { it.length <= 64 }
            ?.let { runCatching { it.toBigDecimal().intValueExact() }.getOrNull() }?.takeIf { it > 0 }

    /** Serialize with screen replacement, but never wait here for the script's final callback. */
    fun tasks(
        args: JsonObject, admit: () -> Unit,
        authorized: () -> Boolean = { ShizukuShell.hasPermission() },
        screen: () -> JsonObject = { VdHost.statusForDisplay(requireNotNull(positiveDisplayId(args))) },
        source: () -> JSONArray = {
            if (!HostScripts.isAvailable()) throw ToolkitException("VD_HOST_UNAVAILABLE", "未启用隔离脚本宿主")
            HostScripts.runningNotificationTasks()
        },
        stop: (String) -> Boolean = HostScripts::stopNotificationTask,
        accepted: (Int, String) -> Unit = { _, _ -> },
    ): JsonObject {
        if (!taskOperation(args)) throw McpToolArgException("请选择 vdscripts 或 vdscriptstop")
        val op = args["op"].asString.trim().lowercase()
        val stopping = op == "vdscriptstop"
        val fields = if (stopping) setOf("op", "displayId", "runId") else setOf("op", "displayId")
        if (!fields.containsAll(args.keySet())) throw McpToolArgException("$op 只接受 ${fields.joinToString("、")}")
        val display = positiveDisplayId(args) ?: throw McpToolArgException("$op 需要 vdstatus 返回的正整数 displayId")
        val runId = if (!stopping) null else args["runId"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeIf { it.length in 1..128 && it.trim() == it && it.isNotBlank() }
            ?: throw McpToolArgException("vdscriptstop 需要 vdscripts 返回的 runId")
        return McpVdTool.withDisplayLifecycle {
            admit()
            if (!authorized()) throw ToolkitException("VD_SHIZUKU_UNAVAILABLE", "请启动所选的内置 ADB 或已授权的外部 Shizuku")
            checkScreen(display, screen())
            val reply = ToolkitIo.json("op" to op, "displayId" to display, "ok" to true)
            if (runId == null) {
                val scripts = JsonArray()
                for (row in VdScriptTasks.list(display, source)) {
                    // Build a public view explicitly. Host task tokens must never leave this process.
                    scripts.add(ToolkitIo.json("runId" to row.id, "name" to row.name, "engine" to row.engine,
                        "stopping" to row.stopping, "startedAt" to row.startedAt))
                }
                reply.add("scripts", scripts)
                reply.addProperty("count", scripts.size())
            } else {
                // The host checks the display and exact token again for this specific request.
                val error = VdScriptTasks.request(display, runId, source) { token ->
                    admit()
                    stop(token)
                }
                reply.addProperty("runId", runId)
                reply.addProperty("stopRequested", error == null)
                if (error == null) {
                    accepted(display, runId)
                    reply.addProperty("status", "STOPPING")
                } else {
                    reply.addProperty("ok", false)
                    reply.addProperty("code", "VD_SCRIPT_STOP_REJECTED")
                    reply.addProperty("error", error)
                }
            }
            reply
        }
    }

    fun parse(root: File, args: JsonObject): Pair<File, Int> {
        val extra = args.keySet() - setOf("op", "path", "displayId", "showPreview")
        if (extra.isNotEmpty()) throw McpToolArgException("vdscript 只接受 op、path、displayId、showPreview")
        if (args.has("showPreview") && !(args["showPreview"].isJsonPrimitive && args["showPreview"].asJsonPrimitive.isBoolean))
            throw McpToolArgException("showPreview 需要布尔值")
        val path = args["path"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeUnless { it.isBlank() } ?: throw McpToolArgException("vdscript 需要脚本或项目 path")
        val id = positiveDisplayId(args) ?: throw McpToolArgException("vdscript 需要 vdstatus 返回的正整数 displayId")
        return scriptFile(root, path) to id
    }

    internal fun scriptFile(root: File, path: String): File {
        val file = McpPathRules.resolve(root, path)
        if (file.isDirectory) {
            ensureContained(root, file)
            val manifest = McpPathRules.resolve(file, "project.json")
            require(manifest.isFile) { "请选择含 project.json 的项目目录" }
            ensureContained(file, manifest)
        } else require(file.isFile && file.extension.lowercase() in setOf("js", "mjs")) {
            "请选择操作目录内的 .js、.mjs 文件或项目目录"
        }
        if (file.isFile) ensureContained(root, file)
        return file
    }

    // Windows File.canonicalFile may retain symlinks. Resolve real paths at both the workspace and
    // project boundaries so a manifest, nested directory or script cannot escape the selected root.
    internal fun ensureContained(root: File, target: File) {
        require(target.toPath().toRealPath().startsWith(root.toPath().toRealPath())) { "路径超出允许目录" }
    }

    fun prepare(root: File, args: JsonObject): Launch {
        val (file, displayId) = parse(root, args)
        checkScreen(displayId, VdHost.statusForDisplay(displayId))
        val entry = ManualViewHost.resolve(file)
        val boundary = if (file.isDirectory) file else root
        ensureContained(boundary, entry)
        val job = VdScriptLauncher.prepare(entry.path, displayId, RunRequest.Origin.MCP)
        // A directly selected nested entry may have inherited a project root above the MCP workspace.
        ensureContained(boundary, McpPathRules.resolve(root, job.request.entry))
        ensureContained(root, McpPathRules.resolve(root, job.config.workingDirectory))
        return Launch(displayId, job, args["showPreview"]?.asBoolean == true)
    }

    internal fun checkScreen(id: Int, screen: JsonObject) {
        val ok = screen["ok"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        if (id <= 0 || ok != true || positiveDisplayId(screen) != id) {
            throw ToolkitException("VD_DISPLAY_CHANGED", screen["error"]?.asString?.take(240)
                ?: "虚拟屏已关闭或已变化，请重新读取 vdstatus", "displayId")
        }
    }

    /** During an attach wait, stop only this execution on failure. Stop acceptance is not a terminal state. */
    internal fun confirm(record: JsonObject, displayId: Int, ui: Boolean, await: () -> String,
                         screen: () -> JsonObject, state: (String) -> String?, stop: (String) -> Boolean,
                         ticket: McpVdScriptGate.Ticket? = null): JsonObject {
        val id = record["executionId"].asString
        val out = ToolkitIo.json("op" to "vdscript", "displayId" to displayId, "ui" to ui)
        for (key in listOf("executionId", "runId", "engine", "path")) record[key]?.let { out.add(key, it) }
        try {
            val initial = record["status"].asString
            check(initial !in setOf("STOPPING", "STOPPED", "FAILED")) { "脚本启动已中断，查看 get_execution" }
            // A confirmed vdstop advances the generation even if the same id is live again.
            if (ticket != null && !McpVdScriptGate.live(ticket))
                throw ToolkitException("VD_DISPLAY_CHANGED", "虚拟屏已关闭或已变化，请重新读取 vdstatus", "displayId")
            val status = await()
            if (ticket != null && !McpVdScriptGate.live(ticket))
                throw ToolkitException("VD_DISPLAY_CHANGED", "虚拟屏已关闭或已变化，请重新读取 vdstatus", "displayId")
            checkScreen(displayId, screen())
            val current = state(id) ?: error("任务记录已失效，请刷新执行列表")
            check(current == "RUNNING" || current == "SUCCEEDED") { "脚本未正常启动，查看 get_execution" }
            check(if (ui) status == "ATTACHED" else status == "STARTED" || status == "COMPLETED") {
                "未确认脚本启动"
            }
            out.addProperty("ok", true)
            out.addProperty("status", if (!ui && current == "SUCCEEDED") "COMPLETED" else status)
            out.addProperty("executionStatus", current)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            out.addProperty("ok", false)
            out.addProperty("code", (e as? ToolkitException)?.code ?: "VD_SCRIPT_LAUNCH_FAILED")
            out.addProperty("error", e.message?.take(260) ?: "虚拟屏脚本启动失败")
            out.addProperty("stopRequested", stop(id))
            out.addProperty("executionStatus", state(id) ?: "UNKNOWN")
        }
        return out
    }
}
