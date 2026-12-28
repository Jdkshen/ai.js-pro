package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** A scoped MCP launch is two ordinary session calls around one managed script execution.
 * The prototype's unrestricted file launcher is never enabled in client.js. */
internal object McpViewHostLaunch {
    fun checkSource(engine: String, uiMode: Boolean) {
        if (engine != "rhino" && engine != "quickjs" && engine != "nodejs") {
            throw ToolkitException("VIEWHOST_ENGINE_UNSUPPORTED",
                "ViewHost 只支持 Rhino、QuickJS 和 Node.js 界面脚本，未启动。", "path")
        }
        if (!uiMode) throw ToolkitException("VIEWHOST_UI_REQUIRED", "脚本必须声明 ui 模式，未启动。", "path")
    }

    fun run(request: McpViewHostProtocol.Request, version: String, remaining: () -> Long,
            dispatch: (JsonObject, Long) -> JsonObject,
            start: (path: String, ticket: String) -> JsonObject, stop: (String) -> Boolean): JsonObject {
        val session = requireNotNull(request.sessionId)
        val ticket = request.body.get("requestId").asString
        val path = request.body.getAsJsonObject("params").get("path").asString
        fun budget(): Long = remaining().also {
            if (it < 100) throw ToolkitException("VIEWHOST_TIMEOUT", "等待 ViewHost 超时")
        }
        var generation = request.body.get("generation")?.asString
        fun envelope(action: String, params: JsonObject) = ToolkitIo.json(
            "action" to action, "sessionId" to session, "requestId" to ticket, "params" to params
        ).apply { generation?.let { addProperty("generation", it) } }

        // Check for a live, matching service before dispatching any script. Never start
        // a script for a stale session, a terminal state or an incompatible asset bundle.
        val state = dispatch(envelope("state", JsonObject()), budget())
        if (state.get("ok")?.asBoolean != true) return state
        val current = state.getAsJsonObject("data")
        if (current?.get("active")?.asBoolean != true || current.get("sessionId")?.asString != session)
            throw ToolkitException("VIEWHOST_SESSION_INACTIVE", "请先 start 并使用当前 sessionId", "sessionId")
        if ((current.has("lifecycle") && current.get("lifecycle").asString != "READY") ||
            (generation != null && current.get("generation")?.asString != generation))
            throw ToolkitException("VIEWHOST_SESSION_INACTIVE", "会话正在清理或已重建，请检查 state", "sessionId")
        generation = current.get("generation")?.asString
        if (current.get("assetVersion")?.asString != version)
            throw ToolkitException("VIEWHOST_VERSION_MISMATCH", "请先关闭旧版托管会话，再重新 start")
        if (budget() < 500) throw ToolkitException("VIEWHOST_TIMEOUT", "启动剩余时间不足，未运行脚本")

        val run = start(path, ticket)
        val id = run.get("executionId").asString
        val response = try {
            if (run.get("status")?.asString !in listOf("QUEUED", "RUNNING"))
                throw ToolkitException("VIEWHOST_SCRIPT_ENDED", "脚本在托管前已结束，请检查 get_execution")
            val params = ToolkitIo.json("launchTicket" to ticket)
            run.get("engine")?.asString?.let { params.addProperty("launchEngine", it) }
            dispatch(envelope("host", params), budget())
        } catch (e: Exception) {
            failure((e as? ToolkitException)?.code ?: "VIEWHOST_HOST_FAILED", e.message.orEmpty(), true)
        }
        val data = response.getAsJsonObject("data")
        val result = data?.getAsJsonObject("result")
        val target = result?.get("targetId")?.asString
        if (response.get("ok")?.asBoolean == true && data?.get("applied")?.asBoolean == true
            && !McpViewHostProtocol.hasUnknownOutcome(response) && data.get("sessionId")?.asString == session
            && (generation == null || data.get("generation")?.asString == generation)
            && result?.get("hosted")?.asBoolean == true && !target.isNullOrBlank()) {
            data.addProperty("executionId", id)
            data.add("scriptEngine", run.get("engine"))
            data.addProperty("targetId", target)
            data.addProperty("hosted", true)
            return response
        }

        // A background Activity with no hosted view would leave an unreachable task.
        // Request stop for this call's ID only, preserving any uncertain-outcome evidence.
        val failed = if (response.get("ok")?.asBoolean == false) response
            else failure("VIEWHOST_NOT_APPLIED", "未确认界面已托管，请检查 state 和 get_execution", true)
        failed.addProperty("executionId", id)
        failed.addProperty("sessionId", session)
        failed.addProperty("stopRequested", runCatching { stop(id) }.getOrDefault(false))
        return failed
    }

    private fun failure(code: String, message: String, unknown: Boolean) =
        ToolkitIo.json("ok" to false, "error" to ToolkitIo.json("code" to code, "message" to message),
            "unknownOutcome" to unknown)
}
