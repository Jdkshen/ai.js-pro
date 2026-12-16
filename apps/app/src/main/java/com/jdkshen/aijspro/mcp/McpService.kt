package com.jdkshen.aijspro.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.JsonObject
import com.jdkshen.aijspro.R
import com.jdkshen.aijspro.Pref
import java.io.File
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

class McpService : Service() {
    private var server: McpHttpServer? = null
    private var tools: McpTools? = null
    private lateinit var history: McpHistoryStore
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private var heartbeatRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        history = McpHistoryStore(applicationContext)
        McpStateStore.saveStarting(this)
        startForeground(NOTIFICATION_ID, notification("正在启动本地 MCP"))
        try {
            val router = McpTools(applicationContext, ::record)
            tools = router
            fun dispatch(request: JsonObject, profile: McpDiscoveryProfile): JsonObject? {
                synchronized(events) {
                    requestCount++
                    lastRequestAt = System.currentTimeMillis()
                }
                val method = request.get("method")?.asString.orEmpty()
                val name = if (method == "tools/call") {
                    request.get("params")?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: method
                } else method
                val started = System.nanoTime()
                try {
                    val response = router.handle(request, profile)
                    val failed = response?.has("error") == true ||
                        response?.getAsJsonObject("result")?.get("isError")?.asBoolean == true
                    if (request.has("id")) record("$name · ${if (failed) "调用失败" else "完成"} · ${(System.nanoTime() - started) / 1_000_000} ms")
                    return response
                } catch (error: Exception) {
                    record("$name · 调用失败 · ${(System.nanoTime() - started) / 1_000_000} ms · ${error.localizedMessage}")
                    throw error
                }
            }
            toolCount = router.toolNames().size
            val requestedPort = McpSettings.port(this)
            var startedEndpoint: McpHttpServer? = null
            var boundPort = 0
            var lastFailure: String? = null
            // task-105：对齐 Pro：默认 8765，被占用时 8765..8795 顺延；始终绑 0.0.0.0。
            // dev-1176：用户要求完全免令牌，本机/局域网请求都不再校验 Bearer。
            val portEnd = if (requestedPort in McpSettings.MIN_PORT..McpSettings.MAX_PORT) {
                McpSettings.MAX_PORT
            } else {
                requestedPort
            }
            for (candidate in requestedPort..portEnd) {
                var endpoint: McpHttpServer? = null
                try {
                    endpoint = McpHttpServer("0.0.0.0", candidate, McpSettings.token(this),
                        McpSettings.localCompatibility(this),
                        allowUnauthenticatedLan = McpSettings.allowLanWithoutToken(this),
                        coreHandler = { dispatch(it, McpDiscoveryProfile.CORE) },
                        handler = { dispatch(it, McpDiscoveryProfile.FULL) },
                        pageProvider = {
                            statusPage(router, candidate, true, McpSettings.token(this))
                        })
                    endpoint.start()
                    startedEndpoint = endpoint
                    boundPort = candidate
                    Log.i(LOG_TAG, "C-MCP: bind ok port=" + candidate + " host=0.0.0.0")
                    break
                } catch (bindError: Exception) {
                    lastFailure = bindError.localizedMessage ?: bindError.javaClass.simpleName
                    Log.w(LOG_TAG, "C-MCP: bind failed port=" + candidate + ": " + lastFailure)
                    runCatching { endpoint?.stop() }
                }
            }
            if (startedEndpoint == null) {
                val message = "端口 " + requestedPort + ".." + McpSettings.MAX_PORT + " 均被占用" +
                    (lastFailure?.let { "（" + it + "）" } ?: "")
                lastError = message
                McpStateStore.saveError(this, message)
                record("启动失败 · " + message)
                stopSelf()
                return
            }
            if (boundPort != requestedPort) {
                McpSettings.setPort(this, boundPort)
                record("端口 " + requestedPort + " 被占用，已顺延到 " + boundPort)
            }
            server = startedEndpoint
            activeServer = startedEndpoint
            activeRouter = router
            val localUrl = "http://127.0.0.1:" + boundPort + "/mcp"
            val lanUrl = lanAddress(boundPort)
            listeningPort = boundPort
            McpStateStore.saveRunning(this, boundPort, localUrl, lanUrl, autoStarted)
            running = true
            lastError = null
            // task-118：MCP 由用户手动/自动开启即视为完整授权——不再要求额外打开「编辑/运行授权」开关。
            // dev-1176：按用户要求，网络层也完全免令牌（局域网客户端只需 URL，不再需要 Bearer）。
            allowWrite = true
            allowExecution = true
            startHeartbeat()
            val auto = if (autoStarted) " · 自动" else ""
            autoStarted = false
            record("服务已启动 · 局域网 · 端口 " + boundPort + auto + " · 已授权读写/运行")
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(localUrl))
            Log.i(LOG_TAG, "C-MCP: state=running port=" + boundPort + " localUrl=" + localUrl + " lanUrl=" + lanUrl)
        } catch (error: Exception) {
            lastError = error.localizedMessage ?: "端口启动失败"
            McpStateStore.saveError(this, lastError!!)
            record("启动失败 · " + lastError)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            tools?.beginShutdown()
            McpStateStore.saveStopped(this)
            stopSelf()
            return START_NOT_STICKY
        }
        // task-105：对齐 Pro，进程被系统回收后 START_STICKY 重建服务（onCreate 会重新绑定端口）。
        return START_STICKY
    }

    override fun onDestroy() {
        stopHeartbeat()
        running = false
        listeningPort = 0
        allowWrite = false
        allowExecution = false
        tools?.beginShutdown()
        server?.stop()
        server = null
        activeServer = null
        activeRouter = null
        tools?.stopRuns()
        tools = null
        McpStateStore.saveStopped(this, lastError)
        record(if (autoStopped) "服务已停止 · 自动" else "服务已停止")
        autoStopped = false
        stopForeground(true)
        Log.i(LOG_TAG, "C-MCP: state=stopped")
        super.onDestroy()
    }

    private fun lanAddress(port: Int): String =
        lanAddresses(this, port).firstOrNull().orEmpty()

    private fun startHeartbeat() {
        if (heartbeatRunnable != null) return
        val runnable = object : Runnable {
            override fun run() {
                if (!running) return
                val port = server?.localPort?.takeIf { it > 0 } ?: McpSettings.port(this@McpService)
                val localUrl = "http://127.0.0.1:" + port + "/mcp"
                McpStateStore.saveHeartbeat(this@McpService, port, localUrl, lanAddress(port))
                heartbeatHandler.postDelayed(this, McpStateStore.HEARTBEAT_INTERVAL_MS)
            }
        }
        heartbeatRunnable = runnable
        heartbeatHandler.postDelayed(runnable, McpStateStore.HEARTBEAT_INTERVAL_MS)
    }

    private fun stopHeartbeat() {
        heartbeatRunnable?.let { heartbeatHandler.removeCallbacks(it) }
        heartbeatRunnable = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Synchronized private fun record(message: String) {
        val stamped = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())}  $message"
        events.add(stamped)
        while (events.size > 50) events.removeAt(0)
        val failed = message.contains("失败") || message.contains("异常") || message.contains("failed")
        runCatching {
            history.record("mcp", message.substringBefore(" · "), message, if (failed) "error" else "ok")
        }
    }

    private fun statusPage(tools: McpTools, port: Int, lan: Boolean, token: String): String {
        val names = runCatching { tools.toolNames() }.getOrDefault(emptyList())
        val items = names.joinToString("") { "<li><code>${it.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}</code></li>" }
        val mode = if (lan) "局域网（0.0.0.0）" else "仅本机（127.0.0.1）"
        val tokenHint = "已完全免令牌：本机与局域网客户端都只需填写 URL，无需 Bearer"
        return """<!doctype html>
<html lang="zh-CN">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>AI.js Pro · 脚本 MCP</title></head>
<body style="font-family:system-ui,-apple-system,'Segoe UI',sans-serif;background:#F7F7F7;color:#1F2328;margin:0;padding:28px 20px;">
<div style="max-width:720px;margin:0 auto;">
<h1 style="font-size:22px;margin:0 0 6px;">AI.js Pro · 脚本 MCP</h1>
<p style="color:#57606A;margin:0 0 20px;">Model Context Protocol 端点 — ${if (lan) "0.0.0.0" else "127.0.0.1"}:$port · $mode</p>
<div style="background:#fff;border:1px solid #E1E4E8;border-radius:12px;padding:18px 20px;margin-bottom:16px;">
<p style="margin:0 0 10px;"><strong>服务运行中</strong> · MCP 客户端可连接 <code>/mcp/core</code> 载入常用工具，或连接 <code>/mcp</code> 载入完整工具目录。</p>
<p style="margin:0 0 4px;color:#57606A;">浏览器无法直接“对话”，请使用支持 MCP 的客户端（VS Code / Claude / Codex 等）连接；或在终端验证：</p>
<pre style="background:#1F2328;color:#E6EDF3;border-radius:8px;padding:12px;overflow-x:auto;font-size:12px;line-height:1.6;">curl -X POST http://127.0.0.1:$port/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -H "MCP-Protocol-Version: 2025-06-18" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"browser","version":"1.0"}}}'</pre>
<p style="margin:12px 0 0;color:#57606A;">认证：$tokenHint</p>
</div>
<div style="background:#fff;border:1px solid #E1E4E8;border-radius:12px;padding:18px 20px;">
<p style="margin:0 0 10px;font-weight:600;">可用工具（${names.size}）</p>
<ul style="margin:0;padding-left:20px;columns:2;column-gap:24px;font-size:13px;line-height:1.9;">$items</ul>
</div>
</div>
</body></html>"""
    }

    private fun notification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            // task-105：对齐 Pro：渠道 autojs_mcp / 名称「本地 MCP」/ IMPORTANCE_LOW。
            val channel = NotificationChannel(CHANNEL, "本地 MCP", NotificationManager.IMPORTANCE_LOW).apply {
                description = "AI.js Pro 本地脚本开发连接"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val immutable = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        // task-177：Miuix MCP 页已从构建排除；通知点击改为打开 Flutter 玻璃界面，
        // 用户从设置/抽屉进入 Flutter 的 MCP 页面（DeviceSettingsPage）。
        val glassEntry = Intent()
            .setClassName(this, "com.jdkshen.aijspro.flutterpoc.GlassFlutterActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(this, 11, glassEntry,
            PendingIntent.FLAG_UPDATE_CURRENT or immutable)
        val stop = PendingIntent.getService(this, 12, Intent(this, McpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or immutable)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
            .setContentTitle("AI.js Pro · 本地 MCP")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(content)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        private const val LOG_TAG = "McpService"
        private const val CHANNEL = "autojs_mcp"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.jdkshen.aijspro.mcp.STOP"
        @Volatile var running = false
            private set
        @Volatile var lastError: String? = null
            private set(value) {
                field = value
                lastErrorAt = if (value == null) 0L else System.currentTimeMillis()
            }
        /** lastError 的写入时刻（0=当前无错误）；W4 task-10 C 的自动拉起冷却用它。 */
        @Volatile var lastErrorAt = 0L
            private set
        /** 当前进程内正在监听的实例（onDestroy 清空）；只用于给 get_status.mcp 报监听侧健康。 */
        @Volatile private var activeServer: McpHttpServer? = null
        @Volatile private var activeRouter: McpTools? = null
        @Volatile var allowWrite = false
        @Volatile var allowExecution = false
        @Volatile var requestCount = 0
            private set
        @Volatile var toolCount = 0
            private set
        @Volatile var autoStarted = false   // 本次启动是否为自动触发（App 回前台）
        /** 进程内真实监听端口（0=未监听）；`get_status.mcp.listening` 用它，而不是心跳推断。 */
        @Volatile var listeningPort = 0
            private set
        @Volatile var autoStopped = false   // 本次停止是否为自动触发（退后台超时）
        @Volatile var lastRequestAt = 0L    // 最近一次 MCP 请求时间（用于自动停止感知活跃连接）
        private val events = CopyOnWriteArrayList<String>()

        fun start(context: Context) {
            lastError = null
            val intent = Intent(context.applicationContext, McpService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.applicationContext.startForegroundService(intent)
            else context.applicationContext.startService(intent)
        }
        fun stop(context: Context) {
            activeRouter?.beginShutdown()
            McpStateStore.saveStopped(context)
            context.applicationContext.stopService(Intent(context, McpService::class.java))
        }

        /**
         * W4 task-10 A：给 `get_status.mcp.listener` 用的进程内监听侧健康快照。
         * null = 本进程没有活着的 MCP 服务实例（此时 listening 必为 false）。
         */
        data class ListenerHealth(val alive: Boolean, val failureCount: Int, val lastFailure: String?)

        fun listenerHealth(): ListenerHealth? = activeServer?.let {
            ListenerHealth(it.acceptLoopAlive, it.listenerFailureCount, it.lastListenerFailure)
        }

        /**
         * W4 task-10 C：App 回前台是否允许自动拉起（策略是纯函数 [McpAutoStartPolicy]）。
         * 不再是「失败过就永不再试」——失败后冷却 RETRY_AFTER_MS 再允许，与 recovery 文案一致。
         */
        fun canAutoStart(): Boolean =
            McpAutoStartPolicy.shouldAutoStart(running, lastError, System.currentTimeMillis() - lastErrorAt)

        // task-105：状态以持久化 + 心跳为准（UI 不再只信 running 内存布尔）。
        fun readState(context: Context): McpStateStore.State = McpStateStore.read(context)
        fun isRunningFresh(context: Context): Boolean = McpStateStore.freshRunning(context)
        fun activePort(context: Context): Int =
            readState(context).port.takeIf { it > 0 } ?: McpSettings.port(context)
        fun localAddress(context: Context) = "http://127.0.0.1:" + activePort(context) + "/mcp"
        fun lanAddresses(context: Context): List<String> = lanAddresses(context, activePort(context))
        fun lanAddresses(context: Context, port: Int): List<String> = try {
            // 只收真实 LAN：排除 down/回环、蜂窝、VPN、P2P 和虚拟网卡；优先 WiFi/热点/有线。
            val excludedPrefixes = listOf("rmnet", "ccmni", "p2p", "tun", "dummy")
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { network -> network.isUp && !network.isLoopback }
                .filter { network ->
                    val name = network.name?.lowercase(java.util.Locale.ROOT).orEmpty()
                    excludedPrefixes.none { prefix -> name.startsWith(prefix) }
                }
                .flatMap { network ->
                    val name = network.name?.lowercase(java.util.Locale.ROOT).orEmpty()
                    val preferred = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")
                    Collections.list(network.inetAddresses).mapNotNull { address ->
                        val host = address.hostAddress ?: return@mapNotNull null
                        if (address !is java.net.Inet4Address || address.isLoopbackAddress ||
                            address.isLinkLocalAddress || !address.isSiteLocalAddress) return@mapNotNull null
                        Pair(preferred, host)
                    }
                }
                .sortedWith(compareByDescending<Pair<Boolean, String>> { it.first }.thenBy { it.second })
                .distinctBy { it.second }
                .map { "http://" + it.second + ":" + port + "/mcp" }
        } catch (_: Exception) { emptyList() }
        fun recentEvents(): List<String> = events.toList().takeLast(30).reversed()
        fun history(context: Context): List<McpHistoryStore.Entry> = McpHistoryStore(context).list()
        fun workspaceStore(context: Context): McpWorkspaceStore {
            val scripts = File(Pref.getScriptDirPath()).canonicalFile
            val operation = File(scripts, McpSettings.operationPath(context)).canonicalFile
            require(operation == scripts || operation.path.startsWith(scripts.path + File.separator)) { "操作目录无效" }
            return McpWorkspaceStore(context, operation)
        }
    }
}
