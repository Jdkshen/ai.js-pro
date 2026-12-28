package com.jdkshen.aijspro.mcp

import com.jdkshen.aijspro.vd.VdHost
import com.jdkshen.aijspro.vd.VdFloatingPreview
import com.jdkshen.aijspro.vd.VdPipActivity
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stardust.autojs.runtime.api.ShizukuShell
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * dsh.vd 虚拟屏（127.0.0.1:17801）的 MCP 封装。规格来源：device4 的
 * /storage/emulated/0/脚本/托管工具/dsh-vd-接入说明.md（2026-11-14，dev-1559 实测）。
 *
 * 做成「一个 vd 工具 + op 分发」（与 .4 自己的 MCP_Run 实现同一套设计），而不是 9 个独立工具：
 * 少一半 schema 与注册点，行为与文档 §6 表格一一对应。
 *
 * 边界（照文档 §6/§7，都不伪造）：
 *  · screencap -d 110 不可用，抓帧只能走 GET /shot；帧是二进制 JPEG，只落盘回 path/bytes；
 *  · /uitree 依赖设备无障碍，关闭时返回 {"error":"accessibility off"} 或空数组 => 原样透出；
 *  · /shot 无帧时 503 {"error":"no-frame"} => 原样透出；
 *  · 服务不在（未装/未启动 dsh.vd）=> 明确点名 DHVD_UNAVAILABLE，不吞成笼统 IO 错误。
 */
private fun JsonObject.vdStr(name: String, fallback: String = ""): String {
    val element = get(name) ?: return fallback
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return fallback
    return element.asString
}

private fun JsonObject.vdInt(name: String): Int {
    val element = get(name) ?: throw McpToolArgException("缺少参数：" + name)
    val value = element.takeIf { it.isJsonPrimitive }?.asString?.trim()
    if (value != null && value.length <= 64) {
        runCatching { value.toBigDecimal().intValueExact() }.getOrNull()?.let { return it }
    }
    throw McpToolArgException("参数 $name 必须是 32 位整数")
}

private fun JsonObject.vdIntOr(name: String, fallback: Int): Int =
    if (has(name)) vdInt(name) else fallback

/**
 * 兼容旧版 schema 的 user/display 字符串或空值。实际数值仍需精确转换。
 */
private fun JsonObject.vdIntLoose(name: String, fallback: Int): Int {
    val element = get(name) ?: return fallback
    if (element.isJsonNull) return fallback
    if (!element.isJsonPrimitive) throw McpToolArgException("参数 " + name + " 必须是整数")
    if (element.asJsonPrimitive.isString && element.asString.isBlank()) return fallback
    return vdInt(name)
}

/** 宽松布尔：接受 true/false 与 "true"/"false"（pip 的 on 已踩过「布尔被当字符串回落默认值」这个坑）。 */
private fun JsonObject.vdBool(name: String, fallback: Boolean): Boolean {
    val element = get(name) ?: return fallback
    if (element.isJsonNull) return fallback
    if (element.isJsonPrimitive) {
        val value = element.asJsonPrimitive
        if (value.isBoolean) return value.asBoolean
        if (value.isString) {
            when (value.asString.trim().lowercase()) {
                "true" -> return true
                "false" -> return false
            }
        }
    }
    throw McpToolArgException("参数 $name 必须是布尔值 true/false")
}

object McpVdTool {
    private const val HOST = "127.0.0.1"
    private const val PORT = 17801
    private const val VD2_PORT = 17802
    private const val CONNECT_TIMEOUT_MS = 1500
    private const val READ_TIMEOUT_MS = 8000
    private const val TOKEN_HEADER = "X-VD-Token"
    // vdmulti（am start --user）：am 立即返回，12 秒足够；输出上限与终端探针一致（16 KiB）。
    private const val MULTI_TIMEOUT_MS = 12000
    private const val MULTI_MAX_OUTPUT_BYTES = 16384
    // am 的失败不一定体现在 exitCode（常只在输出里打 "Error: ..."）⇒ 成功判据必须同时看文本，不能只看 exitCode。
    private val AM_ERROR_LINE = Regex("(?m)^[ \\t]*(?:Error|Exception|java\\.lang\\.).*")

    /**
     * The vd2 legacy HTTP port (17802) is reachable from other apps on the device, so the
     * shell service requires its per-service random token. VdHost.httpToken() fetches it
     * over a dedicated AIDL call (never through status()/vdstatus/vdlist JSON). The resolver
     * is a var so the JVM test can supply a token without a live Shizuku service. A null
     * token sends no header (dsh.vd on 17801 does not use one).
     */
    internal var loopbackTokenResolver: () -> String? = {
        runCatching { VdHost.httpToken() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Only our own vd2 port gets the token; dsh.vd (17801) or other services must never see it. */
    internal var loopbackTokenPort: Int = VD2_PORT

    internal class VdResponse(val code: Int, val body: ByteArray, val frameDisposition: String?)

    internal fun request(method: String, path: String, body: String?, port: Int): VdResponse {
        val connection = try {
            (URL("http://" + HOST + ":" + port + path).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Connection", "close")
                if (port == loopbackTokenPort) {
                    val token = runCatching { loopbackTokenResolver() }.getOrNull()
                    if (!token.isNullOrBlank()) setRequestProperty(TOKEN_HEADER, token)
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
        } catch (error: Throwable) {
            throw McpToolArgException("DHVD_UNAVAILABLE：连不上虚拟屏服务（" + HOST + ":" + port + "）：" + error.javaClass.simpleName + "；请先安装并授权 dsh.vd（Shizuku + 无障碍 + 电池优化）")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = try { connection.responseCode } catch (error: Throwable) {
                throw McpToolArgException("DHVD_UNAVAILABLE：dsh.vd 未响应（" + error.javaClass.simpleName + "）；确认服务已启动（GET /status 应返回 rawPing）")
            }
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = if (stream == null) ByteArray(0) else stream.use { input ->
                val out = ByteArrayOutputStream()
                input.copyTo(out)
                out.toByteArray()
            }
            val disposition = connection.getHeaderField("X-VD-Frame-Disposition")
            return VdResponse(code, bytes, disposition)
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(response: VdResponse): JsonObject {
        val text = String(response.body, Charsets.UTF_8)
        val parsed = runCatching { com.google.gson.JsonParser().parse(text) }.getOrNull()
        val result = JsonObject()
        if (parsed == null) {
            result.addProperty("httpStatus", response.code)
            result.addProperty("raw", if (text.length > 4096) text.substring(0, 4096) else text)
            return result
        }
        if (parsed.isJsonObject) {
            parsed.asJsonObject.entrySet().forEach { entry -> result.add(entry.key, entry.value) }
            result.addProperty("httpStatus", response.code)
            return result
        }
        result.addProperty("httpStatus", response.code)
        if (parsed.isJsonArray) {
            result.add("items", parsed.asJsonArray)
            result.addProperty("count", parsed.asJsonArray.size())
            return result
        }
        result.add("value", parsed)
        return result
    }

    private fun get(path: String, port: Int): JsonObject = decode(request("GET", path, null, port))

    private fun post(path: String, payload: JsonObject, port: Int): JsonObject =
        decode(request("POST", path, payload.toString(), port))

    private fun encodeFilter(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private val lifecycle = Any()
    private val launches = Any()
    private val exports = Any()

    // Keep a local screen's ID check and subsequent operation atomic with
    // vdstop, vdstart and PiP resize requests from other callers.
    internal fun <T> withDisplayLifecycle(block: () -> T): T = synchronized(lifecycle) {
        try { block() } finally {
            // After every VD operation, either arm or release the main-process foreground
            // keepalive. It is a no-op when the same state is already in effect.
            runCatching { VdHost.refreshKeepAlive() }
        }
    }

    // JVM regression seams (like loopbackTokenResolver): vdstatus/vdlist normally read
    // VdHost; tests supply the reply and backend readiness without Android or a binder.
    internal var vdStatusReader: () -> JsonObject = { VdHost.statusBinder() }
    internal var vdInventoryReader: () -> JsonObject = { VdHost.listScreens() }

    /**
     * Read-only selected-backend readiness, matching the fields VirtualDisplayControl adds to
     * phone replies. Never binds the service or requests authorization: an ordinary
     * vdstatus/vdlist query must not start Shell. The var lets JVM tests supply it.
     */
    internal var backendSnapshot: () -> JsonObject = { readBackendState() }

    private fun readBackendState(): JsonObject {
        val context = com.stardust.app.GlobalAppContext.get()
        val internal = runCatching { InternalAdbBroker.isSelected(context) }.getOrDefault(false)
        val local = if (internal) runCatching { InternalAdbBroker.status(context) }.getOrNull() else null
        val onDemand = local?.optBoolean("backendOnDemand") == true
        val running = if (internal) local?.optBoolean("active") == true
            else runCatching { ShizukuShell.isExternalAvailable() }.getOrDefault(false)
        val authorized = running && (internal ||
            runCatching { ShizukuShell.hasExternalPermission() }.getOrDefault(false))
        val error = when {
            authorized -> ""
            onDemand && !running -> ""
            internal && local?.optBoolean("starting") == true -> "正在启动内置 ADB，连接后请刷新"
            internal -> "请在连接设置中用终端启动内置 ADB，或通过无线调试配对并启动"
            !running -> "请启动外部 Shizuku，或在连接设置中启动内置 ADB"
            else -> "尚未获得授权，请在 Shizuku 中允许 AI.js Pro"
        }
        return JsonObject().apply {
            addProperty("backendRunning", running)
            addProperty("backendAuthorized", authorized)
            addProperty("backendOnDemand", onDemand)
            addProperty("backendError", error)
        }
    }

    /** Add the backendRunning/backendAuthorized/backendOnDemand/backendError fields to a reply. */
    internal fun withBackendStatus(reply: JsonObject): JsonObject {
        val snapshot = runCatching { backendSnapshot() }.getOrNull() ?: return reply
        return reply.apply {
            for (key in listOf("backendRunning", "backendAuthorized", "backendOnDemand")) {
                snapshot.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.let { add(key, it) }
            }
            snapshot.get("backendError")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.let { add("backendError", it) }
        }
    }

    /**
     * vdstatus on an available backend with no screen is a normal "not started yet" read, so
     * its isError stays suppressed. A missing or unauthorized backend must stay isError and
     * point at backendError, not look like an idle screen.
     */
    internal fun idleVdStatus(args: JsonObject, response: JsonObject): Boolean {
        val op = args.get("op")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (!op.equals("vdstatus", ignoreCase = true)) return false
        val id = response.get("displayId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
        if (id != -1 || response.has("error")) return false
        // Older hosts do not send backend fields; keep their previous idle semantics.
        if (!response.has("backendRunning") && !response.has("backendAuthorized")) return true
        val running = response.get("backendRunning")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
        }?.asBoolean
        val authorized = response.get("backendAuthorized")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
        }?.asBoolean
        if (running == null || authorized == null) return false
        if (authorized) return true
        val onDemand = response.get("backendOnDemand")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
        }?.asBoolean == true
        return onDemand && !running && response.vdStr("backendError").isBlank()
    }

    // Floating previews are per display. Only the system Activity needs exclusivity.
    internal fun previewConflict(displayId: Int, system: Boolean, pipId: Int?, floatingIds: List<Int>): JsonObject? {
        val owner = pipId?.takeIf { it != displayId }
            ?: floatingIds.firstOrNull { system && it != displayId } ?: return null
        return ToolkitIo.json("ok" to false, "code" to "VD_PREVIEW_IN_USE", "previewDisplayId" to owner,
            "error" to "屏号 $owner 的预览与系统画中画互斥。用 vdlist 查看各屏，保留已有预览或先按屏关闭。")
    }

    private fun pip(options: McpVdPipOptions): JsonObject {
        val before = VdHost.statusBinder()
        if (before.has("error")) return before
        val expectedId = before["displayId"].asInt
        val pipId = VdPipActivity.previewDisplayId()
        if (!options.on) return when {
            expectedId > 0 && VdFloatingPreview.isRunning(expectedId) -> VdFloatingPreview.closePreview(expectedId)
            pipId == expectedId -> VdPipActivity.closePreview()
            else -> com.jdkshen.aijspro.vd.VdPipCloseResult.build(false, expectedId.takeIf { it > 0 }, null, before)
        }
        val context = com.stardust.app.GlobalAppContext.get()
        val system = options.fullscreen || options.systemPip || pipId != null ||
            VdPipActivity.isPreviewActive() || !VdFloatingPreview.available(context)
        // Reject conflicts before startSized, especially force:true which can discard a running screen.
        previewConflict(expectedId, system, pipId, VdFloatingPreview.runningDisplayIds())?.let { return it }
        // Ask the service first, even for an already open PiP. Omitted fields inherit live values.
        var screen = VdHost.startSized(options.width, options.height, options.dpi, false)
        if (screen.vdStr("code") == "VD_EXISTS_SIZE_MISMATCH") {
            if (!options.force) return screen.apply {
                addProperty("code", "VD_SIZE_MISMATCH")
                val reason = vdStr("error").replace("VD_EXISTS_SIZE_MISMATCH", "VD_SIZE_MISMATCH")
                addProperty("error", reason)
                addProperty("err", reason)
                addProperty("result", reason)
                addProperty("hint", "省略尺寸可沿用现屏。仅在允许重建并丢失屏内任务时传 force:true。")
            }
            if (VdFloatingPreview.isRunning(expectedId)) {
                val closed = VdFloatingPreview.closePreview(expectedId)
                if (isFailure(closed)) return closed
            }
            if (VdPipActivity.previewDisplayId() == expectedId) {
                val closed = VdPipActivity.closePreview()
                if (isFailure(closed)) return closed
            }
            screen = VdHost.startSized(options.width, options.height, options.dpi, true)
        }
        if (isFailure(screen)) return screen
        if (!system) {
            return openFloating(screen).apply {
                addProperty("resized", screen.get("resized")?.asBoolean == true)
            }
        }
        val displayId = screen["displayId"].asInt
        previewConflict(displayId, true, VdPipActivity.previewDisplayId(), VdFloatingPreview.runningDisplayIds())?.let { return it }
        if (VdFloatingPreview.isRunning(displayId)) {
            val closed = VdFloatingPreview.closePreview(displayId)
            if (isFailure(closed)) return closed
        }
        // The preview is a separate task. Leave the caller's current app underneath it.
        val intent = android.content.Intent(context, VdPipActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(VdPipActivity.EXTRA_W, screen.get("width").asInt)
            .putExtra(VdPipActivity.EXTRA_H, screen.get("height").asInt)
            .putExtra(VdPipActivity.EXTRA_DPI, screen.get("dpi").asInt)
            .putExtra(VdPipActivity.EXTRA_ENTER_PIP, options.enterPip)
        return VdPipActivity.open(context, intent, screen.get("displayId").asInt).apply {
            addProperty("resized", screen.get("resized").asBoolean)
            if (!has("displayId")) add("displayId", screen.get("displayId"))
        }
    }

    private fun openFloating(screen: JsonObject): JsonObject = VdFloatingPreview.open(
        com.stardust.app.GlobalAppContext.get(), screen["displayId"].asInt, screen["width"].asInt,
        screen["height"].asInt, screen["dpi"].asInt)

    internal val floatModes = listOf("show", "tile", "hide", "collapse", "expand", "small", "medium", "large")

    internal fun floatRequest(args: JsonObject): Pair<Int, String> {
        if ((args.keySet() - setOf("op", "displayId", "mode")).isNotEmpty())
            throw McpToolArgException("vdfloat 只接受 displayId、mode")
        val id = args.vdInt("displayId")
        if (id <= 0 || !args["displayId"].asJsonPrimitive.isNumber)
            throw McpToolArgException("请传入 vdstatus 的 displayId")
        val mode = args.vdStr("mode")
        if (mode !in floatModes) throw McpToolArgException("mode 需要 " + floatModes.joinToString(" / "))
        return id to mode
    }

    private fun floating(args: JsonObject): JsonObject {
        val (id, mode) = floatRequest(args)
        val screen = VdHost.statusBinder()
        McpVdScript.checkScreen(id, screen)
        previewConflict(id, false, VdPipActivity.previewDisplayId(), emptyList())?.let { return it }
        if (VdPipActivity.isPreviewActive()) return ToolkitIo.json("ok" to false, "code" to "VD_SYSTEM_PIP_ACTIVE",
            "error" to "请先使用 pip on=false 关闭系统画中画，保留虚拟屏")
        return when (mode) {
            "show" -> openFloating(screen)
            "tile" -> {
                val opened = openFloating(screen)
                if (isFailure(opened)) return opened
                VdFloatingPreview.tile(id).apply {
                    if (!isFailure(this)) {
                        addProperty("tiled", true)
                        addProperty("reusedPreview", opened["reusedPreview"]?.asBoolean == true)
                    }
                }
            }
            "hide" -> VdFloatingPreview.closePreview(id)
            else -> VdFloatingPreview.select(id, mode)
        }
    }

    private fun export(args: JsonObject, grab: Boolean, root: File?, store: File?, downloads: File?): JsonObject {
        val path = args.get("outPath")
        if (path != null && (!path.isJsonPrimitive || !path.asJsonPrimitive.isString)) {
            throw McpToolArgException("outPath 需要文件路径字符串")
        }
        val raw = path?.asString.orEmpty()
        val frame = args.vdBool("includeFrame", false)
        if (grab && raw.isBlank()) return VdHost.grab(frame)
        if (root == null || store == null) throw McpToolArgException("截图需要操作目录")
        fun fail(code: String, message: String) = ToolkitIo.json("ok" to false, "code" to code, "error" to "$code $message")
        return try {
            val output = McpVdOutput(root, store, downloads = downloads)
            val target = output.target(raw)
            val result = savedJpegResult(VdHost.saveJpeg(target.file.absolutePath, frame), "VD_FRAME_WRITE_FAILED")
            if (!isFailure(result)) {
                if (result.vdStr("path") != target.file.absolutePath) return fail("VD_FRAME_WRITE_FAILED", "写入路径不一致")
                output.afterSave(target, result.get("bytes").asLong)
            } else if (result.vdStr("error").contains("VD_FRAME_WRITE_FAILED")) {
                result.addProperty("code", "VD_FRAME_WRITE_FAILED")
            }
            result
        } catch (e: Exception) {
            when (e) {
                is java.io.IOException -> fail("VD_FRAME_WRITE_FAILED", e.message.orEmpty())
                is IllegalArgumentException, is SecurityException ->
                    fail("INVALID_PATH", e.message ?: "无效截图路径")
                else -> throw e
            }
        }
    }

    @JvmOverloads
    fun call(input: JsonObject, root: File? = null, store: File? = null, downloads: File? = null,
             runScript: ((JsonObject) -> JsonObject)? = null): JsonObject {
        // Optional selectors sent as JSON null/blank mean "not provided": drop them once so the
        // strict allowed-key whitelist and every handler see the same arguments.
        val args = withoutAbsentVdSelectors(input)
        val op = args.vdStr("op", "status").trim().lowercase()
        if (op == "vdtriple") return McpVdTriple.fromMcp(args, root, runScript)
        if (args.has("sizes")) throw McpToolArgException("sizes 仅用于 vdtriple")
        // 2026-11-14：支持两种虚拟屏服务 —— dsh.vd 默认 17801、vd2 默认 17802
        val port = args.vdIntOr("port", PORT)
        if (port !in 1..65535) throw McpToolArgException("参数 port 必须在 1..65535")
        val target = McpVdTarget.read(op, args)
        if (op == "vdlist" || op == "vdcompare") {
            val allowed = if (op == "vdlist") setOf("op") else setOf("op", "outPath")
            if (!allowed.containsAll(args.keySet())) throw McpToolArgException("$op 仅接受 ${allowed.joinToString()}")
            if (op == "vdlist") return withDisplayLifecycle { inventory() }
            return synchronized(exports) { McpVdCompare.save(args, root, store, downloads) }
        }
        if (target == null) return external(op, args, port)
        if (op == "vdfps") {
            // Never hold the display lifecycle lock during a SurfaceFlinger dump.
            val bound = withDisplayLifecycle {
                VdHost.withTarget(target.slot, target.displayId) {
                    target.bind(args, vdStatusReader())
                }
            }
            if (isFailure(bound)) return bound
            return com.jdkshen.aijspro.vd.VdFrameSample.read(bound["displayId"].asInt, target.slot)
        }

        // Never hold lifecycle while waiting for a script to attach. The launch/task handlers
        // re-check the exact id after staging, before dispatch, and before returning.
        if (op == "vdscript" || McpVdScript.taskOperation(args)) {
            val run = runScript ?: throw McpToolArgException("$op 需要从 MCP 任务会话启动")
            if (target.slot == null) return run(args)
            val bound = withDisplayLifecycle {
                VdHost.withTarget(target.slot, target.displayId) {
                    target.bind(args, withBackendStatus(vdStatusReader()))
                }
            }
            if (isFailure(bound)) return bound
            return run(bound)
        }

        if (op == "vdmulti") {
            if (args.vdIntLoose("user", DEFAULT_USER) < 0 ||
                args.vdBool("forceStop", false) && !args.vdHasSelector("display"))
                throw McpToolArgException("按虚拟屏启动需要非负 user 且不允许 forceStop")
        }
        // Legacy external displays support explicit positive ids only. Never let a missing
        // selector or display=0 fall through to am start on the main screen.
        if (op == "vdmulti" && args.vdHasSelector("display") && !args.vdHasSelector("displayId") &&
            target.slot == null && !args.vdBool("showPreview", false)) {
            val (id, _) = appTarget(args)
            return withDisplayLifecycle {
                val owned = VdHost.statusForDisplay(id)
                if (owned["ok"]?.asBoolean == true) {
                    VdHost.withTarget(null, id) { launchApp(target.bind(args, owned)) }
                } else {
                    val manager = com.stardust.app.GlobalAppContext.get()
                        .getSystemService(android.hardware.display.DisplayManager::class.java)
                    if (manager?.getDisplay(id) == null) owned
                    else launchApp(args)
                }
            }
        }
        // Slot resolution must be inside the same lock as replacement or shutdown.
        return withDisplayLifecycle {
            VdHost.withTarget(target.slot, target.displayId) {
                val command = if (op == "vdfloat" || op == "vdmulti")
                    target.bind(args, withBackendStatus(vdStatusReader())) else args
                selected(op, command, root, store, downloads).apply {
                    if (!has("slot")) addProperty("slot", VdHost.currentSlot())
                }
            }
        }
    }

    private fun inventory(): JsonObject = withBackendStatus(vdInventoryReader()).apply {
        getAsJsonArray("screens")?.forEach { previewState(it.asJsonObject) }
    }

    private fun previewState(screen: JsonObject): JsonObject = screen.apply {
        val id = get("displayId")?.asInt ?: -1
        val floating = id > 0 && VdFloatingPreview.isPreviewActive(id)
        addProperty("floating", floating)
        addProperty("previewMode", when {
            floating -> "floating"
            id > 0 && VdPipActivity.previewDisplayId() == id && VdPipActivity.isPreviewActive() -> "system"
            else -> "hidden"
        })
        if (floating) {
            addProperty("scale", VdFloatingPreview.scale(id))
            VdFloatingPreview.measuredFps(id)?.let { addProperty("previewFps", it) }
        }
        addProperty("previewOnly", floating && VdFloatingPreview.isPreviewOnly(id))
        addProperty("collapsed", floating && VdFloatingPreview.isCollapsed(id))
    }

    private fun selected(op: String, args: JsonObject, root: File?, store: File?, downloads: File?): JsonObject {
        when (op) {
            "vdfloat" -> return floating(args)
            "pip" -> return pip(McpVdPipOptions.parse(args))
            "vdstart" -> {
                val size = McpVdPipOptions.parse(args)
                if (args.has("refreshRate")) {
                    val rate = args["refreshRate"]
                    if (!rate.isJsonPrimitive || !rate.asJsonPrimitive.isNumber ||
                        args.vdInt("refreshRate") != com.jdkshen.aijspro.vd.IVdVirtualDisplay.GAME_REFRESH_RATE)
                        throw McpToolArgException("refreshRate 只支持整数 30；沿用系统或现屏刷新率时请省略")
                    return VdHost.startGameScreen(size.width, size.height, size.dpi)
                }
                return VdHost.startSized(size.width, size.height, size.dpi, false)
            }
            "vdstop" -> {
                val stopped = VdHost.stop()
                // A confirmed stop invalidates in-flight vdscript tickets for this display.
                if (stopped["ok"]?.asBoolean == true) {
                    stopped["requestedDisplayId"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.asInt?.takeIf { it > 0 }?.let { McpVdScriptGate.stopped(it) }
                }
                return stopped
            }
            "vdmulti" -> return launchApp(args)
            "vdstatus" -> return withBackendStatus(previewState(vdStatusReader())).apply {
                add("systemCheck", vdInventoryReader()["systemCheck"])
            }
            "vdtree" -> return VdTreeActions.tree(args)
            "vdclick" -> return VdTreeActions.click(args)
            "vdgrab", "vdshot" -> return export(args, op == "vdgrab", root, store, downloads)
        }
        val input: (Int) -> JsonObject = when (op) {
            "vdtap" -> {
                val x = args.vdInt("x")
                val y = args.vdInt("y")
                ({ id: Int -> VdHost.tap(x, y, id) })
            }
            "vdswipe" -> {
                val x1 = args.vdInt("x1")
                val y1 = args.vdInt("y1")
                val x2 = args.vdInt("x2")
                val y2 = args.vdInt("y2")
                val duration = args.vdIntOr("ms", 300)
                ({ id: Int -> VdHost.scriptSwipe(id, x1, y1, x2, y2, duration) })
            }
            "vdkey" -> { id -> VdHost.scriptKey(id, args.vdStr("key", "back")) }
            else -> throw McpToolArgException("不支持的虚拟屏操作 $op")
        }
        val live = VdHost.statusBinder()
        if (live.has("error")) return live
        val id = live["displayId"].asInt
        if (id <= 0) return ToolkitIo.json("ok" to false, "code" to "VD_NOT_RUNNING", "error" to "请先启动虚拟屏")
        return input(id).apply { addProperty("displayId", id) }
    }

    private fun launchApp(args: JsonObject): JsonObject {
        val (id, show) = appTarget(args)
        val scoped = args.has("displayId") || show
        val app = if (!args.has("displayId")) args else args.deepCopy().apply {
            addProperty("display", id)
        }
        val ordinary = id > 0 && !app.vdBool("forceStop", false) &&
            app.vdStr("action") in setOf("", "android.intent.action.MAIN")
        val owned = if (ordinary || scoped) {
            val current = VdHost.statusBinder()
            if (scoped) McpVdScript.checkScreen(id, current)
            current.get("ok")?.asBoolean == true && current.get("displayId")?.asInt == id
        } else false
        val preview = if (show) floating(ToolkitIo.json(
            "op" to "vdfloat", "displayId" to id, "mode" to "show")) else null
        if (preview != null && isFailure(preview)) return preview
        return synchronized(launches) {
            vdmulti(app, focusExisting = ordinary && owned, picker = false).apply {
                if (owned) addProperty("displayId", id)
                if (preview != null) add("preview", preview)
            }
        }
    }

    private fun external(op: String, args: JsonObject, port: Int): JsonObject {
        if (op == "status") return get("/status", port)
        if (op == "start") return get("/display/start", port)
        if (op == "stop") return get("/display/stop", port)
        if (op == "a11y" || op == "keepalive/a11y") return get("/keepalive/a11y", port)
        if (op == "battery" || op == "keepalive/battery") return get("/keepalive/battery", port)
        if (op == "apps") {
            val filter = args.vdStr("filter")
            return get(if (filter.isEmpty()) "/apps" else "/apps?filter=" + encodeFilter(filter), port)
        }
        if (op == "uitree") {
            val filter = args.vdStr("filter")
            return get(if (filter.isEmpty()) "/uitree" else "/uitree?filter=" + encodeFilter(filter), port)
        }
        if (op == "shot" || op == "ss") return shot(args.vdStr("outPath"), args.vdIntOr("maxWidth", 0), args.vdIntOr("quality", 85), port)
        if (op == "launch" || op == "appstart") {
            return post("/app/launch", JsonObject().apply { addProperty("package", args.vdStr("package")) }, port)
        }
        if (op == "appstop" || op == "kill") {
            return post("/app/stop", JsonObject().apply { addProperty("package", args.vdStr("package")) }, port)
        }
        if (op == "tap") {
            return post("/input/tap", JsonObject().apply {
                addProperty("x", args.vdInt("x"))
                addProperty("y", args.vdInt("y"))
            }, port)
        }
        if (op == "long") {
            return post("/input/long", JsonObject().apply {
                addProperty("x", args.vdInt("x"))
                addProperty("y", args.vdInt("y"))
                addProperty("ms", args.vdIntOr("ms", 800))
            }, port)
        }
        if (op == "swipe") {
            return post("/input/swipe", JsonObject().apply {
                addProperty("x1", args.vdInt("x1"))
                addProperty("y1", args.vdInt("y1"))
                addProperty("x2", args.vdInt("x2"))
                addProperty("y2", args.vdInt("y2"))
                addProperty("ms", args.vdIntOr("ms", 300))
            }, port)
        }
        if (op == "key") {
            return post("/input/key", JsonObject().apply { addProperty("key", args.vdStr("key", "back")) }, port)
        }
        if (op == "text") {
            return post("/input/text", JsonObject().apply { addProperty("text", args.vdStr("text")) }, port)
        }
        if (op == "uiclick" || op == "click") return post("/ui/click", args.uiPayload(), port)
        if (op == "uisettext" || op == "settext") return post("/ui/settext", args.uiPayload(), port)
        if (op == "uiscroll" || op == "scroll") return post("/ui/scroll", args.uiPayload(), port)
        throw McpToolArgException("不支持的 vd op：" + op + "；可用 status/start/stop/apps/uitree/shot/launch/appstop/tap/long/swipe/key/text/uiclick/uisettext/uiscroll/a11y/battery/vdlist/vdcompare/vdtriple/vdstart/vdstop/vdgrab/vdshot/vdstatus/vdfps/vdtap/vdswipe/vdkey/pip/vdmulti/vdscript/vdscripts/vdscriptstop/vdfloat/vdtree/vdclick")
    }

    /** Keep Binder failures intact and require an actual byte count and output path on success. */
    internal fun savedJpegResult(saved: JsonObject, fallback: String): JsonObject {
        val text = saved.vdStr("result")
        val parts = text.split(" ", limit = 3)
        val bytes = parts.getOrNull(1)?.toIntOrNull()
        val path = parts.getOrNull(2)
        val ok = saved.get("ok")?.asBoolean == true
        if (ok && parts.firstOrNull() == "OK" && bytes != null && bytes > 0 && !path.isNullOrBlank()) {
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("bytes", bytes)
                addProperty("path", path)
                saved.get("frame")?.takeIf { it.isJsonObject }?.let { add("frame", it) }
            }
        }
        val detail = saved.vdStr("error").ifBlank { saved.vdStr("err") }
        val error = detail.ifBlank { if (ok || text.isBlank()) fallback else text }
        return JsonObject().apply { addProperty("ok", false); addProperty("error", error) }
    }

    internal fun isFailure(response: JsonObject): Boolean {
        val ok = response.get("ok")?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
        val status = response.get("httpStatus")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull()
        return (ok?.isBoolean == true && !ok.asBoolean) || (status != null && status !in 200..299) ||
            response.vdStr("error").isNotBlank()
    }

    /* ---------------- 多开（vd 文档 §4.45，device4 实测口径） ---------------- */

    /** displayId is always the current internal screen. Keep display for legacy external displays. */
    internal fun appTarget(args: JsonObject): Pair<Int, Boolean> {
        val legacy = args.vdIntLoose("display", 0)
        if (legacy < 0) throw McpToolArgException("display 必须是非负整数")
        val id = if (args.vdHasSelector("displayId")) {
            val value = args.vdInt("displayId")
            if (value <= 0 || !args["displayId"].asJsonPrimitive.isNumber ||
                (args.vdHasSelector("display") && legacy != value)) throw McpToolArgException("请使用 vdstatus 的正整数 displayId，不能指定不同的 display")
            value
        } else legacy
        val show = args["showPreview"]?.let {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean) throw McpToolArgException("showPreview 需要布尔值")
            it.asBoolean
        } ?: false
        if (show && id <= 0) throw McpToolArgException("显示小窗需要当前虚拟屏 displayId")
        if (args.vdHasSelector("displayId") || show) {
            if (args.vdStr("package").isBlank() && args.vdStr("component").isBlank())
                throw McpToolArgException("vdmulti 需要 package 或 component")
            if (args.vdIntLoose("user", DEFAULT_USER) < 0 || args.vdBool("forceStop", false))
                throw McpToolArgException("按虚拟屏启动需要非负 user 且不允许 forceStop")
        }
        return id to show
    }

    /** The caller holds withDisplayLifecycle across selection and result checks. */
    internal fun resumeOrLaunch(args: JsonObject, plugin: Boolean = false): JsonObject {
        val id = args.vdInt("display")
        return VdHost.withTarget(args["slot"]?.let { args.vdInt("slot") }, id) {
            synchronized(launches) { vdmulti(args, focusExisting = true, plugin = plugin) }
        }
    }

    /**
     * 非主屏首次启动请求独立任务，重复调用优先复用该屏已有的同用户同组件任务。
     * 任务隔离不隔离数据。不同账号的数据仍需不同 Android 用户。
     *
     * 为什么走 ShizukuShell 而不是本对象原来的 request()：request() 只连 dsh.vd 的 HTTP 端口（17801/17802），
     * 没有 shell 通道；而 `am` 只有 shell(2000) 能调，app UID 调不动。这里复用进程内已有的 Shizuku
     * UserService（与 terminal_exec backend=shizuku / shell_rish 同一实现），
     * **拿不到授权就点名失败，不回退 app UID、不伪造成功**。
     */
    private fun vdmulti(args: JsonObject, focusExisting: Boolean, plugin: Boolean = false, picker: Boolean = true): JsonObject {
        val packageName = args.vdStr("package").trim()
        var component = args.vdStr("component").trim()
        if (packageName.isEmpty() && component.isEmpty()) {
            throw McpToolArgException("vdmulti 需要 component（pkg/cls）或 package")
        }
        val implicitUser = !args.vdHasSelector("user")
        var user = args.vdIntLoose("user", DEFAULT_USER)
        if (user < 0) throw McpToolArgException("user 必须是非负整数（0=机主，999=XSpace/工作资料）")
        val hasDisplay = args.vdHasSelector("display")
        val display = if (hasDisplay) args.vdIntLoose("display", 0) else 0
        if (display < 0) throw McpToolArgException("display 必须是非负整数")
        val action = args.vdStr("action").trim().ifEmpty {
            if (focusExisting && !picker) "android.intent.action.MAIN" else ""
        }
        val wantsForceStop = args.vdBool("forceStop", false)
        if (picker && (display <= 0 || implicitUser || component.isEmpty() || wantsForceStop ||
                action != "android.intent.action.MAIN")) {
            return ToolkitIo.json("op" to "vdmulti", "ok" to false, "code" to "VD_INVALID_SELECTION",
                "error" to "请在当前虚拟屏中重新选择应用")
        }

        val available = runCatching { ShizukuShell.isAvailable() }.getOrDefault(false)
        val permitted = available && runCatching { ShizukuShell.hasPermission() }.getOrDefault(false)
        if (!permitted) {
            if (runCatching { ShizukuShell.isInternalSelected() }.getOrDefault(false)) {
                return ToolkitIo.json("op" to "vdmulti", "ok" to false,
                    "code" to "VD_INTERNAL_ADB_UNAVAILABLE",
                    "error" to "请检查本机无线调试和内置 ADB 配对状态，启动内置服务后重试")
            }
            return JsonObject().apply {
                addProperty("ok", false)
                addProperty("op", "vdmulti")
                addProperty(
                    "error",
                    "VD_SHELL_UNAVAILABLE：" + (if (available) "AI.js Pro 未获得 Shizuku 授权" else "Shizuku 未运行") +
                        "（am start --user 只有 shell(2000) 能调，app UID 调不动）",
                )
                add("need", JsonArray().apply { add("Shizuku 服务已运行"); add("AI.js Pro 已授权") })
                addProperty("note", "不静默回退 app UID：先启动 Shizuku 并授权，再重试 vdmulti")
            }
        }

        // 只给 package 时先解析启动组件：cmd package resolve-activity --brief 的最后一行就是 pkg/cls
        //（本仓库 docs 里既有的取法：AIjs-MCP-Guide.md「用 -n 显式 activity（activity 名可 cmd package
        // resolve-activity --brief <pkg> 取最后一行）」；--user 是 pm 的通用选项，个别机型若不认会走到
        // VD_COMPONENT_UNRESOLVED —— 那就直接传 component，不做 -a MAIN -c LAUNCHER -p 这类硬猜）。
        var resolveCommand: String? = null
        if (component.isEmpty()) {
            fun resolveCommandFor(id: Int) = "cmd package resolve-activity --brief --user $id " + shellQuote(packageName)
            var command = resolveCommandFor(user)
            var resolved = ShizukuShell.execute(command, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES)
            var picked = pickResolvedComponent(resolved.output, packageName)
            // Retry discovery only. Never repeat force-stop or am start on a different profile.
            if (picked == null && implicitUser && user != SECONDARY_USER && resolved.code == 0) {
                user = SECONDARY_USER
                command = resolveCommandFor(user)
                resolved = ShizukuShell.execute(command, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES)
                picked = pickResolvedComponent(resolved.output, packageName)
            }
            resolveCommand = command
            if (picked == null) {
                return JsonObject().apply {
                    addProperty("ok", false)
                    addProperty("op", "vdmulti")
                    addProperty("error", "VD_COMPONENT_UNRESOLVED：解析不到 " + packageName + " 的启动组件（user=" + user + "）")
                    addProperty("resolveCommand", command)
                    addProperty("resolveOutput", clipTail(resolved.output + if (resolved.error.isBlank()) "" else "\n" + resolved.error))
                    addProperty("hint", "该 App 可能没安装/没克隆到 user " + user + "；或直接传 component=\"pkg/完整类名\"")
                }
            }
            component = picked
        }

        // Never stop a package to work around task reuse. forceStop is an explicit caller choice.
        val forceStopCommand = if (wantsForceStop && packageName.isNotEmpty()) {
            "am force-stop --user " + user + " " + shellQuote(packageName)
        } else {
            null
        }
        var forceStopCode = 0
        if (forceStopCommand != null) {
            forceStopCode = ShizukuShell.execute(forceStopCommand, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES).code
        }

        val names = shellQuote(component.substringBefore('/') + "/")
        val tasks = "am stack list | grep -E '^[[:space:]]*(RootTask |Stack |taskId=)' " +
            "| grep -F -e 'RootTask ' -e 'Stack ' -e $names"
        val liveDisplays = VdHost.liveDisplayIds()
        val plan = if (display > 0) {
            // Keep other applications' task descriptions out of the result.
            val inspect = "cmd package resolve-activity --user $user -n " + shellQuote(component) +
                " | grep 'launchMode='; $tasks"
            val listing = ShizukuShell.execute(inspect, 3000, MULTI_MAX_OUTPUT_BYTES)
            if (listing.code != 0 || listing.output.toByteArray().size >= MULTI_MAX_OUTPUT_BYTES)
                VdLaunchTasks.Plan(unavailable = true)
            else VdLaunchTasks.plan(listing.output, component, user, display, strict = focusExisting, plugin = plugin,
                liveDisplays = liveDisplays)
        } else VdLaunchTasks.Plan()
        if (plan.unavailable) return ToolkitIo.json(
            "op" to "vdmulti", "ok" to false, "code" to "VD_TASK_QUERY_UNAVAILABLE",
            "user" to user, "display" to display, "component" to component,
            "error" to "无法确认任务所在屏幕，未启动应用。请检查所选服务连接和系统的 am stack list 支持情况。")
        if (plan.conflict) return ToolkitIo.json(
            "op" to "vdmulti", "ok" to false, "code" to "VD_TASK_ON_OTHER_DISPLAY",
            "user" to user, "display" to display, "component" to component,
            "error" to "单任务应用已在其他屏幕运行，为保留原窗口，未启动。请先关闭该页面或选择其他用户。")
        // Some ROMs default to a freeform task *inside* the virtual screen.
        // Only override the window mode on the display owned by our VD service.
        val supportsFit = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P
        val owned = if (display > 0 && (supportsFit || focusExisting)) {
            val current = VdHost.statusBinder()
            current.get("ok")?.asBoolean == true && current.get("displayId")?.asInt == display
        } else false
        if (focusExisting && !owned) return ToolkitIo.json("op" to "vdmulti", "ok" to false,
            "code" to "VD_DISPLAY_CHANGED", "error" to "虚拟屏已变化，请刷新后重试")
        if (focusExisting && plan.reuse != null) {
            val taskId = plan.reuse
            // Never re-send MAIN to an existing app from the picker. It can clear the
            // stack or call onNewIntent even with --task and the correct display.
            val result = VdLaunchTasks.resume(taskId, read = {
                val now = ShizukuShell.execute(tasks, 3000, MULTI_MAX_OUTPUT_BYTES)
                if (now.code != 0 || now.output.toByteArray().size >= MULTI_MAX_OUTPUT_BYTES)
                    VdLaunchTasks.Plan(unavailable = true)
                else VdLaunchTasks.plan(now.output, component, user, display, strict = true, plugin = plugin,
                    liveDisplays = liveDisplays)
            }, focus = { id ->
                val outcome = ShizukuShell.execute("am task focus $id", 3000, MULTI_MAX_OUTPUT_BYTES)
                outcome.code == 0 && !AM_ERROR_LINE.containsMatchIn(outcome.output) &&
                    !AM_ERROR_LINE.containsMatchIn(outcome.error)
            })
            val reason = when (result) {
                VdLaunchTasks.Resume.VISIBLE -> null
                VdLaunchTasks.Resume.CHANGED -> "任务已移走或关闭，请刷新后重试"
                VdLaunchTasks.Resume.UNAVAILABLE -> "无法确认原任务所在屏幕，请刷新后重试"
                VdLaunchTasks.Resume.UNSUPPORTED -> "系统未允许切换到原任务，为保留页面未重新启动应用"
                VdLaunchTasks.Resume.UNCONFIRMED -> "未确认原任务已显示，请检查虚拟屏"
            }
            return ToolkitIo.json("op" to "vdmulti", "ok" to (reason == null), "component" to component,
                "user" to user, "display" to display, "requestedTaskId" to taskId).apply {
                if (reason == null) {
                    addProperty("actualTaskId", taskId)
                    addProperty("actualDisplayId", display)
                    addProperty("resumed", true)
                } else {
                    addProperty("code", "VD_RESUME_" + result.name)
                    addProperty("error", reason)
                }
            }
        }
        val fitScreen = supportsFit && owned
        val startCommand = multiStartCommand(user, if (hasDisplay) display else null, action, component,
            plan.reuse, fitScreen)
        val started = ShizukuShell.execute(startCommand, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES)
        val stdout = started.output.trim()
        val stderr = started.error.trim()
        val errorLine = AM_ERROR_LINE.find(stdout)?.value?.trim() ?: AM_ERROR_LINE.find(stderr)?.value?.trim()
        val accepted = started.code == 0 && errorLine == null && !stdout.contains("Status: timeout")
        val placement = if (accepted && fitScreen) {
            val listing = ShizukuShell.execute(tasks, 3000, MULTI_MAX_OUTPUT_BYTES)
            if (listing.code == 0 && listing.output.toByteArray().size < MULTI_MAX_OUTPUT_BYTES)
                VdLaunchTasks.placement(listing.output, component, user, display)
            else null
        } else null
        val ok = accepted && (!fitScreen || placement?.display == display)
        return JsonObject().apply {
            addProperty("ok", ok)
            addProperty("op", "vdmulti")
            addProperty("user", user)
            if (hasDisplay) addProperty("display", display)
            addProperty("component", component)
            if (packageName.isNotEmpty()) addProperty("package", packageName)
            addProperty("command", startCommand)
            plan.reuse?.let { addProperty("requestedTaskId", it) }
            addProperty("exitCode", started.code)
            addProperty("stdout", clipTail(stdout))
            addProperty("stderr", clipTail(stderr))
            resolveCommand?.let { addProperty("resolveCommand", it) }
            if (forceStopCommand != null) {
                addProperty("forceStopCommand", forceStopCommand)
                addProperty("forceStopExitCode", forceStopCode)
            }
            if (placement != null) {
                addProperty("actualDisplayId", placement.display)
                addProperty("actualTaskId", placement.taskId)
            }
            if (accepted && !ok) {
                addProperty("code", if (placement == null) "VD_LAUNCH_UNCONFIRMED" else "VD_LAUNCH_OTHER_DISPLAY")
                addProperty("error", when (placement?.display) {
                    null -> "启动请求已发出，未确认虚拟屏中有该应用。请检查权限或主屏提示。"
                    0 -> "应用已转到主屏。请先处理系统提示，再返回虚拟屏选择应用。"
                    else -> "应用实际位于屏幕 " + placement.display + "，请检查原窗口。"
                })
            } else if (!accepted) {
                addProperty("shellError", errorLine ?: if (stdout.contains("Status: timeout")) "启动等待超时" else "exitCode=" + started.code)
                addProperty("hint", "别只看 exitCode：am 的失败常只体现在输出里的 Error:（这里 exitCode==0 但出现 Error 行也判失败）")
            } else {
                val delivered = listOf(stdout, stderr).any { it.contains("delivered") || it.contains("brought to the front") }
                addProperty("delivered", delivered)
                addProperty("note", userNote(user, delivered))
            }
        }
    }

    internal fun multiStartCommand(user: Int, display: Int?, action: String, component: String,
                                   reuse: Int? = null, fitScreen: Boolean = false) = buildString {
        append("am start --user ").append(user)
        if (display != null) {
            append(" --display ").append(display)
            // Omitting the display or explicitly choosing 0 is a normal main-screen launch.
            if (display > 0) {
                append(" --activity-exclude-from-recents")
                if (fitScreen) {
                    append(" --windowingMode 1 -W")
                    // Suppress only our own new launcher's opening transition. Leave
                    // explicit actions, task switches and unowned displays untouched.
                    if (reuse == null && action == "android.intent.action.MAIN") {
                        append(" --activity-no-animation")
                    }
                }
                if (reuse == null) append(" --activity-multiple-task")
                else append(" --task ").append(reuse)
            }
        }
        if (action.isNotEmpty()) append(" -a ").append(shellQuote(action))
        append(" -n ").append(shellQuote(component))
    }

    /** sh 单引号转义：ShizukuShell 内部走 /system/bin/sh -c，参数必须自己包好。 */
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** `cmd package resolve-activity --brief` 的最后一行是 `pkg/cls`（前面 match=… 的行含 '='，跳过）。 */
    private const val DEFAULT_USER = 0
    private const val SECONDARY_USER = 999

    internal fun userNote(user: Int, delivered: Boolean): String {
        val profile = if (user == 0) "使用机主 user 0" else "使用 user $user 的独立数据目录"
        return profile + if (delivered) "，已复用运行中的任务" else "，已提交启动请求"
    }

    internal fun pickResolvedComponent(output: String, pkg: String): String? {
        val picked = output.lineSequence().map { it.trim() }.lastOrNull {
            it.startsWith("$pkg/") && it.substringAfter('/').matches(Regex("[A-Za-z0-9_.$]+"))
        }
        return picked
    }

    /** am/shell 输出照实回，但截尾（MCP 上下文成本敏感）。 */
    private fun clipTail(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.length <= 2000) trimmed else trimmed.substring(0, 2000) + "…(截断，共 " + trimmed.length + " 字符)"
    }

    private fun JsonObject.uiPayload(): JsonObject {
        val payload = JsonObject()
        entrySet().forEach { entry -> if (entry.key != "op") payload.add(entry.key, entry.value) }
        return payload
    }

    /**
     * 抓一帧。maxWidth>0 时**落盘前缩图**（文档 §5：1200x2652 全尺寸解码要 12.1MB 内存；
     * inSampleSize=3 后 400x884 只要 1.35MB）——服务端不支持 ?w=&h= 缩，所以只能在客户端缩。
     * 注意：传输量仍是原始 JPEG（服务端做的编码），缩图只省内存与落盘体积。
     */
    private fun shot(outPath: String, maxWidth: Int, quality: Int, port: Int): JsonObject {
        val response = request("GET", "/shot", null, port)
        if (response.code !in 200..299) return decode(response)
        val original = response.body
        var bytes = original
        var width = 0
        var height = 0
        var scaled = false
        if (maxWidth > 0) {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(original, 0, original.size, bounds)
            val sourceWidth = bounds.outWidth
            if (sourceWidth > maxWidth) {
                var sample = 1
                while (sourceWidth / (sample * 2) >= maxWidth) sample *= 2
                val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(original, 0, original.size, options)
                if (bitmap != null) {
                    val targetHeight = Math.max(1, Math.round(bitmap.height.toFloat() * maxWidth / bitmap.width))
                    val resized = if (bitmap.width == maxWidth) bitmap else android.graphics.Bitmap.createScaledBitmap(bitmap, maxWidth, targetHeight, true)
                    val buffer = java.io.ByteArrayOutputStream()
                    resized.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), buffer)
                    bytes = buffer.toByteArray()
                    width = resized.width
                    height = resized.height
                    scaled = true
                    if (resized !== bitmap) bitmap.recycle()
                    resized.recycle()
                }
            }
        }
        val target = if (outPath.isBlank()) {
            File(com.jdkshen.aijspro.Pref.getScriptDirPath(), "_vd_" + System.currentTimeMillis() + ".jpg")
        } else {
            File(outPath)
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        target.writeBytes(bytes)
        val result = JsonObject()
        result.addProperty("httpStatus", response.code)
        result.addProperty("path", target.absolutePath)
        result.addProperty("bytes", bytes.size)
        result.addProperty("originalBytes", original.size)
        when (response.frameDisposition) {
            "EXTERNAL_CACHED", "UPDATED_AVAILABLE", "CACHED_NO_NEW_BUFFER" ->
                result.addProperty("frameDisposition", response.frameDisposition)
        }
        result.addProperty("scaled", scaled)
        if (scaled) {
            result.addProperty("width", width)
            result.addProperty("height", height)
        }
        result.addProperty("note", "虚拟屏一帧 JPEG 已落盘，只回 path/bytes（不把图塞进上下文）；maxWidth>0 时落盘前缩图")
        return result
    }
}
