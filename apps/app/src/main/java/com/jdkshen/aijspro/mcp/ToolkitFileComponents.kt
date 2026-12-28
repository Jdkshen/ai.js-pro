package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** File-form script components; deliberately separate from the reverse-engineering toolchain. */
internal object ToolkitFileComponents {
    val descriptions = linkedMapOf(
        "file_component_list" to "列出文件组件版本、active、问题和下载状态。apk-template 是独立 APK 运行时模板，apkbuilder 是打包 SDK，yolo-sample 是 QuickJS 目标检测示例模型，ffmpeg 是音视频组件（org.autojs.plugin.ffmpeg）。只读，不触发下载。",
        "file_component_install" to "从MCP操作目录内的组件ZIP安装OCR/apkbuilder等文件组件，校验清单/摘要后原子激活。path是手机路径；可选id校验身份、replaceExisting修复同版。默认后台jobId，用apk_job_status/result读取结果。不安装APK，不运行组件代码。",
        "file_component_deactivate" to "停用指定文件组件id并清除旧下载ready状态；不删除正在使用的库、不停止其它脚本。已加载native可能需重启才能释放。",
        "file_component_remove" to "Android 8+删除指定文件组件id的全部本地版本和已确认身份的下载缓存，不删除脚本项目或其它组件。下载/安装繁忙返回COMPONENT_BUSY；任意文件组件被进程加载时保守返回COMPONENT_IN_USE，需停止脚本并重启后重试。保留锁和idle状态；无法确认归属的断点保留并返回warnings。",
        "file_component_auto_status" to "读取指定文件组件id的跨进程自动下载状态、失败码、重试时间和ownerPid；只读。未开始下载也返回真实idle。",
        "file_component_download" to "从组件目录下载安装指定 id。预装三引擎共用打包模板用 apk-template，打包 SDK 用 apkbuilder，YOLO 示例模型用 yolo-sample，音视频处理用 ffmpeg（arm64-v8a，主程序 1829 起）。相同 id 复用下载任务。state=failed 或退避期（retryInMs>0）时 retry=false 不会启动新尝试，只返回当前状态；retry=true 表示显式修复或重试终态失败。用 file_component_auto_status 核实安装状态。"
    )
    val names=descriptions.keys.toList()
    fun schema(name:String):JsonObject {
        val p=JsonObject();val required=ArrayList<String>()
        fun field(key:String,type:String,needed:Boolean=false){p.add(key,ToolkitIo.json("type" to type));if(needed)required+=key}
        if(name!="file_component_list")field("id","string",name!="file_component_install")
        if(name=="file_component_install") {
            field("path","string",true);field("replaceExisting","boolean");field("background","boolean")
            p.add("timeoutSeconds",ToolkitIo.json("type" to "integer","minimum" to 1,"maximum" to 1800,"default" to 300))
        }
        if(name=="file_component_download")field("retry","boolean")
        return ToolkitIo.json("type" to "object","properties" to p,"required" to required,"additionalProperties" to false)
    }
    fun validate(name:String,args:JsonObject) {
        require(name in names){"未知文件组件工具"};val s=schema(name);val p=s.getAsJsonObject("properties")
        require(args.keySet().all{it in p.keySet()}){"未知参数"}
        s.getAsJsonArray("required").forEach { require(args.has(it.asString)){"缺少${it.asString}"} }
        args.entrySet().forEach{(key,_)->when(p.getAsJsonObject(key).tString("type")){
            "string"->args.tString(key);"boolean"->args.tBool(key);"integer"->args.tInt(key,300,1,1800)
        }}
        if(args.has("id"))require(ToolkitFileComponentRemover.isPublicComponentId(args.tString("id"))){"组件id无效"}
    }
    fun definitions()=JsonArray().apply { names.forEach { name ->add(ToolkitIo.json(
        "name" to name,"description" to descriptions.getValue(name),"category" to "toolkit","categoryTitle" to "文件组件管理",
        "inputSchema" to schema(name),"annotations" to ToolkitIo.json("readOnlyHint" to (name in setOf("file_component_list","file_component_auto_status"))),
        "_meta" to ToolkitIo.json("aijs" to ToolkitIo.json("componentKind" to "file-form","backgroundDefault" to (name=="file_component_install"),
            "resultTools" to if(name=="file_component_install")listOf("apk_job_status","apk_job_result","apk_job_cancel")else emptyList<String>())))) } }
}
