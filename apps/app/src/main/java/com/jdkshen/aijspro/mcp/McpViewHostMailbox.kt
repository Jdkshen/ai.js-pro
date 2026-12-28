package com.jdkshen.aijspro.mcp

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Properties
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Uses the controller's existing correlated mailbox in :script. Binder only carries
 * validated parameters and a cache token. A null result means nothing was posted. */
internal object McpViewHostMailbox {
    const val METHOD = "viewhost_mailbox_internal"
    private const val INDEX = "aijs.viewhost.v1.active"
    private val supported = setOf("state", "query", "targets", "tap", "scroll", "setText")
    private val slots = Semaphore(2)

    fun call(context: Context, request: JsonObject, timeout: Long): JsonObject? {
        if (request.get("action").asString !in supported || request.toString().toByteArray(Charsets.UTF_8).size > 64 * 1024) return null
        if (!slots.tryAcquire()) return null
        val task = FutureTask { McpAutomationTransport.call(context, METHOD, request) }
        Thread({ try { task.run() } finally { slots.release() } }, "ViewHostMailbox").start()
        return try {
            val response = task.get(timeout, TimeUnit.MILLISECONDS)
            if (response.has("notSubmitted")) null else response
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            unknown("VIEWHOST_INTERRUPTED")
        } catch (_: java.util.concurrent.ExecutionException) {
            unknown("VIEWHOST_TRANSPORT_FAILED")
        } catch (_: java.util.concurrent.TimeoutException) {
            unknown("VIEWHOST_TIMEOUT")
        }
    }

    private fun unknown(code: String) = ToolkitIo.json("ok" to false, "unknownOutcome" to true,
        "retrySameArguments" to false, "error" to ToolkitIo.json("code" to code,
            "message" to "托管操作未确认，请先查 state、query 或 get_execution，勿直接重试"))

    private fun JsonObject.field(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun parse(raw: String) = runCatching { JsonParser().parse(raw).asJsonObject }.getOrNull()

    fun exchange(properties: Properties, request: JsonObject): JsonObject? {
        val action = request.field("action") ?: return null
        if (action !in supported || request.field("ownerOnly") == "true") return null
        val requested = request.field("sessionId")
        val index = properties.getProperty(INDEX)
        if (index == null) {
            if (action == "state" && requested == null)
                return ToolkitIo.json("ok" to true, "data" to ToolkitIo.json("active" to false, "status" to "inactive"))
            return null
        }
        val record = parse(index) ?: return null
        val session = record.field("sessionId") ?: return null
        val gen = record.field("generation") ?: return null
        val ns = "aijs.viewhost.v1.$session."
        // Stale, closing and older controllers require client.js recovery semantics.
        if ((requested != session && (action != "state" || requested != null)) ||
            (request.has("generation") && request.field("generation") != gen) ||
            record.field("namespace") != ns || record.field("status") != "ready" ||
            record.field("correlationVersion") != "2" || record.field("applying") == "true" ||
            record.field("lifecycle") != "READY" || record.field("active") != "true" ||
            properties.getProperty(ns + "running") != null) return null
        val accepted = record.field("acceptedRevision")?.toLongOrNull() ?: 0
        if (accepted > (record.field("appliedRevision")?.toLongOrNull() ?: 0) &&
            accepted != record.field("failedRevision")?.toLongOrNull() &&
            accepted != record.field("unknownRevision")?.toLongOrNull()) return null
        val beat = properties.getProperty(ns + "heartbeat")?.toLongOrNull() ?: return null
        val now = System.currentTimeMillis()
        if (now - beat !in 0L..350L) return null
        val deadline = minOf(request.get("deadlineMs").asLong, now + 3000)
        if (deadline <= now) return null
        val id = request.field("requestId") ?: return null
        val seq = UUID.randomUUID().toString()
        val req = ns + "req." + seq
        val res = ns + "res." + seq
        val command = ToolkitIo.json("action" to action, "seq" to seq, "requestId" to id,
            "sessionId" to session, "generation" to gen, "deadline" to deadline,
            "params" to (request.getAsJsonObject("params") ?: JsonObject()))
        synchronized(properties) {
            if (index != properties.getProperty(INDEX)) return null
            properties.setProperty(req, command.toString())
            properties.setProperty(ns + "wake", seq)
        }
        try {
            while (true) {
                val raw = properties.remove(res) as? String
                if (raw != null) {
                    val reply = parse(raw) ?: return unknown("REPLY_MISMATCH")
                    if (reply.field("seq") != seq || reply.field("requestId") != id ||
                        reply.field("sessionId") != session || reply.field("generation") != gen)
                        return unknown("REPLY_MISMATCH")
                    val active = properties.getProperty(INDEX)?.let(::parse)
                    if (active == null || active.field("generation") != gen || active.field("sessionId") != session ||
                        active.field("namespace") != ns || active.field("ownerId") != record.field("ownerId"))
                        return unknown("SESSION_LOST")
                    val data = reply.getAsJsonObject("data")
                    if (action == "state" && data?.field("active") == "true" && !data.has("status"))
                        data.addProperty("status", "ready")
                    val code = reply.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.field("code")
                    if (McpViewHostProtocol.hasUnknownOutcome(reply) || code == "UI_TIMEOUT" || code == "REQUEST_TIMEOUT") {
                        if (action == "setText") data?.getAsJsonObject("result")?.remove("value")
                        val error = unknown(code ?: "UI_TIMEOUT")
                        if (data != null) error.add("data", data)
                        return error
                    }
                    return reply
                }
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return unknown("REQUEST_TIMEOUT")
                Thread.sleep(minOf(10L, left))
            }
        } finally {
            properties.remove(req)
        }
    }
}
