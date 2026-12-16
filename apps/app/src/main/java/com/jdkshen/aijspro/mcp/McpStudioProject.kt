package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonObject
import com.jdkshen.aijspro.ui.editor.StudioProject
import org.json.JSONObject
import java.io.File

/** The server supplies the workspace and checks write permission before apply/rollback. */
internal object McpStudioProject {
    val actions = linkedMapOf(
        "project_scan" to setOf("path", "offset", "limit"),
        "project_import" to setOf("path", "layoutId", "version", "includeDocument"),
        "project_preview" to setOf("path", "source", "layoutId", "widthDp", "pageId", "output", "offset", "limit"),
        "project_rewrite" to setOf("path", "layoutId", "document", "offset", "limit"),
        "project_apply" to setOf("path", "layoutId", "document", "expectedSha256"),
        "project_rollback" to setOf("path", "expectedSha256"),
    )
    val layoutId = Regex("^l_[a-f0-9]{64}$")

    fun describe(result: JsonObject) {
        val list = result.getAsJsonArray("actions") ?: return
        actions.keys.forEach { list.add(it) }
        result.addProperty("projectRules",
            "project_scan(path) 从脚本工程目录、project.json 或入口脚本查找静态布局，按 layouts 的 path、line 和 location 选择 layoutId。" +
            "project_preview 用 path 或单布局 source 预览静态界面，二选一。多布局请用 path 加 layoutId。可传 pageId、widthDp，默认 output=image 返回 PNG，table 可按 nextOffset 分页，每次最多 32 项。modulePath 指向布局模块。" +
            "保持入口 path 不变，project_import(path,layoutId) 取设计稿（默认 v2）和模块 sha256。用 edit 修改、preview 预览，" +
            "project_rewrite(path,layoutId,document) 按 nextOffset 取候选副本 code 和原模块 sha256。预览和生成副本均不写源码。" +
            "核对后 project_apply(path,layoutId,document,expectedSha256=原模块 sha256) 严格写回所选静态布局，不支持部分写入。返回实际模块 path 和新 sha256。" +
            "project_rollback(path=实际模块路径,expectedSha256=当前模块 sha256) 回滚一版。两项需写权限，保存后重新扫描。全程不启动脚本。")
    }

    fun execute(root: File, request: JSONObject, context: Context? = null): JSONObject {
        val allowed = root.canonicalFile
        val active = if (request.has("source")) {
            require(request.optString("action") == "project_preview" && !request.has("path")) {
                "只有 project_preview 可直接传 source，不能同时传 path"
            }
            null
        } else McpPathRules.resolve(allowed, request.getString("path"), "工程入口超出脚本操作目录")
        return StudioProject.call(allowed, active, request, context)
    }
}
