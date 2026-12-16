package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonObject
import org.json.JSONObject
import java.io.File

/** Skill text is reference material, never a command or an automatic grant. */
object McpSkillLibrary {
    private const val MAX = 128*1024
    private val validName = Regex("[\\p{L}\\p{N}_-]{1,64}")
    private val engines = "Rhino / QuickJS / Node.js"
    private data class Book(val name: String, val source: String, val text: String,
                            val description: String, val engine: String = engines, val version: String = "1") {
        val hash by lazy { ToolkitIo.version(text.toByteArray()) }
        fun info() = ToolkitIo.json("name" to name,"source" to source,"description" to description.take(160),
            "sha256" to hash,"engines" to engine.take(100),"version" to version.take(64))
    }
    private val builtins = listOf(
        "aijs-development" to ("审阅后再应用改动" to "先用 get_status 核对目录和 deviceId。workspace_open 后读 workspace_read 的 fileRevision，局部改动用 workspace_edit_file，多个文件用 workspace_write_files。\n\nworkspace_diff 传 details=true，沿 nextCursor 读完。workspace_request_apply 回传 expectedStagedRevision。需手机确认时传 reviewOnPhone=true。冲突要重新审阅。应用后运行回归，有问题从手机 MCP 的应用历史回退。"),
        "aijs-engine-selection" to ("按脚本依赖选择引擎" to "先看项目入口及引擎声明。传统 XML UI 与 Java 互操作优先核对 Rhino，轻量脚本可选 QuickJS，依赖 npm 和 Node 标准库的项目选 Node.js。\n\n先 list_engines，再用 probe_engine_api 核对实际入口，查看 read_api_doc 的签名。入口存在仍需用最小样例验证参数、异步回调和退出。"),
        "aijs-ui" to ("原生布局与小屏验证" to "用 ui_studio 先 validate，再 preview。分别检查 valid 与 layoutOk，核对窄屏换行、深浅色、父容器裁切及点击区域。旧脚本保留控件 ID 和业务监听，回写前先取差异。\n\n预览动作属于模拟。用真实窗口回读状态，测试停止后窗口和回调是否释放。"),
        "aijs-automation" to ("在授权环境核对自动化结果" to "get_ui_layout 先取 windowId、包名和显示目标。ui_find、ui_click 复用同一目标，切窗后重新取树。录屏和系统权限由用户确认。\n\n截图比对需核对预期像素或节点变化，不能单凭新时间戳断言成功。保留必要的测试证据，避免采集无关页面。"),
        "aijs-terminal" to ("确认编译环境和工作目录" to "先 get_build_tools 核对手机上的 JDK、SDK 和 Gradle。终端命令显式指定 workingDirectory，区分手机应用终端和电脑环境。\n\nterminal_exec 返回任务后增量读取输出，记录首个失败任务、首个异常和退出码。长任务按任务 ID 查询或停止。"),
        "aijs-apk-build" to ("签名打包与安装核验" to "先核对项目入口、引擎、包名、版本、模板组件和证书摘要。试包单独标记。apk_install 只提交请求，保留系统确认。\n\n用 apk_install_status 查询 installationId，核对目标版本和 installationConfirmed。安装结果待核实时先查系统，避免重复提交。"),
        "aijs-apk-analysis" to ("核对自有 APK 的版本差异" to "分别用 apk_workspace_open 打开两个自有测试包。apk_compare_versions 传 beforeWorkspaceId 和 afterWorkspaceId，按 area 分页查看签名、权限、条目、资源和方法。\n\n记录扫描范围。未完整解析的部分需要单独核对，不可据此认定删除。"),
        "aijs-debug" to ("按执行编号追踪错误" to "run_script 后保存 executionId。wait_execution 有限等待，get_execution 按 afterLogId 取日志。优先定位第一处异常及源文件行号。\n\n失败后可用 execution_archive 保存日志和必要的报告，execution_artifacts 查清单。重试前先确认旧任务已经结束。"),
        "aijs-mcp-efficient" to ("按需读取工具说明和结果" to "用 tool_schema 只查目标工具。learn_aijspro_skill 按章节读取，skills_list 只列摘要，skill_read 指定来源续读。\n\n保留 nextOffset、sha256 和来源，内容变化后从头读取。请求共用 expectedDeviceId，文件修改优先合并到一次批次，避免重复发送全文。")
    ).map { (name,content) -> Book(name,"builtin","# "+content.first+"\n\n"+content.second,content.first) }

    internal fun page(text: String, args: JsonObject, source: String): JsonObject {
        val hash = ToolkitIo.version(text.toByteArray())
        if (args.has("expectedSha256") && args.tString("expectedSha256") != hash)
            throw ToolkitException("CONTENT_CHANGED","内容已更新，请从头读取","expectedSha256")
        val start = args.tInt("offset",0,0,text.length)
        require(start == text.length || !text[start].isLowSurrogate()) { "offset 位于字符中间" }
        var end = minOf(text.length,start+args.tInt("maxChars",12000,1,16000))
        if (end < text.length && text[end].isLowSurrogate()) end += if (end == start+1) 1 else -1
        return ToolkitIo.json("source" to source,"sha256" to hash,"text" to text.substring(start,end),
            "offset" to start,"totalChars" to text.length,"truncated" to (end < text.length)).apply {
            if (end < text.length) addProperty("nextOffset",end)
        }
    }

    private fun library(context: Context) = File(context.filesDir,"mcp/personal-skills")
    private fun books(dir: File, personal: File, source: String): List<Book> {
        val output = mutableListOf<Book>()
        var bytes = 0L
        var scanned = 0L
        fun add(file: File, name: String?, own: Boolean) {
            if (!file.isFile || file.absoluteFile != file.canonicalFile || file.length() > MAX ||
                (name != null && !validName.matches(name))) return
            scanned += file.length()
            if (scanned > 16*1024*1024 && !own) return
            val text = runCatching { file.readBytes().decodeToString(throwOnInvalidSequence=true) }.getOrNull() ?: return
            val lines = text.removePrefix("\uFEFF").take(8192).lines()
            val header = if (lines.first() == "---" && "---" in lines.drop(1)) {
                lines.drop(1).takeWhile { it != "---" }.associate {
                    it.substringBefore(':').trim() to it.substringAfter(':',"").trim().trim('"','\'')
                }
            } else emptyMap()
            val id = name ?: header["name"] ?: return
            if (!validName.matches(id)) return
            if (name == null && header["skill"] != "true" && header["type"] != "skill" && header["kind"] != "skill") return
            if (!own && header["name"] != null && header["name"] != id) return
            bytes += file.length()
            require(bytes <= 4*1024*1024 && output.size < 256) { "技能书超过 256 本或 4 MiB" }
            val desc = header["description"] ?: lines.firstOrNull { it.isNotBlank() && it != "---" }.orEmpty()
            output.add(Book(id,if (own) "personal" else "project",text,desc,
                header["engines"] ?: header["compatibleWith"] ?: engines,header["version"] ?: "1"))
        }
        if (source.isEmpty() || source == "project") {
            File(dir,"skills").listFiles()?.sortedBy { it.name }?.forEach { add(File(it,"SKILL.md"),it.name,false) }
            File(dir,"docs").listFiles()?.filter { it.extension == "md" }?.sortedBy { it.name }?.forEach { add(it,null,false) }
        }
        if (source.isEmpty() || source == "personal")
            personal.listFiles()?.filter { it.extension == "md" }?.sortedBy { it.name }?.forEach { add(it,it.nameWithoutExtension,true) }
        if (source.isEmpty() || source == "builtin") output.addAll(builtins)
        return output.distinctBy { it.source to it.name }
    }

    @Synchronized internal fun query(root: File, personal: File, args: JsonObject, read: Boolean): JsonObject {
        val project = McpPathRules.resolve(root,args.tString("projectPath",""))
        require(project.isDirectory) { "项目目录不存在" }
        val source = args.tString("source","")
        require(source in setOf("","builtin","project","personal")) { "技能来源无效" }
        val key = ToolkitIo.version(project.canonicalPath.toByteArray()).take(20)
        require(!args.has("expectedProjectId") || args.tString("expectedProjectId") == key) { "项目已切换，请重新查询" }
        val all = books(project,personal,source)
        if (!read) {
            val q = args.tString("query","")
            val matches = all.filter { it.name.contains(q,true) || it.description.contains(q,true) }
            val start = args.tInt("offset",0,0,matches.size)
            val slice = matches.drop(start).take(args.tInt("limit",24,1,64))
            return ToolkitIo.json("projectId" to key,"items" to slice.map { it.info() },"total" to matches.size).apply {
                if (start+slice.size < matches.size) addProperty("nextOffset",start+slice.size)
            }
        }
        val name = args.tString("name")
        val item = all.firstOrNull { it.name == name } ?: throw IllegalArgumentException("技能书不存在")
        if (args.tInt("offset",0)>0) require(source.isNotEmpty() && args.has("expectedSha256") &&
            (source != "project" || args.has("expectedProjectId"))) { "续读须固定 source、expectedSha256 和项目来源的 expectedProjectId" }
        return page(item.text,args,item.source).apply {
            addProperty("name",name); addProperty("projectId",key); addProperty("engines",item.engine); addProperty("version",item.version)
        }
    }
    internal fun query(context: Context, root: File, args: JsonObject, read: Boolean) = query(root,library(context),args,read)

    @JvmStatic @Synchronized fun call(context: Context, args: JSONObject): JSONObject =
        local(library(context),args)

    internal fun local(dir: File, args: JSONObject): JSONObject {
        val action = args.getString("action")
        if (action == "list") {
            val all = books(dir,dir,"personal") + builtins
            return JSONObject(ToolkitIo.json("items" to all.map { it.info() }).toString())
        }
        val name = args.getString("name")
        require(validName.matches(name)) { "技能书名须为 1–64 个字母、数字、汉字、下划线或短横线" }
        if (action == "read") {
            val source = args.getString("source")
            require(source == "personal" || source == "builtin")
            val item = books(dir,dir,source).first { it.name == name }
            return JSONObject(item.info().toString()).put("text",item.text)
        }
        val file = File(dir,"$name.md")
        val expected = args.optString("expectedSha256")
        check(if (file.isFile) ToolkitIo.version(file.readBytes()) == expected else expected.isEmpty()) {
            "CONTENT_CHANGED 个人收藏已变化，请重新打开"
        }
        when (action) {
            "save" -> {
                val bytes = args.getString("text").also { require(it.isNotBlank()) { "内容不能为空" } }.toByteArray()
                val others = dir.listFiles().orEmpty().filter { it.extension == "md" && it != file }
                require(bytes.size <= MAX && others.size < 128 && others.sumOf { it.length() } + bytes.size <= 2*1024*1024) {
                    "单本限制 128 KiB，个人库限制 128 本及 2 MiB"
                }
                dir.mkdirs()
                val tmp = File.createTempFile("skill-", ".tmp",dir)
                try { tmp.writeBytes(bytes); McpStagingFile.replace(tmp,file) } finally { tmp.delete() }
            }
            "delete" -> check(file.delete()) { "删除失败" }
            else -> throw IllegalArgumentException("操作无效")
        }
        return JSONObject().put("ok",true)
    }
}
