package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.os.Binder
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.stardust.autojs.execution.IScriptFrameSink

/** No followers, implicit acquisition, JPEG publication or speculative source fallback. */
internal object VdIndependentRead {
    private val ids = Regex("[a-zA-Z0-9_.-]{1,96}")
    private val transfers = java.util.concurrent.Semaphore(3)

    internal fun accepts(start: Long, deadline: Long, now: Long, generation: Long): Boolean =
        generation > 0 && generation <= start && start <= now && now < deadline &&
            deadline - start in 1..5_000_000_000L

    fun read(id: Int, a: Bundle, verify: () -> Unit): Bundle {
        val start = a.getLong("startedNs")
        val deadline = a.getLong("deadlineNs")
        val requestId = a.getString("requestId").orEmpty()
        val trace = a.getBoolean("trace")
        fun error(reason: String) = VdStreamResult.error(reason).apply {
            putInt("displayId", id)
            putString("requestId", requestId)
        }
        if (id <= 0 || !ids.matches(requestId)) return error("VD_INVALID_REQUEST")
        if (Looper.myLooper() === Looper.getMainLooper()) return error("VD_FRAME_MAIN_THREAD_WAIT")
        if (!accepts(start, deadline, SystemClock.elapsedRealtimeNanos(), start)) return error("VD_FRAME_TIMEOUT")
        val sink = IScriptFrameSink.Stub.asInterface(a.getBinder("sink")) ?: return error("VD_INVALID_REQUEST")
        // The sink receives a distinct parcel. Do not hand out a local alias then recycle it.
        if (Binder.getCallingPid() == Process.myPid()) return error("VD_FRAME_REMOTE_REQUIRED")
        if (!transfers.tryAcquire()) return error("VD_FRAME_BUSY")
        var owned: Bundle? = null
        try {
            val floating = VdFloatingPreview.independentOwner(id)
            val pip = VdPipActivity.independentOwner(id)
            if (floating != null && pip != null) return error("VD_FRAME_SOURCE_CHANGED")
            // No trusted production timestamp for queued ImageReader frames.
            val owner = floating ?: pip ?: return error("VD_INDEPENDENT_FENCE_UNAVAILABLE")
            fun epoch() = if (floating != null) VdFloatingPreview.independentEpoch(id)
                else VdPipActivity.independentEpoch(id)
            val initial = epoch() ?: return error("VD_FRAME_PREVIEW_NOT_READY")
            val lease = VdHost.previewEpoch(id, owner) ?: return error("VD_FRAME_SOURCE_CHANGED")
            val result = (if (floating != null)
                VdFloatingPreview.captureIndependent(id, requestId, deadline, trace)
            else VdPipActivity.captureIndependent(id, requestId, deadline, trace))
                ?: return error("VD_FRAME_SOURCE_CHANGED")
            owned = result
            if (trace) VdHost.traceEnvironment(id, result)
            if (result.containsKey("error")) return result.apply {
                putInt("displayId", id)
                putString("requestId", requestId)
            }
            val received = SystemClock.elapsedRealtimeNanos()
            if (received >= deadline) return error("VD_FRAME_TIMEOUT")
            if (result.getInt("displayId") != id || result.getString("requestId") != requestId ||
                result.getString("epoch") != initial ||
                !accepts(start, deadline, received, result.getLong("sourceCreatedNs")) ||
                result.getString("source") != (if (floating != null) "PIXEL_COPY_FLOATING" else "PIXEL_COPY_PIP"))
                return error("VD_FRAME_SOURCE_CHANGED")
            fun stillBound(): Boolean {
                verify()
                return initial == epoch() && lease == VdHost.previewEpoch(id, owner)
            }
            if (!stillBound()) return error("VD_FRAME_SOURCE_CHANGED")
            val sent = SystemClock.elapsedRealtimeNanos()
            if (sent >= deadline) return error("VD_FRAME_TIMEOUT")
            @Suppress("DEPRECATION")
            val pixels = result.getParcelable<Bitmap>("pixels") ?: return error("VD_FRAME_NO_FRAME")
            sink.deliver(requestId, pixels)
            // Only the scalar reply commits a transfer. On error the client discards its copy.
            if (trace) result.putLong("parcelNs", SystemClock.elapsedRealtimeNanos() - sent)
            if (!stillBound()) return error("VD_FRAME_SOURCE_CHANGED")
            if (SystemClock.elapsedRealtimeNanos() >= deadline) return error("VD_FRAME_TIMEOUT")
            return result
        } catch (_: SecurityException) {
            return error("VD_SCRIPT_RUN_DENIED")
        } catch (_: Exception) {
            return error("VD_FRAME_TRANSFER_FAILED")
        } catch (_: OutOfMemoryError) {
            return error("VD_FRAME_ALLOCATION_FAILED")
        } finally {
            try { owned?.let { VdStreamResult.sent(it) } } finally { transfers.release() }
        }
    }
}
