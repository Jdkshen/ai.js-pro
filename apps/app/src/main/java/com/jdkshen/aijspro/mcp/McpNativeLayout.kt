package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonObject
import com.jdkshen.aijspro.ui.editor.NativeLayoutBuild
import com.jdkshen.aijspro.ui.editor.NativeLayoutDocument
import com.jdkshen.aijspro.ui.editor.NativeLayoutFiles
import com.jdkshen.aijspro.ui.editor.NativeLayoutImage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Native Android projects share ui_studio discovery, not the script import/export path. */
internal object McpNativeLayout {
    private val fileArgs = setOf("path", "expectedSha256")
    val actions = linkedMapOf(
        "android_read" to fileArgs + setOf("offset", "limit", "nodeOffset", "nodeLimit"),
        "android_preview" to fileArgs + setOf("widthDp", "heightDp", "dark", "source", "edits"),
        "android_edit" to fileArgs + setOf("edits", "offset", "limit"),
        "android_apply" to fileArgs + "edits",
        "android_rollback" to fileArgs,
        "android_build" to fileArgs + "confirmBuild",
        "android_build_status" to setOf("jobId"),
    )
    private const val HASH = "^[A-Fa-f0-9]{64}$"
    private const val JOB = "^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$"
    private const val EXAMPLE = """[{"id":"title","attrs":{"android:text":"新标题","android:padding":null}}]"""
    private const val RULES =
        "Android XML 传 path=项目/app/src/main/res/layout/activity_main.xml。android_read 返回 source、nodes、sha256。" +
        "android_edit 传 edits=$EXAMPLE 只看 diff，安卓控件 ID 缺失/重复时用 nodes 中的路径 ID。" +
        "android_preview 可传 source 或 edits 临时看 PNG，可选 widthDp、heightDp、dark。" +
        "android_apply 重传 edits 和 expectedSha256=原文件 sha256 才写入。android_rollback 用写入后的 sha256 回滚。" +
        "android_build 会执行工程构建代码，仅可信工程可传 confirmBuild=true 和当前 expectedSha256，" +
        "android_build_status 用 jobId 查询。构建成功不代表已安装。"

    fun properties(): JsonObject = ToolkitIo.json(
        "expectedSha256" to ToolkitIo.json("type" to "string", "pattern" to HASH,
            "description" to "android_read 返回的当前文件 sha256。写入、回滚、构建必填，可在翻页、预览及试改时校验"),
        "edits" to ToolkitIo.json("type" to "array", "minItems" to 1, "maxItems" to 128,
            "description" to "布局属性变更，例如 $EXAMPLE。仅限设计属性，字符串写入，null 移除",
            "items" to ToolkitIo.json("type" to "object", "required" to listOf("id","attrs"),
                "additionalProperties" to false, "properties" to ToolkitIo.json(
                    "id" to ToolkitIo.json("type" to "string", "minLength" to 1),
                    "attrs" to ToolkitIo.json("type" to "object", "minProperties" to 1,
                        "additionalProperties" to ToolkitIo.json("anyOf" to listOf(
                            ToolkitIo.json("type" to "string"), ToolkitIo.json("type" to "null"))))))),
        "nodeOffset" to ToolkitIo.json("type" to "integer", "minimum" to 0,
            "description" to "android_read 的节点起点，用 nextNodeOffset 继续"),
        "nodeLimit" to ToolkitIo.json("type" to "integer", "minimum" to 0, "maximum" to 32,
            "description" to "android_read 默认 16 个节点，传 0 只读源码"),
        "heightDp" to ToolkitIo.json("type" to "integer", "minimum" to 240, "maximum" to 1200,
            "description" to "android_preview 高度，默认 720dp。可与 widthDp 对调预览横屏"),
        "dark" to ToolkitIo.json("type" to "boolean", "description" to "android_preview 深色预览，默认 false"),
        "confirmBuild" to ToolkitIo.json("type" to "boolean",
            "description" to "android_build 必须为 true。构建可能执行项目中的 Gradle 脚本，仅对已信任的工程使用"),
        "jobId" to ToolkitIo.json("type" to "string", "pattern" to JOB,
            "description" to "android_build_status 使用 android_build 返回的任务 ID"),
    )

    fun describe(result: JsonObject) {
        val list = result.getAsJsonArray("actions") ?: return
        actions.keys.forEach { list.add(it) }
        result.addProperty("androidRules", RULES)
    }

    fun request(action: String, args: JsonObject): JSONObject {
        val request = JSONObject().put("action", action)
        fun string(key: String): String {
            val value = args[key]
            require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$key 必须为字符串" }
            return value.asString
        }
        fun integer(key: String, range: IntRange) {
            val value = args[key] ?: return
            val n = if (value.isJsonPrimitive && value.asJsonPrimitive.isNumber) value.asString.toIntOrNull() else null
            require(n != null && n in range) { "$key 必须为 $range 范围内的整数" }
            request.put(key, n)
        }
        if (action == "android_build_status") {
            val id = string("jobId")
            require(id.matches(Regex(JOB))) { "jobId 需要 android_build 返回的 UUID" }
            return request.put("jobId", id)
        }
        request.put("path", McpUiStudio.checkedPath(string("path")))
        if (args.has("expectedSha256") || action in setOf("android_apply","android_rollback","android_build")) {
            val hash = string("expectedSha256")
            require(hash.matches(Regex(HASH))) { "expectedSha256 需要 64 位十六进制文件版本" }
            request.put("expectedSha256", hash.lowercase())
        }
        if (action == "android_build") {
            val confirm = args["confirmBuild"]
            require(confirm != null && confirm.isJsonPrimitive && confirm.asJsonPrimitive.isBoolean && confirm.asBoolean) {
                "构建会执行项目代码。仅对可信工程传 confirmBuild=true"
            }
            request.put("confirmBuild",true)
        }
        integer("offset", 0..Int.MAX_VALUE)
        integer("limit", 1..8192)
        integer("nodeOffset", 0..Int.MAX_VALUE)
        integer("nodeLimit", 0..32)
        integer("widthDp", 240..960)
        integer("heightDp", 240..1200)
        if (args.has("dark")) {
            val dark = args["dark"]
            require(dark.isJsonPrimitive && dark.asJsonPrimitive.isBoolean) { "dark 必须为布尔值" }
            request.put("dark", dark.asBoolean)
        }
        if (args.has("source")) {
            require(!args.has("edits")) { "预览只能选择 source 或 edits" }
            val source = string("source")
            require(source.isNotBlank() && source.toByteArray().size <= 256 * 1024) { "source 需要非空 XML，最多 256 KiB" }
            request.put("source",source)
        }
        if (args.has("edits") || action == "android_edit" || action == "android_apply") {
            val changes = args["edits"]
            require(changes != null && changes.isJsonArray && changes.asJsonArray.size() in 1..128) {
                "edits 需要 1 到 128 项属性修改"
            }
            // Check shape before serializing untrusted JSON. Preserve null to distinguish removal from "".
            var count = 0
            changes.asJsonArray.forEachIndexed { i, element ->
                require(element.isJsonObject && element.asJsonObject.keySet() == setOf("id","attrs")) {
                    "edits[$i] 只接受 id 和 attrs"
                }
                val entry = element.asJsonObject
                val id = entry["id"]
                require(id.isJsonPrimitive && id.asJsonPrimitive.isString && id.asString.isNotBlank()) { "edits[$i].id 需要控件 ID" }
                val attrs = entry["attrs"]
                require(attrs.isJsonObject && attrs.asJsonObject.size() > 0 && attrs.asJsonObject.entrySet().all {
                    it.key.isNotBlank() && (it.value.isJsonNull || it.value.isJsonPrimitive && it.value.asJsonPrimitive.isString)
                }) { "edits[$i].attrs 需要非空属性对象，值只能为字符串或 null" }
                count += attrs.asJsonObject.size()
                require(count <= 512) { "edits 合计最多修改 512 处属性" }
            }
            val raw = changes.toString()
            require(raw.toByteArray().size <= 256 * 1024) { "edits 超过 256 KiB" }
            request.put("edits", JSONArray(raw))
        }
        return request
    }

    private fun sourcePage(result: JSONObject, source: String, request: JSONObject) {
        val start = request.optInt("offset", 0)
        require(start in 0..source.length && (start == source.length || !source[start].isLowSurrogate())) {
            "offset 不在有效的 XML 字符边界内"
        }
        var end = minOf(start + request.optInt("limit",4096), source.length)
        if (end < source.length && source[end].isLowSurrogate()) end += if (end == start + 1) 1 else -1
        result.put("source", source.substring(start, end))
            .put("offset",start).put("total",source.length)
            .put("nextOffset",if (end == source.length) JSONObject.NULL else end)
    }

    private fun nodePage(result: JSONObject, doc: NativeLayoutDocument, request: JSONObject) {
        val start = request.optInt("nodeOffset",0)
        val count = request.optInt("nodeLimit",16)
        require(start in 0..doc.nodes.size) { "nodeOffset 超出布局节点范围" }
        val items = JSONArray()
        var budget = 12 * 1024
        for (i in start until minOf(doc.nodes.size, start + count)) {
            val node = doc.nodes[i]
            val attrs = JSONObject()
            var remaining = 1024
            for ((key,value) in node.attrs) {
                if (key.length + value.length > remaining) continue
                attrs.put(key,value)
                remaining -= key.length + value.length
            }
            val item = JSONObject().put("id",node.key).put("tag",node.tag)
                .put("parent",node.parent?.key ?: JSONObject.NULL).put("attrs",attrs)
            if (attrs.length() < node.attrs.size) item.put("attrsTruncated",true)
            budget -= item.toString().length
            if (budget < 0 && items.length() > 0) break
            items.put(item)
        }
        val next = start + items.length()
        result.put("nodes",items).put("nodeOffset",start).put("nodeCount",doc.nodes.size)
            .put("nextNodeOffset",if (next == doc.nodes.size || count == 0) JSONObject.NULL else next)
    }

    fun resolve(root: File, path: String): File {
        val file = McpPathRules.resolve(root,path,"路径超出脚本目录")
        val res = File(NativeLayoutFiles.root(file),"res")
        McpPathRules.resolve(root,res.path,"工程资源目录超出脚本目录")
        return file
    }

    fun execute(root: File, request: JSONObject, context: () -> Context): JSONObject {
        val action = request.getString("action")
        if (action == "android_build_status") {
            val status = NativeLayoutBuild.status(context(),request.getString("jobId"))
            McpPathRules.resolve(root,status.getString("project"),"构建任务不在当前操作目录")
            return status
        }
        val file = resolve(root,request.getString("path"))
        val layoutPath = file.relativeTo(root.canonicalFile).invariantSeparatorsPath
        val source = NativeLayoutFiles.read(file)
        val hash = NativeLayoutFiles.sha(source)
        if (request.has("expectedSha256") && hash != request.getString("expectedSha256")) {
            throw NativeLayoutFiles.VersionConflict("布局版本已变化，请重新 android_read 并核对差异")
        }
        val result = JSONObject().put("action",action).put("layoutPath",layoutPath).put("sha256",hash)
        when (action) {
            "android_build" -> {
                require(request.getBoolean("confirmBuild"))
                McpPathRules.resolve(root,NativeLayoutBuild.projectRoot(file).path,"构建工程超出脚本目录")
                return NativeLayoutBuild.start(context(),file,request.getString("expectedSha256"),root.canonicalFile)
            }
            "android_read" -> {
                sourcePage(result,source,request)
                nodePage(result,NativeLayoutDocument.parse(source),request)
            }
            "android_preview" -> {
                val draft = when {
                    request.has("source") -> request.getString("source")
                    request.has("edits") -> NativeLayoutDocument.parse(source).edit(request.getJSONArray("edits"))
                    else -> source
                }
                return NativeLayoutImage.preview(context(),file,NativeLayoutDocument.parse(draft),
                    request.optInt("widthDp",360),request.optInt("heightDp",720),request.optBoolean("dark",false))
                    .put("action",action).put("layoutPath",layoutPath).put("sha256",hash)
                    .put("previewSha256", NativeLayoutFiles.sha(draft)).put("temporary",draft != source)
            }
            "android_edit" -> {
                val draft = NativeLayoutDocument.parse(source).edit(request.getJSONArray("edits"))
                sourcePage(result,draft,request)
                if (request.optInt("offset",0)==0) result.put("diff",NativeLayoutDocument.diff(source,draft))
                result.put("resultSha256",NativeLayoutFiles.sha(draft)).put("applied",false)
            }
            "android_apply", "android_rollback" -> {
                val expected = request.getString("expectedSha256")
                val written = if (action == "android_rollback") {
                    NativeLayoutFiles.rollback(context(),file,expected)
                } else {
                    val draft = NativeLayoutDocument.parse(source).edit(request.getJSONArray("edits"))
                    NativeLayoutFiles.apply(context(),file,expected,draft)
                }
                result.put("previousSha256",hash).put("sha256",NativeLayoutFiles.sha(written))
                    .put("applied",written != source)
            }
            else -> throw IllegalArgumentException("未知原生布局操作")
        }
        return result
    }
}
