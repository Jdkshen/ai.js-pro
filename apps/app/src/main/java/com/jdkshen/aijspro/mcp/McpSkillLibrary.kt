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
    private fun builtin(name: String, title: String, body: String) = Book(
        name, "builtin", "# $title\n\n${body.trimIndent()}", title, version = McpServerMetadata.versionName()
    )

    private val builtins = listOf(
        builtin("aijs-development", "审阅、应用与回退代码改动", """
            1. 用 get_status 核对操作目录和 deviceId。workspace_open 传相对路径，记录 workspaceId。用 workspace_read 读取文件，保留 stagedRevision 和 fileRevision。
            2. workspace_edit_file 局部修改，workspace_write_files 批量暂存。插入示例见内置 aijs-code-edit。needsApply=true 时原文件尚未更新。
            3. workspace_diff 传 workspaceId 和 details=true，用 cursor 传回 nextCursor，审完所有变更。workspace_request_apply 用 expectedStagedRevision 传回审阅过的 stagedRevision。
            4. reviewOnPhone=true 会申请手机确认。pendingApproval=true 时仍在等待。确认 state=APPLIED 后再读文件、检查语法并回归。冲突时重读版本和差异，必要时从手机「应用历史」回退。
            5. 自建的冒烟测试或问题复现直接用 run_test 传 source，只写相对路径，核对 testCleanup.state。运行原项目或要保留输出用 run_script。
        """),
        builtin("aijs-code-edit", "写代码与插入：按行、按原文、文件首尾", """
            先用 workspace_open 打开 main.js，再用 workspace_read 传 workspaceId 和 path。把下例的三个占位值换成返回的工作区 ID、stagedRevision 和 fileRevision。调用 workspace_edit_file，在第 2 行前插入一整行。
            {"workspaceId":"<工作区 ID>","path":"main.js","expectedStagedRevision":"<暂存版本>","expectedFileRevision":"<文件版本>","mode":"insert_before_line","startLine":2,"writeText":"console.log('开始');"}

            - insert_before_line / insert_after_line 用 startLine 指定行号，从 1 开始，自动补分隔换行。file_search_text 的 lineNumber 可用于同版本原文。file_read_text 的 startLine 从 0 开始，不能直接当编辑行号。
            - insert_before_match / insert_after_match 改传能唯一定位的 matchText，所需换行写在 writeText 内。重复匹配时扩大原文范围。
            - prepend / append 在文件开头或末尾插入 writeText，不自动补换行。若首行是引擎声明，用 insert_after_line 插在第 1 行后。
            - 整文件暂存用 workspace_write 的 content。批量暂存用 workspace_write_files，每项指定不同 path、expectedFileRevision 和 op。插入用 op=edit，新增文件用 op=write、expectedFileRevision="<missing>" 和 content。

            工作区先 workspace_diff 审阅，再 workspace_request_apply。若明确需要直接改原文件，先 file_read_text 取得 encoding、targetVersion，再用 file_edit_text 把 mode、writeText 和定位参数放入 edits 数组。直接新建要求父目录已存在，可先用 workspace_mkdir 创建。新建传 encoding="utf-8"、targetVersion="missing" 和唯一一项 write_target。版本冲突时先重读，勿改用整份覆盖。
        """),
        builtin("aijs-engine-selection", "选择引擎并核对 API", """
            看项目入口、首行声明和依赖。传统 XML UI 与 Java 互操作先核对 Rhino，轻量脚本可选 QuickJS，依赖 npm 或 Node 标准库时核对 Node.js。
            用 list_engines 确认引擎，search_api_docs 传 query 与 engine，read_api_doc 传 id、indexSha256。模块速查可把 matchedSection 作为 section 读取单个方法的参数、返回值、用法和 K40 验证范围。probe_engine_api 传 engine 和 name 探测入口，不执行 getter。check_syntax 传 engine 与 code 只检查语法。参数、异步回调与退出需用最小脚本验证。
        """),
        builtin("aijs-ui", "界面工作室、托管与小屏验证", """
            ui_studio 用 action 选择操作。旧项目先 project_scan，按 layoutId 用 project_import 导入。edit 后 validate 检查 valid 和 layoutOk，用 preview 配合 widthDp、output=image 看窄屏原图。保留控件 ID 与监听器，project_rewrite 检查差异，确认后才 project_apply。
            preview 中的点击是模拟。托管用 viewhost_control 的 query 核对 visibleBounds，tap 后重新查询。单页用 closeTarget，close 会关闭整场会话。检查 stillRunningExecutionIds，确认脚本和回调已释放。
        """),
        builtin("aijs-automation", "按窗口查找、点击、输入和截图", """
            在授权环境用 get_ui_layout 传 windowsOnly=true，核对 windowId、packageName 和 displayId。ui_find、ui_click、ui_input 沿用同一目标。切窗后重新取树，遇到重名控件先精确定位。虚拟屏另见内置 aijs-virtual-display。
            用 capture_screen 核对预期像素或回读节点变化，时间戳本身不能证明操作生效。录屏和系统权限由用户确认。只保留必要的测试证据。
        """),
        builtin("aijs-virtual-display", "虚拟屏三窗与内置 ADB 自动重连", """
            1. privilege_control 传 action=state，查看 selected、active、paired、autoReconnect、backendOnDemand、idleTimeoutMs、reconnectStatus。backendOnDemand=true 且 active=false 是待命，可直接发起开屏。查询状态不会拉起服务。内置 ADB 首次配对和开启自动重连均在手机「虚拟屏 → 连接设置」完成，配对码只在本机输入。也可选已授权的外部 Shizuku。切换服务前先保存工作并停止所有屏。
            2. 下列操作均用 vd_control 的 op。先 vdlist 核对 backend、手机尺寸和已有屏。vdstart 指定 slot（1 至 3），缺省沿用已有屏，新屏匹配手机。可显式传 w、h、dpi。
            3. 打开三窗用 {"op":"vdtriple","mode":"show"}。同脚本三屏运行用 mode=run 并传 path。检查 count 和 screens 中每屏的 ok、displayId 和 error。vdcompare 对比预览。
            4. vdscripts 按 displayId 查任务，vdscriptstop 传同屏的 displayId 和 runId 单独停止，确认后才按需 vdstop。末屏和命令、安装任务结束后，空闲 30 秒释放本应用的 Shell 服务。外部 Shizuku 主服务不受影响。重启后首次使用内置 ADB 自动重连需要已解锁、已开启自动重连和无线调试、配对仍有效。重新开屏和运行脚本，重新读取显示 ID。
            5. vdlist、vdstatus 和 vdstop 的 systemCheck.verified 表示系统显示列表与当前服务已核对。residuals 列出服务未关联的同名屏，仅凭名称无法确认归属。vdstop 用 displayId 锁定目标，成功时 stopVerified=true 只证明该屏已释放。若有残留，保存工作并停用三屏，在手机「虚拟屏 → 检查旧服务」确认处理。普通查询不会启动 Shell。测帧用 vdfps 并带 displayId 或 slot，appLayerFps 是该屏应用图层的呈现帧率，previewFps 是节能小窗采样。
        """),
        builtin("aijs-file-transfer", "大文件上传、下载、断点续传与校验", """
            先调用 file_transfer_guide，platform 选 powershell 或 posix。电脑用系统 curl 直传，只使用同源 streamUrl 或 streamPath。文件内容无需经过对话。
            上传用 file_upload 传手机 path、本地字节数 size 和整文件 sha256。用 file_resume 传 transferId 查询手机已收的 offset，从该字节续传。
            下载用 file_download 传手机 path，本地以独立临时文件的实际长度续传。核对完整 size、sha256 后再确认。
            双向都要调用 file_resume 传 transferId、action=finish 并确认 complete=true。下载成功后才重命名临时文件。校验失败可用 action=cancel 取消并重传。
        """),
        builtin("aijs-terminal", "手机终端、编译环境与任务日志", """
            用 get_build_tools 检查手机终端的编译工具和组件状态。terminal_exec 指定操作目录内的 workingDirectory。backend=app 是普通应用身份，adb 需内置 ADB 已启动或已开启按需自动重连，shizuku 需已授权的外部服务。区分手机与电脑环境。
            用 jobId 调 terminal_read，offset 传上次 nextOffset。truncated=true 表示旧输出已淘汰。记录首个失败任务、异常和退出码。terminal_stop 后继续查 processActive，确认进程组清理完成。
        """),
        builtin("aijs-apk-build", "签名打包与安装核验", """
            先核对项目入口、引擎、包名、版本、模板组件和证书摘要。试包单独标记，安装前确认目标版本与产物。
            apk_install 传 path 提交请求，记录 installationId。由用户在系统界面确认。用 apk_install_status 查询，只有 installed 且 installationConfirmed=true 才确认安装。unverified 时核对系统信息，避免重复提交。
        """),
        builtin("aijs-apk-analysis", "核对自有 APK 的版本差异", """
            分别用 apk_workspace_open 打开两版自有测试包。apk_compare_versions 传 beforeWorkspaceId 和 afterWorkspaceId，按 area 查看签名、权限、条目、资源和方法。
            按分区的 nextOffset 续读，记录扫描范围。complete=false 时单独核对未解析部分，避免将其误判为删除。
        """),
        builtin("aijs-debug", "脚本测试自动清理与错误追踪", """
            AI 自建的临时测试、冒烟验证和问题复现主动用 run_test，无需用户提醒。传 source 或 code，可选 engine（Rhino、QuickJS、Node.js）。只写本次私有工作目录内的相对路径。
            {"name":"run_test","arguments":{"engine":"quickjs","source":"files.write('./probe.txt', 'ok'); console.log(files.read('./probe.txt'));","includeLogs":true}}

            run_test 强制开启测试模式，默认 wait=true。普通运行、原项目文件、指定工作目录或需要保留输出用 run_script。兼容 run_script 传 source 和 testMode=true。两者 timeoutSeconds 均为 1～600 秒，默认 60。轻量地址查日志传 includeLogs=true。
            保存 executionId。timedOut=true、断线或 STOPPING 后脚本可能仍在运行。用 wait_execution 确认终态，get_execution 续读日志时把 nextAfterLogId 作为 afterLogId。
            测试脚本结束后服务异步清理。用 get_execution 查 testCleanup.state，ACTIVE 或 PENDING 时稍后再查，CLEANED 才表示已清理。RETAINED 或 FAILED 时报告 directory 和 reason，勿自行递归删除。
            失败时要保留的日志、截图和复现数据写入 ./evidence/，保留位置见 evidencePath。成功时该目录也会清理。目录外文件和显式归档不参与清理。勿用绝对路径或 .. 写入原项目。
            定位第一处异常和源文件行号。execution_archive 可保存任务日志与报告，execution_artifacts 查清单。stop_script 传 executionId 后再查终态，确认旧任务结束再运行。
        """),
        builtin("aijs-mcp-efficient", "按需读取工具说明与技能书", """
            临时验证直接用 run_test 传 source，默认等待并自动清理。轻量地址需要日志时传 includeLogs=true。查 testCleanup.state 确认清理结果，详见 aijs-debug。普通运行用 run_script。
            用 tool_schema 传 tool 查询单项参数。learn_aijspro_skill 先取目录，按 section 读章节。skills_list 按 query 找摘要，skill_read 指定 name 和 source。同名技能优先项目、个人、内置，要读内置版请传 source=builtin。
            续读时用 offset 传回 nextOffset，expectedSha256 传回 sha256。项目技能保持 projectPath 并传 expectedProjectId。内容变化后重新查询。批量改动见 aijs-code-edit，大文件用 aijs-file-transfer。
        """)
    )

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
