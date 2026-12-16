package com.jdkshen.aijspro.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jdkshen.aijspro.ui.editor.NativeLayoutFiles
import com.jdkshen.aijspro.ui.editor.StudioBridge
import com.jdkshen.aijspro.ui.editor.StudioLiveChannel
import org.json.JSONObject

/** Script design and Android project editing share the MCP surface, with separate dispatchers. */
internal object McpUiStudio {
    const val HINT = "ui_studio(version=2) 设计界面。旧工程 project_scan → project_preview / project_import → edit → project_rewrite，确认后 project_apply 按版本写入。运行窗口 runtime_targets → runtime_match → runtime_begin / runtime_move / runtime_end。Android 工程 android_read → android_preview → android_edit → android_apply，构建须确认。submit 仅交稿。"
    private const val SOURCE_BYTES = 256 * 1024
    private val runtime = linkedMapOf(
        "runtime_targets" to emptySet<String>(),
        "runtime_import" to setOf("targetId"),
        "runtime_match" to setOf("targetId","document","pageId"),
        "runtime_begin" to setOf("targetId","queryId","indices"),
        "runtime_move" to setOf("targetId","token","changes"),
        "runtime_end" to setOf("targetId","token","keep"),
    )
    private val actions = linkedMapOf(
        "schema" to setOf("version","example"),
        "validate" to setOf("document", "pageId", "widthDp"),
        "preview" to setOf("document", "pageId", "offset", "limit", "widthDp", "output", "data", "clickId", "dataMode", "steps"),
        "upgrade" to setOf("document", "includeDocument", "version"),
        "edit" to setOf("document", "operation", "includeDocument"),
        "export" to setOf("document", "engine", "offset", "limit", "mode", "pageId", "widthDp", "includeActions"),
        "import_script" to setOf("source", "version", "includeDocument"),
        "rewrite_script" to setOf("source", "document", "offset", "limit"),
        "import_stitch" to setOf("source", "includeDocument", "document"),
        "submit" to setOf("document", "engine", "title"),
    ) + McpNativeLayout.actions + McpStudioProject.actions + runtime
    private val engines = listOf("rhino", "quickjs", "node", "nodejs", "node24")

    fun schema(): JsonObject = ToolkitIo.json(
        "type" to "object", "additionalProperties" to false,
        "properties" to ToolkitIo.json(
            "action" to ToolkitIo.json("type" to "string", "enum" to actions.keys,
                "default" to "schema", "description" to HINT),
            "targetId" to ToolkitIo.json("type" to "string","description" to "仅用 runtime_targets 列出的运行界面或悬浮窗 ID"),
            "queryId" to ToolkitIo.json("type" to "string","description" to "runtime_match 返回的本次控件树标识"),
            "token" to ToolkitIo.json("type" to "string","description" to "runtime_begin 返回的联动凭据"),
            "indices" to ToolkitIo.json("type" to "array","minItems" to 1,"maxItems" to 128,"uniqueItems" to true,
                "items" to ToolkitIo.json("type" to "integer","minimum" to 0,"maximum" to 299)),
            "changes" to ToolkitIo.json("type" to "array","minItems" to 1,"maxItems" to 128,
                "description" to "相对开始联动时的位移、尺寸增量 dp，非累加。未传的轴为 0。",
                "items" to ToolkitIo.json("type" to "object","additionalProperties" to false,"required" to listOf("index"),
                    "properties" to listOf("index","dx","dy","dw","dh").associateWith { name ->
                        if (name=="index") ToolkitIo.json("type" to "integer","minimum" to 0,"maximum" to 299)
                        else ToolkitIo.json("type" to "integer","minimum" to -2400,"maximum" to 2400)
                    })),
            "keep" to ToolkitIo.json("type" to "boolean","description" to "断开联动默认恢复。true 仅保留本次窗口外观，不保存源码"),
            "path" to ToolkitIo.json("type" to "string", "minLength" to 1, "maxLength" to 4096,
                "description" to "限脚本操作目录。project_* 传同一个工程目录或入口（如 项目/main.js）。android_* 传已有布局 XML（如 项目/app/src/main/res/layout/activity_main.xml）"),
            "layoutId" to ToolkitIo.json("type" to "string", "pattern" to McpStudioProject.layoutId.pattern,
                "description" to "project_import、project_rewrite 必填。取 project_scan 返回的 layouts 中的 layoutId，源码变化后重新扫描"),
            "example" to ToolkitIo.json("type" to "string", "enum" to listOf("patterns"),
                "description" to "schema(version=2,example=patterns) 取含背景图、列表和复用组件的双页稿件"),
            "version" to ToolkitIo.json("type" to "integer", "enum" to listOf(1, 2),
                "description" to "schema 默认 1，project_import 默认 2。import_script 传 2 读取旧布局坐标。upgrade 缺 document.version 时可传 1，其余以稿件内版本为准"),
            "document" to ToolkitIo.json("anyOf" to listOf(
                ToolkitIo.json("type" to "object"), ToolkitIo.json("type" to "string")
            ), "description" to "v1/v2 对象或 JSON 字符串。validate、preview、export、rewrite_script、project_rewrite、submit、upgrade、edit 必填。import_stitch 可提供 v1 或 v2 底稿"),
            "operation" to ToolkitIo.json("type" to "object", "description" to
                "edit 必填。op 为 add、update、move、delete、duplicate、setTheme、addPage、movePage 或 deletePage。修改示例 {\"op\":\"update\",\"id\":\"title\",\"props\":{\"text\":\"首页\"}}"),
            "pageId" to ToolkitIo.json("type" to "string", "pattern" to "^[A-Za-z][A-Za-z0-9_]{0,31}$",
                "description" to "v2 validate 默认检查全稿布局，可选单页。preview 默认第一页，export 的 component 模式必填"),
            "mode" to ToolkitIo.json("type" to "string", "enum" to listOf("standalone","component"),
                "description" to "export 默认独立脚本，component 输出单页 CommonJS 模块及 layoutOk。完整 warnings 在 offset=0"),
            "includeActions" to ToolkitIo.json("type" to "boolean",
                "description" to "仅 export 组件可传，默认 false。为 true 时 on[id] 优先，未绑定的 setText 就地执行，page/close 交给 onAction(event)"),
            "widthDp" to ToolkitIo.json("type" to "integer", "minimum" to 240, "maximum" to 960,
                "description" to "android_preview 默认 360，最大 960。v2 validate、preview 或组件导出最大 800，默认采用稿件尺寸"),
            "output" to ToolkitIo.json("type" to "string", "enum" to listOf("table","image"),
                "description" to "preview 默认 table，image 由真机离屏生成原像素 PNG。v1 原图按临时升级的 v2 布局渲染，不写回稿件"),
            "data" to ToolkitIo.json("type" to "object", "description" to "原图预览示例数据，按控件 ID 设置文字、布尔值或数值"),
            "dataMode" to ToolkitIo.json("type" to "string", "enum" to listOf("strict", "partial"),
                "description" to "示例数据默认严格校验。partial 只跳过不匹配的值，按 ID 返回 dataErrors"),
            "steps" to ToolkitIo.json("type" to "array", "minItems" to 1, "maxItems" to 32,
                "description" to "preview 连续离屏操作，不能与 clickId 同传。setText 重排后再判定下一步点击。返回 steps 和最后一页原图。input 用字符串，slide 用 0..100 整数，check 用布尔值，click 不传 value。PREVIEW_BUSY 可稍后原样重试",
                "items" to ToolkitIo.json("type" to "object", "additionalProperties" to false, "required" to listOf("op","id"),
                    "properties" to ToolkitIo.json(
                        "op" to ToolkitIo.json("type" to "string", "enum" to listOf("click","input","slide","check")),
                        "id" to ToolkitIo.json("type" to "string", "pattern" to "^[A-Za-z][A-Za-z0-9_]{0,31}$"),
                        "value" to ToolkitIo.json("anyOf" to listOf(
                            ToolkitIo.json("type" to "string","maxLength" to 512),
                            ToolkitIo.json("type" to "integer","minimum" to 0,"maximum" to 100),
                            ToolkitIo.json("type" to "boolean")))))),
            "clickId" to ToolkitIo.json("type" to "string", "pattern" to "^[A-Za-z][A-Za-z0-9_]{0,31}$",
                "description" to "离屏模拟点击。子动作优先，被动文字可触发外层卡片，返回接收者 id 及原 requestedId。视口外 performed=false，不滚动、不执行项目回调。hitTestVerified=false"),
            "source" to ToolkitIo.json("type" to "string", "minLength" to 1, "maxLength" to SOURCE_BYTES,
                "description" to "import_script、import_stitch 和 rewrite_script 必传原文，UTF-8 最多 256 KiB。import_script 取脚本或 JSON，import_stitch 取静态 HTML 或 DESIGN.md。android_preview 可传临时 XML，与 edits 二选一"),
            "engine" to ToolkitIo.json("type" to "string", "enum" to engines,
                "description" to "export 必填，submit 可选。nodejs 和 node24 均映射为 node"),
            "offset" to ToolkitIo.json("type" to "integer", "minimum" to 0, "maximum" to Int.MAX_VALUE,
                "description" to "project_scan 为布局序号，v2 preview 为控件序号，其他分页为源码 UTF-16 偏移。首段 0，下一段取 nextOffset"),
            "limit" to ToolkitIo.json("type" to "integer", "minimum" to 1, "maximum" to 8192,
                "description" to "project_scan 默认 24 个布局，上限 64。v2 preview 默认及上限为 32 个控件。源码分页默认 4096，上限 8192 个 UTF-16 单元"),
            "title" to ToolkitIo.json("type" to "string", "maxLength" to 50,
                "description" to "submit 收件箱标题，最多 50 个 UTF-16 单元"),
            "includeDocument" to ToolkitIo.json("type" to "boolean",
                "description" to "导入、upgrade、edit 默认返回 document，只看摘要时设为 false"),
        ).apply { McpNativeLayout.properties().entrySet().forEach { add(it.key,it.value) } },
    )

    fun call(args: JsonObject, requireWrite: () -> Unit,
             requireExecution: () -> Unit = { throw SecurityException("当前入口未启用编译") },
             bridge: (JSONObject) -> JSONObject): JsonObject {
        val action = if (args.has("action")) args.string("action") else "schema"
        val allowed = actions[action] ?: throw IllegalArgumentException("action 应为 ${actions.keys.joinToString()}")
        // Some clients attach schema defaults to every action. Ignore only these inert hints.
        val unknown = args.keySet().firstOrNull { it !in setOf("action","version","includeDocument") && it !in allowed }
        require(unknown == null) { "$action 不接受参数 ${unknown?.take(60)}。此操作支持 ${allowed.joinToString()}" }
        val request = if (action in McpNativeLayout.actions) McpNativeLayout.request(action,args)
            else scriptRequest(args,action,allowed)
        when (action) {
            "submit", "android_apply", "android_rollback", "project_apply", "project_rollback" -> requireWrite()
            in runtime -> requireExecution()
            "android_build" -> requireExecution()
        }
        val response = try {
            bridge(request)
        } catch (stale: NativeLayoutFiles.VersionConflict) {
            throw ToolkitException("VERSION_CONFLICT", stale.message.orEmpty())
        } catch (busy: StudioBridge.PreviewBusyException) {
            throw ToolkitException("PREVIEW_BUSY", busy.message.orEmpty(), retrySameArguments = true)
        }
        return JsonParser().parse(response.toString()).asJsonObject.apply {
            if (action == "schema") {
                McpNativeLayout.describe(this)
                McpStudioProject.describe(this)
                runtime.keys.forEach { actionName -> getAsJsonArray("actions")?.add(actionName) }
                addProperty("runtimeRules", runtimeRules())
            }
            // Keep the app build separate from the design format in regression reports.
            if (request.optInt("offset", 0) == 0) addProperty("build", com.jdkshen.aijspro.BuildConfig.VERSION_NAME)
        }
    }

    /** discoveryStatus 的五种文案来自 StudioLiveChannel，与手机工作室对话框同源。 */
    private fun runtimeRules(): String =
        "runtime_targets 找本应用运行窗口（与 viewhost_control 的 ID 独立）。discoveryStatus：" +
            listOf("READY", "NO_ENDPOINT", "NO_WINDOW", "WINDOW_NOT_READY", "UNAVAILABLE").joinToString("；") {
                "$it（${StudioLiveChannel.DiscoveryReason.reason(it)}）"
            } +
            "。runtime_import(targetId) 取独立底稿；runtime_match(targetId,document,pageId?) 对照真实控件。核对后 runtime_begin(targetId,queryId,indices) 获取 token。runtime_move(targetId,token,changes=[{index,dx,dy,dw,dh}]) 临时预览，增量基于开始时 dp。完成或出错请 runtime_end(targetId,token,keep=false) 复原。不会保存文件。"

    fun checkedPath(path: String): String {
        require(path.isNotBlank() && path.length <= 4096 && path.none { it.isISOControl() } &&
            path.replace('\\','/').split('/').none { it == ".." }) { "path 应在脚本目录内，不能含 .. 或控制字符" }
        return path
    }

    private fun scriptRequest(args: JsonObject, action: String, allowed: Set<String>): JSONObject {
        val request = JSONObject().put("action", action)
        if (action in runtime) runtimeArgs(args,request,allowed)
        val projectPreview = action == "project_preview"
        if (projectPreview) {
            require(args.has("path") xor args.has("source")) { "project_preview 需要 path 或 source，二选一" }
            require(!args.has("source") || !args.has("layoutId")) { "source 预览不能指定 layoutId" }
            val output = if (args.has("output")) args.string("output") else "image"
            require(output in setOf("table","image")) { "output 应为 table 或 image" }
            require(output == "table" || (!args.has("offset") && !args.has("limit"))) { "仅 table 支持分页" }
            request.put("output",output)
        }
        if ("expectedSha256" in allowed) {
            val hash = args.string("expectedSha256")
            require(hash.matches(Regex("[0-9a-fA-F]{64}"))) { "expectedSha256 需要 64 位十六进制文件版本" }
            request.put("expectedSha256",hash.lowercase())
        }
        if ("path" in allowed && (!projectPreview || args.has("path"))) request.put("path", checkedPath(args.string("path")))
        if ("layoutId" in allowed && (!projectPreview || args.has("layoutId"))) {
            val id = args.string("layoutId")
            require(McpStudioProject.layoutId.matches(id)) { "layoutId 请使用 project_scan 返回的布局标识" }
            request.put("layoutId", id)
        }
        if (action == "project_import") request.put("version", 2)
        if (args.has("version") && "version" in allowed) request.put("version", args.integer("version", 1..2))
        if (args.has("example")) {
            require(args.string("example") == "patterns" && request.optInt("version",2) == 2) { "example=patterns 需要 v2" }
            request.put("version",2).put("example","patterns")
        }
        if (args.has("widthDp")) request.put("widthDp", args.integer("widthDp", 240..800))
        if (action == "export") {
            val mode = if (args.has("mode")) args.string("mode") else "standalone"
            require(mode == "component" || mode == "standalone") { "mode 仅支持 component 或 standalone" }
            if (args.has("includeActions")) {
                val flag = args.get("includeActions")
                require(mode == "component" && flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean) {
                    "includeActions 仅用于组件导出，需布尔值"
                }
                request.put("includeActions", flag.asBoolean)
            }
            if (mode == "component") {
                require(args.has("pageId")) { "component 需要 pageId" }
                request.put("mode", mode)
            } else require(!args.has("pageId") && !args.has("widthDp")) { "pageId 与 widthDp 仅用于 component 模式" }
        }
        if (action == "preview") {
            val interaction = args.has("data") || args.has("clickId") || args.has("steps")
            val output = if (args.has("output")) args.string("output") else if (interaction) "image" else "table"
            require(output == "image" || output == "table" && !interaction) { "preview 使用 table 或 image，data、clickId 和 steps 需要 image" }
            if (args.has("steps")) {
                require(!args.has("clickId")) { "steps 与 clickId 只能选择一种" }
                val steps = args.get("steps")
                require(steps.isJsonArray && steps.asJsonArray.size() in 1..32) { "steps 需要 1 到 32 步" }
                steps.asJsonArray.forEachIndexed { index, step ->
                    require(step.isJsonObject && step.asJsonObject.entrySet().all {
                        it.key in setOf("op","id","value") && it.value.isJsonPrimitive && it.value.asString.length <= 512
                    }) { "steps[$index] 仅接受 op、id 及可选的 value，单项最多 512 字符" }
                    val item = step.asJsonObject
                    val op = item.get("op")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                    val id = item.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                    require(id != null && id.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,31}"))) { "steps[$index].id 需要有效的控件 ID" }
                    val value = item.get("value")?.asJsonPrimitive
                    when (op) {
                        "click" -> require(value == null) { "steps[$index] 点击不传 value" }
                        "input" -> require(value?.isString == true) { "steps[$index].value 需要字符串" }
                        "slide" -> require(value?.isNumber == true && (value.asString.toIntOrNull() ?: -1) in 0..100) { "steps[$index].value 需要 0 至 100 的整数" }
                        "check" -> require(value?.isBoolean == true) { "steps[$index].value 需要布尔值" }
                        else -> throw IllegalArgumentException("steps[$index].op 需要 click、input、slide 或 check")
                    }
                }
                request.put("steps", org.json.JSONArray(steps.toString()))
            }
            if (output == "image") request.put("output", output)
            if (args.has("clickId")) {
                val id = args.string("clickId")
                require(id.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,31}"))) { "clickId 需要有效的控件 ID" }
                request.put("clickId", id)
            }
            if (args.has("dataMode")) {
                val mode = args.string("dataMode")
                require(args.has("data") && mode in setOf("strict", "partial")) { "dataMode 需要 data，取 strict 或 partial" }
                request.put("dataMode", mode)
            }
            if (args.has("data")) {
                val data = args.get("data")
                require(data.isJsonObject && data.asJsonObject.size() <= 128 &&
                    data.asJsonObject.entrySet().all { it.value.isJsonPrimitive && it.key.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,31}")) && it.value.asString.length <= 512 }
                ) { "data 仅接受控件 ID 对应的文本、数字或布尔值，每项最长 512 字符" }
                request.put("data", JSONObject(data.toString()))
            }
        }
        if (args.has("pageId")) {
            val page = args.string("pageId")
            require(page.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,31}"))) { "pageId 需要有效的页面 ID" }
            request.put("pageId", page)
        }
        if ("document" in allowed && (action != "import_stitch" || args.has("document"))) {
            val value = args.get("document")
            // Keep raw strings intact so that the strict Studio parser catches duplicate keys.
            val raw = if (value != null && value.isJsonObject) {
                checkDepth(value, 0)
                value.toString()
            } else args.string("document")
            require(raw.isNotBlank()) { "document 不能为空" }
            request.put("document", raw)
        }
        if (action == "edit") {
            val op = args.get("operation")
            require(op != null && op.isJsonObject) { "edit 需要 operation 对象" }
            checkDepth(op, 0)
            val raw = op.toString()
            require(raw.toByteArray(Charsets.UTF_8).size <= 128 * 1024) { "operation 超过 128 KiB" }
            request.put("operation", JSONObject(raw))
        }
        if ("source" in allowed && (!projectPreview || args.has("source"))) {
            val source = args.string("source")
            require(source.isNotBlank() && source.toByteArray(Charsets.UTF_8).size <= SOURCE_BYTES) {
                "source 需要非空正文，最大 256 KiB"
            }
            request.put("source", source)
        }
        if (action == "export" || args.has("engine")) {
            val engine = args.string("engine").lowercase()
            require(engine in engines) { "engine 应为 rhino、quickjs 或 node" }
            request.put("engine", if (engine == "nodejs" || engine == "node24") "node" else engine)
        }
        if (args.has("title")) {
            val title = args.string("title")
            require(title.length <= 50 && title.none { it.isISOControl() }) { "title 最长 50，不能含控制字符" }
            request.put("title", title)
        }
        if (args.has("includeDocument") && "includeDocument" in allowed) {
            val flag = args.get("includeDocument")
            require(flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean) { "includeDocument 必须为布尔值" }
            request.put("includeDocument", flag.asBoolean)
        }
        if (args.has("offset")) request.put("offset", args.integer("offset", 0..Int.MAX_VALUE))
        if (args.has("limit")) request.put("limit", args.integer("limit", when (action) {
            "preview", "project_preview" -> 1..32
            "project_scan" -> 1..64
            else -> 1..8192
        }))
        return request
    }

    private fun runtimeArgs(args: JsonObject,request: JSONObject,allowed: Set<String>) {
        for (name in listOf("targetId","queryId","token")) if (name in allowed) {
            val key = args.string(name)
            val pattern = if (name=="targetId") "[0-9]{1,10}:[0-9a-fA-F-]{36}" else "[0-9a-fA-F-]{36}"
            require(key.matches(Regex(pattern))) { "$name 请使用上一步返回的窗口或联动标识" }
            request.put(name,key)
        }
        for (name in listOf("indices","changes")) if (name in allowed) {
            val list=args.get(name)
            require(list!=null && list.isJsonArray && list.asJsonArray.size() in 1..128) { "$name 需要 1 到 128 项" }
            val seen=mutableSetOf<Int>()
            val array=org.json.JSONArray()
            list.asJsonArray.forEach { entry ->
                if (name=="indices") {
                    require(entry.isJsonPrimitive && entry.asJsonPrimitive.isNumber) { "indices 必须为整数" }
                    val index=entry.asString.toIntOrNull()
                    require(index!=null && index in 0..299 && seen.add(index)) { "联动索引无效或重复" }
                    array.put(index)
                } else {
                    require(entry.isJsonObject && entry.asJsonObject.keySet().all { it in setOf("index","dx","dy","dw","dh") }) {
                        "changes 仅接受 index、dx、dy、dw、dh"
                    }
                    val item=entry.asJsonObject
                    val index=item.integer("index",0..299)
                    require(seen.add(index)) { "联动索引重复" }
                    val change=JSONObject().put("index",index)
                    for (axis in listOf("dx","dy","dw","dh")) change.put(axis,if (item.has(axis)) item.integer(axis,-2400..2400) else 0)
                    array.put(change)
                }
            }
            request.put(name,array)
        }
        if (args.has("keep")) {
            val keep=args.get("keep")
            require(keep.isJsonPrimitive && keep.asJsonPrimitive.isBoolean) { "keep 必须为布尔值" }
            request.put("keep",keep.asBoolean)
        }
    }

    private fun JsonObject.string(name: String): String {
        val value = get(name)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$name 必须为字符串" }
        return value.asString
    }

    private fun JsonObject.integer(name: String, range: IntRange): Int {
        val value = get(name)
        val n = if (value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber) value.asString.toIntOrNull() else null
        require(n != null && n in range) { "$name 必须为 $range 范围内的整数" }
        return n
    }

    // Six nested v2 containers include children arrays. Guard before serializing a client object.
    private fun checkDepth(value: JsonElement, depth: Int) {
        require(depth <= 20) { "工作室参数嵌套过深" }
        if (value.isJsonObject) value.asJsonObject.entrySet().forEach { checkDepth(it.value, depth + 1) }
        if (value.isJsonArray) value.asJsonArray.forEach { checkDepth(it, depth + 1) }
    }
}
