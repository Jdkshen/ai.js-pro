package com.jdkshen.aijspro.mcp

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.google.gson.JsonParser
import java.util.Properties
import java.util.concurrent.FutureTask
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Last resort when even starting client.js on :script timed out. No script evaluation or UI calls. */
internal object McpViewHostRecovery {
    const val METHOD = "viewhost_reset_internal"
    private const val INDEX = "aijs.viewhost.v1.active"
    private val slot = Semaphore(1)

    fun tryRevoke(context: Context, session: String, ms: Long, generation: String? = null): Boolean {
        if (ms <= 0 || !slot.tryAcquire()) return false
        val deadline = System.currentTimeMillis() + ms
        val task = FutureTask {
            context.contentResolver.call(Uri.parse("content://${context.packageName}.mcp.automation"),
                METHOD, session, Bundle().apply {
                    putLong("deadline", deadline)
                    putString("generation", generation)
                })?.getBoolean("revoked") == true
        }
        Thread({ try { task.run() } finally { slot.release() } }, "ViewHostReset").start()
        return try {
            task.get(ms, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) { false }
    }

    fun revoke(properties: Properties, session: String, deadline: Long, generation: String? = null): Boolean {
        if (!session.matches(Regex("[A-Za-z0-9-]{1,80}"))) return false
        val ns = "aijs.viewhost.v1.$session."
        val raw = properties.getProperty(INDEX) ?: return false
        val record = runCatching { JsonParser().parse(raw).asJsonObject }.getOrNull() ?: return false
        if (record.get("sessionId")?.asString != session || record.get("namespace")?.asString != ns) return false
        val observed = record.get("generation")?.takeIf { it.isJsonPrimitive }?.asString
        if (generation != null && generation != observed) return false
        val evidence = ToolkitIo.json("at" to System.currentTimeMillis(), "reset" to true,
            "reason" to "CONTROL_TIMEOUT", "closed" to false, "restored" to false, "unknownOutcome" to true)
        if (observed != null) evidence.addProperty("generation", observed)
        synchronized(properties) {
            if (System.currentTimeMillis() >= deadline || !properties.remove(INDEX, raw)) return false
            properties.putIfAbsent(ns + "terminal", evidence.toString())
            for (key in listOf("running", "heartbeat", "wake")) properties.remove(ns + key)
        }
        return true
    }
}
