package com.jdkshen.aijspro.vd

import com.jdkshen.aijspro.external.HostScripts
import org.json.JSONArray
import org.json.JSONObject

/** The host owns execution lifetimes. Neither a path nor the foreground window identifies a run. */
internal object VdScriptTasks {
    data class Row(val id: String, val token: String, val name: String, val engine: String,
                   val stopping: Boolean, val startedAt: Long) {
        fun json() = JSONObject().put("runId", id).put("name", name).put("engine", engine)
            .put("stopping", stopping).put("startedAt", startedAt)
    }

    fun list(display: Int, source: () -> JSONArray = HostScripts::runningNotificationTasks): List<Row> {
        if (display <= 0) return emptyList()
        val rows = source()
        return buildList {
            for (i in 0 until rows.length()) {
                val task = rows.optJSONObject(i) ?: continue
                if (task.opt("displayId") != display || task.optString("kind") != "script") continue
                val token = task.optString("token")
                val id = task.optString("runId")
                if (id.isBlank() || !token.startsWith("script:actor-")) continue
                val path = task.optString("path")
                val name = task.optString("name").ifBlank { path.substringAfterLast('/').ifBlank { "脚本" } }
                val label = if (name == "main" || name == "main.js") {
                    path.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { name }
                } else name
                add(Row(id, token, label, task.optString("engine"), task.optString("state") == "stopping",
                    task.optLong("startedAt")))
            }
        }.sortedByDescending { it.startedAt }
    }

    /**
     * SEC-03: only the live host run that owns this display may use the same-UID provider.
     * The provider receives the host `runId` (ScriptUiDisplay.authRunId); a run id from a
     * different screen, a finished run, or a missing id is denied.
     */
    fun denial(display: Int, runId: String?): String? =
        denial(display, runId, HostScripts::ownsVirtualDisplayRun, HostScripts::runningNotificationTasks)

    fun denial(display: Int, runId: String?, lookup: (Int, String) -> Boolean? = { _, _ -> null },
               source: () -> JSONArray): String? {
        if (display <= 0) return "VD_INVALID_DISPLAY"
        val value = runId?.trim().orEmpty()
        if (value.isEmpty()) return "VD_SCRIPT_RUN_REQUIRED：缺少本次运行的虚拟屏绑定"
        if (value.length <= 128) {
            val owns = lookup(display, value) ?: list(display, source).any { it.id == value }
            if (owns) return null
        }
        return "VD_SCRIPT_RUN_DENIED：本次运行不属于虚拟屏 $display"
    }

    /** An accepted stop request stays visible until a terminal receipt removes this exact run. */
    fun request(display: Int, runId: String,
                source: () -> JSONArray = HostScripts::runningNotificationTasks,
                stop: (String) -> Boolean = HostScripts::stopNotificationTask): String? {
        val task = list(display, source).singleOrNull { it.id == runId }
            ?: return "该脚本已结束或虚拟屏已变化，请刷新"
        return if (task.stopping || stop(task.token)) null else "停止请求未送达，请刷新后重试"
    }
}
