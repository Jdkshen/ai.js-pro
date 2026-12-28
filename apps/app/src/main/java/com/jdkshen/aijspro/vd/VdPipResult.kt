package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Exactly one outcome wins, even when a late Activity callback races the MCP deadline. */
internal class VdPipResult<T : Any> {
    private val latch = CountDownLatch(1)
    private val value = AtomicReference<T?>()
    val done: Boolean get() = value.get() != null

    fun complete(result: T): Boolean {
        if (!value.compareAndSet(null, result)) return false
        latch.countDown()
        return true
    }

    fun await(timeoutMs: Long, timeout: T, interrupted: T): T {
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) complete(timeout)
        } catch (_: InterruptedException) {
            complete(interrupted)
            Thread.currentThread().interrupt()
        }
        return checkNotNull(value.get())
    }
}

/** A finished Activity alone is not evidence that its background display survived. */
internal object VdPipCloseResult {
    fun build(wasOpen: Boolean, expectedId: Int?, detachError: String?, status: JsonObject?): JsonObject {
        val error = when {
            detachError != null -> detachError
            expectedId == null -> null
            status?.get("ok")?.asBoolean != true -> status?.get("error")?.asString ?: "VD_PIP_DISPLAY_NOT_READY"
            status.get("displayId")?.asInt != expectedId -> "VD_DISPLAY_CHANGED"
            else -> null
        }
        return JsonObject().apply {
            addProperty("ok", error == null)
            addProperty("closed", wasOpen)
            addProperty("stopped", wasOpen) // Legacy field refers only to the preview.
            addProperty("displayStopped", false)
            if (error != null) {
                addProperty("code", error.removePrefix("ERR ").substringBefore(' ').substringBefore(':'))
                addProperty("error", error)
                addProperty("err", error)
            } else if (expectedId != null && status != null) {
                addProperty("kept", true)
                addProperty("firstFramePending", status.get("frameBytes")?.isJsonPrimitive != true)
                for (key in listOf("displayId", "width", "height", "dpi")) {
                    add(key, status.get(key))
                }
            }
        }
    }
}
