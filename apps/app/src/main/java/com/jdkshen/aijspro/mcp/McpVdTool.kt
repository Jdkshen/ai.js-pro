package com.jdkshen.aijspro.mcp

import android.Manifest
import android.content.pm.PackageManager
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stardust.autojs.runtime.api.ShizukuShell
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
    private const val CONNECT_TIMEOUT_MS = 1500
    private const val READ_TIMEOUT_MS = 8000
    // vdmulti（am start --user）：am 立即返回，12 秒足够；输出上限与终端探针一致（16 KiB）。
    private const val MULTI_TIMEOUT_MS = 12000
    private const val MULTI_MAX_OUTPUT_BYTES = 16384
    // am 的失败不一定体现在 exitCode（常只在输出里打 "Error: ..."）⇒ 成功判据必须同时看文本，不能只看 exitCode。
    private val AM_ERROR_LINE = Regex("(?m)^[ \\t]*(?:Error|Exception|java\\.lang\\.).*")

    private class VdResponse(val code: Int, val body: ByteArray, val frameDisposition: String?)

    private fun request(method: String, path: String, body: String?, port: Int): VdResponse {
        val connection = try {
            (URL("http://" + HOST + ":" + port + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Connection", "close")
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

    fun call(args: JsonObject): JsonObject {
        val op = args.vdStr("op", "status").trim().lowercase()
        // 2026-11-14：支持两种虚拟屏服务 —— dsh.vd 默认 17801、vd2 默认 17802
        val port = args.vdIntOr("port", PORT)
        if (port !in 1..65535) throw McpToolArgException("参数 port 必须在 1..65535")
        // ��置在 AI.js Pro 内的 vd 服务（Shizuku UserService 直连，不需要端口）：
        //   vdstart 启动虚拟屏、vdstop 销毁、vdgrab 取一帧大小、vdtap/vdswipe/vdkey 直连注入。
        // 路线 A（画中画直通）：起一个 SurfaceView Activity 并把它的 Surface 交给 :vd 建屏，
        // 系统 PiP 负责拖动/吸附/双击缩放，触摸换算后注入，PixelCopy 抓帧推回保证 vdgrab 可用。
        if (op == "pip") {
            val options = McpVdPipOptions.parse(args)
            val context = com.stardust.app.GlobalAppContext.get()
                        // 参数解析坑：pip{on:false} 里 false 是 JSON boolean，不是字符串 ——
            // 原来用 vdStr("on","true") 会回落成默认 "true"，导致「关不掉小窗」。
            if (!options.on) {
                val finished = com.jdkshen.aijspro.vd.VdPipActivity.requestFinish()
                return JsonObject().apply { addProperty("ok", true); addProperty("stopped", finished) }
            }
            // 幂等（§4.5.3）：已经在 PiP 里就不要再 startActivity —— singleTask 会把 PiP 拉到前台，
            // 系统会先退 PiP 再重进（实测闪断 7 秒）。
            if (com.jdkshen.aijspro.vd.VdPipActivity.isRunningInPip()) {
                return JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("alreadyInPip", true)
                    addProperty("note", "已复用画中画，保留当前模式和尺寸。改配置时先用 pip{on:false} 关闭")
                }
            }
            // 修法 B（§4.6.5）：应用在后台时，系统会在 0.55 秒后 STOP 掉刚拉起的 Activity ⇒ 进不了 PiP。
            // 已有任务调度权限时先把本应用的任务提到前台，其余情况直接启动小窗 Activity。
            try {
                val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                if (am != null &&
                    context.checkSelfPermission(Manifest.permission.REORDER_TASKS) == PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    val tasks = am.getRunningTasks(10)
                    for (task in tasks) {
                        val top = task.topActivity ?: continue
                        if (top.packageName == context.packageName) {
                            @Suppress("DEPRECATION")
                            am.moveTaskToFront(task.id, 0)
                            android.util.Log.i("McpVd", "moveTaskToFront taskId=" + task.id)
                            break
                        }
                    }
                }
            } catch (error: Throwable) {
                android.util.Log.w("McpVd", "moveTaskToFront failed: " + error)
            }
            val intent = android.content.Intent(context, com.jdkshen.aijspro.vd.VdPipActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(com.jdkshen.aijspro.vd.VdPipActivity.EXTRA_W, options.width)
                .putExtra(com.jdkshen.aijspro.vd.VdPipActivity.EXTRA_H, options.height)
                .putExtra(com.jdkshen.aijspro.vd.VdPipActivity.EXTRA_DPI, options.dpi)
                // MCP 调 pip 的语义就是「进小窗」；Activity 默认是全屏（可点可滑）。
                .putExtra(com.jdkshen.aijspro.vd.VdPipActivity.EXTRA_ENTER_PIP, options.enterPip)
            context.startActivity(intent)
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("note", "已拉起 VdPipActivity；画面由 Surface 直通，进 PiP 后看 logcat VdPip/attachSurface 确认")
            }
        }
        if (op == "vdstart") return com.jdkshen.aijspro.vd.VdHost.start()
        if (op == "vdstop") return com.jdkshen.aijspro.vd.VdHost.stop()
        if (op == "vdmulti") return vdmulti(args)
        // .4 交接文档 §9.2：vdgrab 传 outPath 时必须**真的落盘**并把路径回给调用方，
        // 且返回结构与外部模式 shot 统一（{ok,path,bytes}），AI 侧不用区分两套。
        if (op == "vdgrab") {
            val outPath = args.vdStr("outPath")
            val includeFrame = args.vdBool("includeFrame", false)
            if (outPath.isBlank()) return com.jdkshen.aijspro.vd.VdHost.grab(includeFrame)
            return savedJpegResult(com.jdkshen.aijspro.vd.VdHost.saveJpeg(outPath, includeFrame), "VD_GRAB_FAILED")
        }
        if (op == "vdstatus") return com.jdkshen.aijspro.vd.VdHost.statusBinder()
        if (op == "vdshot") {
            // 与 vdgrab{outPath} 行为一致：默认落到脚本目录，返回 {ok,path,bytes}
            val includeFrame = args.vdBool("includeFrame", false)
            val path = args.vdStr("outPath").ifBlank {
                java.io.File(com.jdkshen.aijspro.Pref.getScriptDirPath(), "_vd_" + System.currentTimeMillis() + ".jpg").absolutePath
            }
            return savedJpegResult(com.jdkshen.aijspro.vd.VdHost.saveJpeg(path, includeFrame), "VD_SAVE_FAILED")
        }
        if (op == "vdtap") {
            val x = args.vdInt("x")
            val y = args.vdInt("y")
            return com.jdkshen.aijspro.vd.VdHost.tap(x, y)
        }
        if (op == "vdswipe") {
            val x1 = args.vdInt("x1")
            val y1 = args.vdInt("y1")
            val x2 = args.vdInt("x2")
            val y2 = args.vdInt("y2")
            val duration = args.vdIntOr("ms", 300)
            return com.jdkshen.aijspro.vd.VdHost.swipe(x1, y1, x2, y2, duration)
        }
        if (op == "vdkey") return com.jdkshen.aijspro.vd.VdHost.key(args.vdStr("key", "back"))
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
        throw McpToolArgException("不支持的 vd op：" + op + "；可用 status/start/stop/apps/uitree/shot/launch/appstop/tap/long/swipe/key/text/uiclick/uisettext/uiscroll/a11y/battery/vdstart/vdstop/vdgrab/vdshot/vdstatus/vdtap/vdswipe/vdkey/pip/vdmulti")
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

    /**
     * 同一 App 多开。判定口径来自 vd 文档 §4.45 的实测结论（不是这里猜的）：
     *  · `am start --display N` 只是把**同一个实例**画到另一块屏，`--multiple-task` 只影响任务栈
     *    ⇒ 两者都开不出同一 App 的第二份；
     *  · 有效的是换 Android 用户：`am start --user 999 <pkg>/<cls>`（999 = XSpace / 工作资料的克隆用户；
     *    不同 user 天然是独立实例 + 独立数据目录）。
     *
     * 为什么走 ShizukuShell 而不是本对象原来的 request()：request() 只连 dsh.vd 的 HTTP 端口（17801/17802），
     * 没有 shell 通道；而 `am` 只有 shell(2000) 能调，app UID 调不动。这里复用进程内已有的 Shizuku
     * UserService（与 terminal_exec backend=shizuku / shell_rish 同一实现），
     * **拿不到授权就点名失败，不回退 app UID、不伪造成功**。
     */
    private fun vdmulti(args: JsonObject): JsonObject {
        val packageName = args.vdStr("package").trim()
        var component = args.vdStr("component").trim()
        if (packageName.isEmpty() && component.isEmpty()) {
            throw McpToolArgException("vdmulti 需要 component（pkg/cls）或 package")
        }
        val user = args.vdIntLoose("user", 999)
        if (user < 0) throw McpToolArgException("user 必须是非负整数（0=机主，999=XSpace/工作资料）")
        val hasDisplay = args.has("display") && !args.get("display").isJsonNull
        val display = if (hasDisplay) args.vdIntLoose("display", 0) else 0
        if (display < 0) throw McpToolArgException("display 必须是非负整数")
        val action = args.vdStr("action").trim()
        val wantsForceStop = args.vdBool("forceStop", false)

        val available = runCatching { ShizukuShell.isAvailable() }.getOrDefault(false)
        val permitted = available && runCatching { ShizukuShell.hasPermission() }.getOrDefault(false)
        if (!permitted) {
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
            val command = "cmd package resolve-activity --brief --user " + user + " " + shellQuote(packageName)
            resolveCommand = command
            val resolved = ShizukuShell.execute(command, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES)
            val picked = pickResolvedComponent(resolved.output)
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

        // §4.5.x：目标已在该用户下运行时 am 只会 delivered、不新开 —— 需要干净实例时先 force-stop 该用户下的它。
        val forceStopCommand = if (wantsForceStop && packageName.isNotEmpty()) {
            "am force-stop --user " + user + " " + shellQuote(packageName)
        } else {
            null
        }
        var forceStopCode = 0
        if (forceStopCommand != null) {
            forceStopCode = ShizukuShell.execute(forceStopCommand, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES).code
        }

        val builder = StringBuilder("am start --user ").append(user)
        if (hasDisplay) builder.append(" --display ").append(display)
        if (action.isNotEmpty()) builder.append(" -a ").append(shellQuote(action))
        builder.append(" -n ").append(shellQuote(component))
        val startCommand = builder.toString()
        val started = ShizukuShell.execute(startCommand, MULTI_TIMEOUT_MS, MULTI_MAX_OUTPUT_BYTES)
        val stdout = started.output.trim()
        val stderr = started.error.trim()
        val errorLine = AM_ERROR_LINE.find(stdout)?.value?.trim() ?: AM_ERROR_LINE.find(stderr)?.value?.trim()
        val ok = started.code == 0 && errorLine == null
        return JsonObject().apply {
            addProperty("ok", ok)
            addProperty("op", "vdmulti")
            addProperty("user", user)
            if (hasDisplay) addProperty("display", display)
            addProperty("component", component)
            if (packageName.isNotEmpty()) addProperty("package", packageName)
            addProperty("command", startCommand)
            addProperty("exitCode", started.code)
            addProperty("stdout", clipTail(stdout))
            addProperty("stderr", clipTail(stderr))
            resolveCommand?.let { addProperty("resolveCommand", it) }
            if (forceStopCommand != null) {
                addProperty("forceStopCommand", forceStopCommand)
                addProperty("forceStopExitCode", forceStopCode)
            }
            if (!ok) {
                addProperty("shellError", errorLine ?: ("exitCode=" + started.code))
                addProperty("hint", "别只看 exitCode：am 的失败常只体现在输出里的 Error:（这里 exitCode==0 但出现 Error 行也判失败）")
            } else {
                addProperty("delivered", stdout.contains("delivered") || stdout.contains("Warning: Activity not started"))
                addProperty("note", "user " + user + " 与 user 0 是两套实例/数据目录；delivered=true 表示该用户下已在运行、没有新开实例")
            }
        }
    }

    /** sh 单引号转义：ShizukuShell 内部走 /system/bin/sh -c，参数必须自己包好。 */
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** `cmd package resolve-activity --brief` 的最后一行是 `pkg/cls`（前面 match=… 的行含 '='，跳过）。 */
    private fun pickResolvedComponent(output: String): String? {
        var picked: String? = null
        output.lineSequence().forEach { line ->
            val text = line.trim()
            if (text.isEmpty() || text.contains('=') || !text.contains('/')) return@forEach
            picked = text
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
