package com.jdkshen.aijspro.vd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.core.content.ContextCompat
import com.jdkshen.aijspro.external.HostScripts
import com.jdkshen.aijspro.flutterpoc.PocProjectEntry
import com.jdkshen.aijspro.mcp.ManualViewHost
import com.jdkshen.aijspro.mcp.McpEngines
import com.jdkshen.aijspro.mcp.McpVdScriptGate
import com.jdkshen.aijspro.mcp.McpVdTool
import com.jdkshen.runtime.contract.RunRequest
import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.execution.ScriptExecution
import com.stardust.autojs.execution.ScriptExecutionListener
import com.stardust.autojs.execution.ScriptUiDisplay
import com.stardust.autojs.script.JavaScriptFileSource
import com.stardust.autojs.script.JavaScriptSource
import org.json.JSONObject
import java.io.File
import java.io.StringReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Both local and MCP launches carry an execution-scoped display, never a process default. */
internal object VdScriptLauncher {
    internal class Prepared(val source: JavaScriptSource, val config: ExecutionConfig, val request: RunRequest) {
        val isUi = source.executionMode and JavaScriptSource.EXECUTION_MODE_UI != 0
    }

    internal fun prepare(path: String, displayId: Int, origin: RunRequest.Origin? = null): Prepared {
        require(displayId > 0) { "请先启动虚拟屏" }
        val file = File(path)
        require(file.isAbsolute) { "请选择本地脚本或项目" }
        val entry = ManualViewHost.resolve(file)
        require(entry.length() <= 64L * 1024 * 1024) { "脚本文件过大" }
        // The source checked for UI mode must be the same snapshot that crosses into :script.
        val source = object : JavaScriptFileSource(entry) {
            override fun getScriptReader() = StringReader(script)
        }
        val config = ExecutionConfig(workingDirectory = entry.parentFile!!.path)
        PocProjectEntry.configure(entry, source, config)
        val kind = origin ?: if (file.isDirectory) RunRequest.Origin.PROJECT else RunRequest.Origin.FILE
        val request = RunRequest(entry.path, kind, McpEngines.actual(source))
        config.uiDisplay = ScriptUiDisplay(displayId, request.runId)
        config.forwardRun(request)
        return Prepared(source, config, request)
    }

    /** An engine start is enough for a background script. UI scripts must confirm their own root. */
    internal class Result(private val displayId: Int, private val isUi: Boolean) :
        BroadcastReceiver(), ScriptExecutionListener {
        private val done = CountDownLatch(1)
        private val outcome = AtomicReference<kotlin.Result<String>?>()

        private fun finish(result: kotlin.Result<String>) {
            if (outcome.compareAndSet(null, result)) done.countDown()
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (isUi && intent.getIntExtra("displayId", -1) == displayId) finish(kotlin.Result.success("ATTACHED"))
        }
        override fun onStart(execution: ScriptExecution) {
            if (!isUi) done.countDown()
        }
        override fun onSuccess(execution: ScriptExecution, result: Any?) {
            if (isUi) finish(kotlin.Result.failure(IllegalStateException("脚本结束前未显示界面")))
            else finish(kotlin.Result.success("COMPLETED"))
        }
        override fun onException(execution: ScriptExecution, error: Throwable) =
            finish(kotlin.Result.failure(IllegalStateException(
                error.message?.takeIf { it.isNotBlank() } ?: "脚本启动失败，请查看运行日志", error)))

        fun await(): String {
            check(done.await(10, TimeUnit.SECONDS)) {
                if (isUi) "等待脚本界面超时，请检查系统是否允许在虚拟屏启动应用" else "等待脚本启动超时"
            }
            return outcome.get()?.getOrThrow() ?: "STARTED"
        }
    }

    // A plain script can attach its first dialog after STARTED. Never wait for it or
    // change the launch result. Only the first real view of this run may show a preview.
    private class FirstWindow(val app: Context, val id: Int, val runId: String, val slot: Int) : BroadcastReceiver(), Runnable {
        private val revision = VdFloatingPreview.hiddenRevision(slot)
        private val main = android.os.Handler(Looper.getMainLooper())
        private val listening = java.util.concurrent.atomic.AtomicBoolean(true)

        fun watch(display: ScriptUiDisplay) {
            ContextCompat.registerReceiver(app, this, IntentFilter(display.action(app)),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            main.postDelayed(this, 15_000)
        }

        override fun run() {
            if (listening.getAndSet(false)) {
                main.removeCallbacks(this)
                runCatching { app.unregisterReceiver(this) }
            }
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra("displayId", -1) != id || !listening.get()) return
            run()
            java.util.concurrent.ForkJoinPool.commonPool().execute {
                runCatching {
                    McpVdTool.withDisplayLifecycle {
                        if (revision != VdFloatingPreview.hiddenRevision(slot) || VdFloatingPreview.isRunning(id) ||
                            VdPipActivity.isRunning() || !VdFloatingPreview.available(app) ||
                            VdScriptTasks.list(id).none { it.id == runId && !it.stopping }) return@withDisplayLifecycle
                        val screen = VdHost.statusForDisplay(id)
                        if (screen["ok"]?.asBoolean == true && screen["displayId"]?.asInt == id) {
                            VdFloatingPreview.open(app, id, screen["width"].asInt, screen["height"].asInt, screen["dpi"].asInt)
                        }
                    }
                }.onFailure { android.util.Log.w("VdScript", "Cannot show first script window", it) }
            }
        }
    }

    fun run(context: Context, args: JSONObject, displayId: Int): JSONObject {
        val reply = JSONObject().put("ok", false).put("displayId", displayId)
        try {
            check(Looper.myLooper() != Looper.getMainLooper()) { "请在工作线程启动脚本" }
            val app = context.applicationContext
            val job = prepare(args.optString("path"), displayId)
            val display = checkNotNull(job.config.uiDisplay)
            fun verifyTarget(): Int {
                display.checkAvailable(app)
                val active = VdHost.statusForDisplay(displayId)
                check(active["ok"]?.asBoolean == true && active["displayId"]?.asInt == displayId) {
                    "虚拟屏已变化，请刷新后重试"
                }
                return active["slot"].asInt
            }
            check(HostScripts.isAvailable()) { "当前版本未启用隔离脚本宿主" }
            val result = Result(displayId, job.isUi)
            if (job.isUi) ContextCompat.registerReceiver(app, result, IntentFilter(display.action(app)),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            var first: FirstWindow? = null
            var ticket: McpVdScriptGate.Ticket? = null
            try {
                // The last target check and submission are one critical section with vdstop and
                // MCP vdscript admission; the attach wait below stays outside the lifecycle lock.
                val execution = McpVdTool.withDisplayLifecycle {
                    val slot = verifyTarget()
                    ticket = McpVdScriptGate.admit(displayId)
                    val watch = if (!job.isUi && !VdFloatingPreview.isRunning(displayId) && !VdPipActivity.isRunning()
                        && VdFloatingPreview.available(app)) FirstWindow(app, displayId, job.request.runId, slot) else null
                    first = watch
                    watch?.watch(display)
                    val listener = if (watch == null) result else object : ScriptExecutionListener by result {
                        override fun onSuccess(execution: ScriptExecution, value: Any?) {
                            watch.run()
                            result.onSuccess(execution, value)
                        }
                        override fun onException(execution: ScriptExecution, error: Throwable) {
                            watch.run()
                            result.onException(execution, error)
                        }
                    }
                    HostScripts.execute(app, job.source, listener, job.config)
                }
                reply.put("executionId", job.request.runId).put("engine", job.request.requestedEngine)
                val admitted = checkNotNull(ticket)
                try {
                    check(McpVdScriptGate.live(admitted)) { "虚拟屏已变化，请刷新后重试" }
                    val status = result.await()
                    check(McpVdScriptGate.live(admitted)) { "虚拟屏已变化，请刷新后重试" }
                    verifyTarget()
                    reply.put("status", status).put("ui", job.isUi)
                } catch (e: Exception) {
                    // This handle belongs only to our own execution, even on a concurrent launch.
                    runCatching { execution.engine.forceStop() }
                    throw e
                }
            } catch (error: Exception) {
                first?.run()
                throw error
            } finally {
                if (job.isUi) app.unregisterReceiver(result)
                ticket?.let { McpVdScriptGate.release(it) }
            }
            return reply.put("ok", true)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            return reply.put("error", e.message?.take(260) ?: "脚本启动失败")
        }
    }
}
