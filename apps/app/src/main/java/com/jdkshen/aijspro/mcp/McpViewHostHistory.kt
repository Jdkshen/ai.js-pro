package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * MCP execution IDs live in the service, independently of the :script controller.
 * Keep only IDs issued by this bridge. Never retain script paths, inputs, launch
 * tickets, Views, or a capability to stop a task. An association is not proof
 * that the script is still running or that its original window is still hosted.
 */
internal class McpViewHostHistory(private val executionStatus: (String) -> String?) {
    private data class Launch(val session: String, val generation: String, val target: String?, val id: String)
    private val launches = LinkedHashMap<String, Launch>()

    private fun JsonObject.field(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    @Synchronized
    fun record(request: McpViewHostProtocol.Request, generation: String?, reply: JsonObject) {
        val session = request.sessionId ?: return
        if (request.action != "launch" || generation.isNullOrBlank()) return
        val data = reply.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        // A failed host call may have requested a stop, but not confirmed it.
        // Keep that exact ID as well, without inventing a target.
        val hosted = reply.field("ok") == "true" && data?.field("hosted") == "true"
        val source = if (hosted) requireNotNull(data) else reply
        if (source.field("sessionId") != session) return
        if (hosted && source.field("generation") != generation) return
        val id = source.field("executionId") ?: return
        if (executionStatus(id) == null) return
        val target = if (hosted) source.field("targetId") else null
        if (hosted && target.isNullOrBlank()) return
        // McpTools keeps 100 executions including at most 16 active ones.
        // Prune by registry membership, not by age: long-running tabs must stay.
        if (launches.size >= 100) launches.keys.removeAll { executionStatus(it) == null }
        launches[id] = Launch(session, generation, target, id)
    }

    @Synchronized
    fun annotate(request: McpViewHostProtocol.Request, reply: JsonObject) {
        val data = reply.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        val uncertain = McpViewHostProtocol.hasUnknownOutcome(reply)
        if (uncertain) {
            reply.addProperty("retrySameArguments", false)
            request.body.getAsJsonObject("params")?.get("targetId")?.let { reply.add("targetId", it) }
        }
        if (!uncertain && request.action !in setOf("state", "closeTarget", "close", "reset")) return
        val error = reply.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.field("code")
        if (error == "GENERATION_MISMATCH" || error == "OWNER_MISMATCH") return
        val session = request.sessionId ?: data?.field("sessionId") ?: reply.field("sessionId")
        val generation = request.body.field("generation") ?: data?.field("generation") ?: reply.field("generation")
        val target = request.body.getAsJsonObject("params")?.field("targetId")
        // Unscoped inactive state can still surface orphaned MCP executions.
        if (session == null && request.action != "state") return
        val active = JsonArray()
        val finished = JsonArray()
        var truncated = false
        for (item in launches.values.toList().asReversed()) {
            if (session != null && item.session != session) continue
            if (generation != null && item.generation != generation) continue
            if (target != null && item.target != target) continue
            val status = executionStatus(item.id) ?: continue
            val running = status in McpExecutionSignal.ACTIVE_STATES
            if (!running && session == null) continue
            if (!running && finished.size() >= 8) {
                truncated = true
                continue
            }
            val entry = ToolkitIo.json("sessionId" to item.session, "generation" to item.generation,
                "executionId" to item.id, "status" to status)
            item.target?.let { entry.addProperty("targetId", it) }
            if (running) active.add(entry) else finished.add(entry)
        }
        val out = data ?: reply
        if (request.action in setOf("closeTarget", "close", "reset")) {
            // Snapshot before appending terminal history. A stop request can
            // precede the execution's transition out of STOPPING.
            val remaining = JsonArray()
            for (entry in active) remaining.add(entry.asJsonObject.get("executionId"))
            out.add("stillRunningExecutionIds", remaining)
        }
        if (active.size() == 0 && finished.size() == 0) return
        // Always return all active executions, then the eight newest terminal ones.
        active.addAll(finished)
        out.add("launchHistory", active)
        if (truncated) out.addProperty("launchHistoryTruncated", true)
    }
}
