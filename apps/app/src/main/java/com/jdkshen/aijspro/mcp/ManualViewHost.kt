package com.jdkshen.aijspro.mcp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.google.gson.JsonObject
import com.jdkshen.aijspro.external.HostScripts
import com.jdkshen.aijspro.flutterpoc.PocProjectEntry
import com.jdkshen.aijspro.model.script.WorkspaceScriptSource
import com.jdkshen.runtime.contract.RunRequest
import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.execution.ScriptExecution
import com.stardust.autojs.execution.ScriptExecutionListener
import com.stardust.autojs.runtime.exception.ScriptInterruptedException
import com.stardust.autojs.script.JavaScriptSource
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Local UI entry point. No network listener or MCP filesystem grant is required. */
object ManualViewHost {
    private const val TAG = "ManualViewHost"
    private val attaching = AtomicBoolean()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @JvmStatic @JvmOverloads
    fun launch(context: Context, file: File, origin: RunRequest.Origin = RunRequest.Origin.FILE) {
        val app = context.applicationContext
        if (!attaching.compareAndSet(false, true)) {
            message(app, "正在打开托管窗口，请稍候")
            return
        }
        val progress = Runnable { message(app, "正在托管 " + file.name) }
        main.postDelayed(progress, 600)
        Thread({
            try {
                val entry = resolve(file)
                val source = WorkspaceScriptSource.create(entry) as JavaScriptSource
                val config = ExecutionConfig(workingDirectory = entry.parentFile!!.path)
                PocProjectEntry.configure(entry, source, config)
                val engine = McpEngines.actual(source)
                McpViewHostLaunch.checkSource(engine,
                    source.executionMode and JavaScriptSource.EXECUTION_MODE_UI != 0)
                check(HostScripts.isAvailable()) { "当前版本未启用隔离脚本宿主" }
                if (!Settings.canDrawOverlays(app)) {
                    requestPermission(app)
                    return@Thread
                }
                val from = if (origin == RunRequest.Origin.FILE && file.isDirectory)
                    RunRequest.Origin.PROJECT else origin
                val request = RunRequest(entry.path, from, engine)
                val bridge = McpViewHostBridge(app, app.filesDir, app.cacheDir)
                var execution: ScriptExecution? = null
                val listener = Observer(app)
                val target = attach { args ->
                    bridge.call(args, { _, ticket ->
                        check(execution == null) { "已提交托管运行" }
                        config.setArgument("viewhost_headless", "1")
                        config.setArgument("aijs_viewhost_ticket", ticket)
                        config.forwardRun(request)
                        execution = HostScripts.execute(app, source, listener, config)
                        ToolkitIo.json("executionId" to request.runId, "engine" to engine, "status" to "QUEUED")
                    }, { id ->
                        val own = execution
                        if (own == null || id != request.runId) false
                        else { own.engine.forceStop(); true }
                    })
                }
                Log.i(TAG, "hosted origin=$from engine=$engine target=$target")
            } catch (e: Exception) {
                Log.w(TAG, "托管运行失败", e)
                message(app, "托管失败 · " + (e.message ?: "请查看运行日志"))
            } finally {
                main.removeCallbacks(progress)
                attaching.set(false)
            }
        }, "manual-viewhost-launch").start()
    }

    internal fun resolve(file: File): File {
        val input = file.canonicalFile
        val entry = if (input.isDirectory) {
            val manifest = File(input, "project.json")
            require(manifest.isFile && manifest.length() <= 2L * 1024 * 1024) { "缺少有效的 project.json" }
            PocProjectEntry.resolve(input, JSONObject(manifest.readText().removePrefix("\uFEFF"))).also {
                require(it.path.startsWith(input.path + File.separator)) { "项目入口不能位于项目目录外" }
            }
        } else input
        require(entry.isFile && entry.canRead()) { "找不到可读取的脚本文件" }
        require(WorkspaceScriptSource.extension(entry) in setOf("js", "mjs")) { "请选择 .js 或 .mjs 界面脚本" }
        return entry
    }

    /** start reuses a live controller. Pin its generation so a closing window cannot
     * redirect our click into its replacement. No fallback to ordinary execution. */
    internal fun attach(call: (JsonObject) -> JsonObject): String {
        val session = confirmed(call(ToolkitIo.json("action" to "start")))
        val id = session.get("sessionId")?.asString
        val generation = session.get("generation")?.asString
        check(session.get("active")?.asBoolean == true && !id.isNullOrBlank() && !generation.isNullOrBlank()) {
            "托管窗口尚未就绪"
        }
        // The launch callback already owns the resolved File. Never forward a local
        // absolute path through the network-facing .js path contract.
        val result = confirmed(call(ToolkitIo.json("action" to "launch", "sessionId" to id,
            "generation" to generation, "path" to "entry.js")))
        val target = result.get("targetId")?.asString
        check(result.get("hosted")?.asBoolean == true && !target.isNullOrBlank()) { "未确认脚本界面已挂载" }
        return target
    }

    private fun confirmed(response: JsonObject): JsonObject {
        val error = response.getAsJsonObject("error")
        if (response.get("ok")?.asBoolean != true || McpViewHostProtocol.hasUnknownOutcome(response)) {
            val reason = when (error?.get("code")?.asString) {
                "SERVICE_CLOSING" -> "托管窗口正在关闭，请先完成清理"
                "VERSION_MISMATCH" -> "请先关闭旧版托管窗口"
                "SESSION_MISMATCH", "GENERATION_MISMATCH" -> "托管窗口已切换，请重试"
                "VIEWHOST_BUSY" -> "托管窗口繁忙，请稍后重试"
                else -> if (McpViewHostProtocol.hasUnknownOutcome(response)) "未确认挂载结果，请检查运行任务"
                    else error?.get("message")?.asString ?: "窗口未就绪，请查看运行日志"
            }
            throw IllegalStateException(reason)
        }
        return checkNotNull(response.getAsJsonObject("data")) { "托管窗口未返回状态" }
    }

    private class Observer(private val app: Context) : ScriptExecutionListener {
        override fun onStart(execution: ScriptExecution) = Unit
        override fun onSuccess(execution: ScriptExecution, result: Any?) = Unit
        override fun onException(execution: ScriptExecution, error: Throwable) {
            if (ScriptInterruptedException.causedByInterrupted(error)) return
            Log.w(TAG, "托管脚本异常", error)
            message(app, "脚本异常 · " + (error.message ?: "请查看运行日志"))
        }
    }

    private fun requestPermission(app: Context) {
        message(app, "请允许显示悬浮窗，然后重新选择托管运行")
        main.post {
            runCatching {
                app.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Log.w(TAG, "请手动开启悬浮窗权限", it) }
        }
    }

    private fun message(app: Context, text: String) {
        main.post { Toast.makeText(app, text.take(130), Toast.LENGTH_SHORT).show() }
    }
}
