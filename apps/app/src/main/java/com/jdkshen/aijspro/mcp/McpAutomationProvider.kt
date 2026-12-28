package com.jdkshen.aijspro.mcp

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import com.google.gson.*
import com.stardust.autojs.execution.ScriptProcessIdentity
import com.jdkshen.aijspro.vd.VdFocusedInput
import java.io.File
import java.util.UUID
import java.util.concurrent.Semaphore

/** Same-UID control endpoint in :script. Only a cache token crosses Binder on return. */
class McpAutomationProvider : ContentProvider() {
    private val permits = Semaphore(4)
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        check(Binder.getCallingUid() == android.os.Process.myUid()) { "Same UID required" }
        // The normal client is dispatched by the :script main looper. Emergency reset
        // must remain reachable on a Binder thread even when that looper is blocked.
        if (method == McpViewHostRecovery.METHOD) return Bundle().apply {
            putBoolean("revoked", McpViewHostRecovery.revoke(System.getProperties(), arg.orEmpty(),
                extras?.getLong("deadline") ?: 0L, extras?.getString("generation")))
        }
        if (method == VdFocusedInput.METHOD) {
            val displayId = requireNotNull(extras).getInt("displayId", -1)
            VdFocusedInput.append(displayId, requireNotNull(arg))
            return Bundle().apply { putInt("displayId", displayId) }
        }
        val mailbox = method == McpViewHostMailbox.METHOD
        require(mailbox || McpAutomationTransport.supports(method)) { "Unknown automation tool" }
        val request = extras?.getString("arguments") ?: "{}"
        require(request.toByteArray(Charsets.UTF_8).size <= 64 * 1024) { "Automation arguments too large" }
        check(permits.tryAcquire()) { "Automation host busy" }
        try {
            val app = requireNotNull(context)
            val args = JsonParser().parse(request).asJsonObject
            val result = if (mailbox) McpAutomationTransport.mailbox(args).toString()
            else McpAutomationTransport.local(method, args,
                compact = extras?.getBoolean("compact") == true).toString()
            check(result.toByteArray(Charsets.UTF_8).size <= McpAutomationTransport.MAX_BYTES) { "Automation result too large" }
            app.cacheDir.listFiles { file -> file.name.startsWith("mcp-automation-") && file.name.endsWith(".json") }
                ?.filter { System.currentTimeMillis() - it.lastModified() > 300_000L }?.forEach { it.delete() }
            val file = File(app.cacheDir, "mcp-automation-${UUID.randomUUID()}.json")
            try { file.writeText(result, Charsets.UTF_8) }
            catch (error: Exception) { file.delete(); throw error }
            return Bundle().apply { putString("result", file.name) }
        } finally { permits.release() }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()
}

internal object McpAutomationTransport {
    const val MAX_BYTES = 48 * 1024 * 1024
    private val names = setOf("get_ui_layout", "capture_screen", "dev_screen_diff", "dev_gesture_probe", "ui_find", "ui_click", "ui_long_click", "ui_node_action",
        "ui_input", "ui_swipe", "ui_global", "ui_wait", "ui_scroll")
    fun mailbox(args: JsonObject) = McpViewHostMailbox.exchange(System.getProperties(), args)
        ?: ToolkitIo.json("notSubmitted" to true)
    fun supports(name: String) = name in names
    fun call(context: Context, name: String, args: JsonObject, compact: Boolean = false): JsonObject {
        if (ScriptProcessIdentity.suffix(context) == ":script") return local(name, args, compact)
        check(Looper.myLooper() != Looper.getMainLooper()) { "Automation IPC must run off the UI thread" }
        val result = context.contentResolver.call(Uri.parse("content://${context.packageName}.mcp.automation"), name, null,
            Bundle().apply { putString("arguments", args.toString()); putBoolean("compact", compact) })
            ?: error("Automation host unavailable")
        val token = result.getString("result") ?: error("Automation result missing")
        require(token.matches(Regex("mcp-automation-[a-f0-9-]{36}\\.json")))
        val file = File(context.cacheDir, token).canonicalFile
        require(file.parentFile == context.cacheDir.canonicalFile && file.isFile && file.length() <= MAX_BYTES)
        try { return JsonParser().parse(file.readText(Charsets.UTF_8)).asJsonObject }
        finally { file.delete() }
    }

    fun local(name: String, args: JsonObject, compact: Boolean = false): JsonObject {
        if (name == McpViewHostMailbox.METHOD) return mailbox(args)
        fun str(key: String, fallback: String = "") = args.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: fallback
        fun int(key: String, fallback: Int) = args.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: fallback
        fun bool(key: String, fallback: Boolean) = args.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: fallback
        if (name == "dev_screen_diff") {
            // task-26：逐帧像素差异（baseline/region/mode/tolerance/saveDiffTo/maxDims）。
            return McpDeviceTools.screenDiff(
                str("baseline", "").ifEmpty { null },
                args.get("region"),
                str("mode", ToolkitScreenDiff.MODE_COUNT).lowercase(),
                int("tolerance", -1).takeIf { it >= 0 },
                str("saveDiffTo", "").ifEmpty { null },
                int("maxDims", -1).takeIf { it >= 0 },
                str("captureMode", "").ifEmpty { null },
                bool("organize", true),
            )
        }
        if (name == "dev_gesture_probe") {
            // task-43：手势回调表泄漏探针；report 只读，stress 会真的派发手势。
            return McpAutomationResultShapes.gestureProbe(McpDeviceTools.gestureProbe(
                str("action", "report"),
                int("count", 100),
                int("timeoutSeconds", 30),
                bool("withCallback", true),
                int("intervalMs", 0),
                bool("reset", false),
            ))
        }
        if (name == "capture_screen") {
            val savePath = str("savePath").takeIf { it.isNotBlank() }
            val saveFormat = str("saveFormat").ifEmpty { null }
            val plan = McpScreenshotOutput.select(args.get("output"), bool("dataUri", false),
                savePath != null, saveFormat != null, compact)
            // 预设只决定「没传的参数」：显式传了就以调用方为准（int("-1"/0) 表示未传）。
            return McpDeviceTools.screenshot(
                str("mode", McpCapturePreset.MODE_BALANCED).lowercase(),
                str("format", "").lowercase().ifEmpty { null },
                int("quality", 0).takeIf { it > 0 },
                plan,
                int("maxWidth", -1).takeIf { it >= 0 },
                int("timeoutMillis", 0).takeIf { it > 0 },
                args.get("region"),
                savePath,
                saveFormat,
            )
        }
        val value = try {
            val target = McpUiWindowTarget.parse(args)
            if (target != null && (name == "ui_swipe" || name == "ui_global" || name == "ui_scroll")) {
                throw McpUiWindowException("WINDOW_TARGET_UNSUPPORTED",
                    "$name 无法保证作用于指定窗口；请使用该窗口中的节点及 ui_node_action")
            }
            when (name) {
                "get_ui_layout" -> {
                    val windowsOnlyArg = args.get("windowsOnly")
                    if (windowsOnlyArg != null &&
                        (!windowsOnlyArg.isJsonPrimitive || !windowsOnlyArg.asJsonPrimitive.isBoolean)) {
                        throw McpUiWindowException("INVALID_TOOL_ARGS", "windowsOnly 必须是布尔值")
                    }
                    val cursor = args.get("cursor")
                    val pageSize = layoutPageNumber(args, "pageSize")
                    val windowsOnly = windowsOnlyArg?.asBoolean == true
                    val includeXml = bool("includeXml", false)
                    when {
                        cursor != null -> {
                            if (!cursor.isJsonPrimitive || !cursor.asJsonPrimitive.isString || cursor.asString.length !in 1..64) {
                                throw McpUiWindowException("UI_SNAPSHOT_CURSOR_INVALID", "cursor 必须是有效的布局快照游标")
                            }
                            if (args.size() != 1) {
                                throw McpUiWindowException("INVALID_TOOL_ARGS", "继续布局分页时仅传 cursor，初次请求已固定其它参数")
                            }
                            McpDeviceTools.layoutPage(cursor.asString)
                        }
                        pageSize != null && (windowsOnly || includeXml) ->
                            throw McpUiWindowException("INVALID_TOOL_ARGS", "pageSize 不能与 windowsOnly:true 或 includeXml:true 一起使用")
                        windowsOnly -> McpDeviceTools.layout(target, windowsOnly = true)
                        else -> McpDeviceTools.layout(target,
                            int("maxNodes", 3000), int("maxDepth", 64), int("timeoutMillis", 3000),
                            includeXml, layoutStrings(args, "attrs"), layoutStrings(args, "classes"),
                            bool("fullAttributes", false), if (pageSize != null) layoutPageNumber(args, "maxBytes") else args.get("maxBytes")?.let {
                                require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber) { "maxBytes 必须是整数" }
                                it.asInt
                            }, pageSize = pageSize)
                    }
                }
                "ui_find" -> McpUiActions.find(args, int("limit", 20), target)
                "ui_click" -> McpUiActions.click(args, target)
                "ui_long_click" -> McpUiActions.longClick(args, target)
                "ui_node_action" -> McpUiActions.nodeAction(args, str("action"), args.getAsJsonObject("args"), target)
                "ui_input" -> {
                    val text = args.get("text")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?: throw McpUiWindowException("INVALID_TOOL_ARGS", "ui_input 需要字符串 text，清空时请显式传入空字符串")
                    McpUiActions.input(args, text.asString, target)
                }
                "ui_swipe" -> McpUiActions.swipe(args)
                "ui_global" -> McpUiActions.global(str("action"))
                "ui_wait" -> McpUiActions.waitFor(args, int("timeoutMillis", 3000), int("intervalMillis", 100), target)
                "ui_scroll" -> McpUiActions.scroll(args)
                else -> error("Unknown automation tool")
            }
        } catch (error: McpUiWindowException) {
            error.toResult()
        }
        return JsonObject().apply {
            val failed = value.get("success")?.asBoolean == false
            if (failed) addProperty("isError", true)
            add("structuredContent", value)
            add("content", JsonArray().apply { add(JsonObject().apply {
                addProperty("type", "text")
                addProperty("text", when {
                    value.get("windowsOnly")?.asBoolean == true ->
                        "无障碍窗口 ${value.getAsJsonArray("windows").size()} 个。窗口列表见 structuredContent。"
                    value.has("snapshotId") ->
                        "布局快照本页 ${value.get("nodeCount")} 个节点，节点和续页游标见 structuredContent。"
                    !failed && name == "get_ui_layout" && !bool("includeXml", false) ->
                        "界面节点 ${value.get("nodeCount")} 个；完整节点、窗口和诊断在 structuredContent。includeXml=true 可读取兼容 XML。"
                    else -> value.toString()
                })
            }) })
        }
    }

    private fun layoutPageNumber(args: JsonObject, key: String): Int? {
        val value = args.get(key) ?: return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) {
            throw McpUiWindowException("INVALID_TOOL_ARGS", "$key 必须是整数")
        }
        return runCatching { value.asBigDecimal.intValueExact() }.getOrNull()
            ?: throw McpUiWindowException("INVALID_TOOL_ARGS", "$key 必须是有效整数")
    }

    private fun layoutStrings(args: JsonObject, key: String): Set<String>? {
        val raw = args.get(key) ?: return null
        require(raw.isJsonArray && raw.asJsonArray.size() <= 64) { "$key 必须是至多64项的字符串数组" }
        return raw.asJsonArray.map {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length in 1..256) { "$key 各项必须为非空字符串" }
            it.asString
        }.toSet()
    }
}
