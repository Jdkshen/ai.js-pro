package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import java.util.UUID

/**
 * One raw preview lane per attached Surface. No TextureView callback is a negative
 * update signal (icon mode even suppresses them). The common stream layer merges
 * compatible reads. This lane never borrows the JPEG reader's reusable Bitmap.
 */
internal class VdSurfaceFrames(
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val source: String,
    displayId: Int
) : AutoCloseable {
    val createdNs = SystemClock.elapsedRealtimeNanos()
    private val epoch = UUID.randomUUID().toString()
    // Same Surface lease, separate requests, worker and destinations. In particular,
    // an overlapping frame-stream request must never satisfy an independent read.
    val independent = VdIndependentFrames(surface, width, height, source, epoch, createdNs, displayId)
    private var sequence = 0L
    private var worker: Handler? = null
    private var active: VdPipResult<Bundle>? = null
    @Volatile private var closed = false

    fun read(
        region: Rect?, timeoutMs: Int, knownSequence: Long, compare: Boolean, knownEpoch: String,
        isCurrent: () -> Boolean
    ): Bundle {
        if (Looper.myLooper() == Looper.getMainLooper()) return error("VD_FRAME_MAIN_THREAD_WAIT")
        if (!isCurrent() || closed || (knownEpoch.isNotEmpty() && knownEpoch != epoch))
            return error("VD_FRAME_SOURCE_CHANGED")
        val rect = region?.let { Rect(it) } ?: Rect(0, 0, width, height)
        if (rect.isEmpty || rect.left < 0 || rect.top < 0 || rect.right > width || rect.bottom > height)
            return error("VD_FRAME_INVALID_REGION")
        if (rect.width().toLong() * rect.height() * 4 > VdStreamResult.LIMIT)
            return error("VD_FRAME_TOO_LARGE")
        // There is no raw cache on the Surface. A zero-wait read cannot start a copy.
        if (timeoutMs <= 0) return error("VD_FRAME_NO_FRAME")
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        val request = VdPipResult<Bundle>()
        synchronized(this) {
            if (closed) return error("VD_FRAME_SOURCE_CHANGED")
            if (active != null) return error("VD_FRAME_BUSY")
            val handler = worker ?: Handler(HandlerThread("vd-stream-copy").apply { start() }.looper)
                .also { worker = it }
            if (Looper.myLooper() == handler.looper) return error("VD_FRAME_OWNER_THREAD_WAIT")
            active = request
            if (!handler.post { capture(handler, request, rect, if (knownEpoch == epoch) knownSequence else -1L, compare) }) {
                active = null
                return error("VD_FRAME_SCHEDULER_STOPPED")
            }
        }
        val result = request.await((deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L),
            error("VD_FRAME_TIMEOUT"), error("VD_FRAME_INTERRUPTED"))
        if (closed || !isCurrent()) {
            VdStreamResult.discard(result)
            return error("VD_FRAME_SOURCE_CHANGED")
        }
        return result
    }

    /** Submit and receive PixelCopy off the UI thread, including synchronous GPU waits. */
    private fun capture(
        handler: Handler, request: VdPipResult<Bundle>, rect: Rect, knownSequence: Long, compare: Boolean
    ) {
        if (request.done || closed || !surface.isValid)
            return finish(request, error("VD_FRAME_SURFACE_LOST"))
        val bitmap = try {
            Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return finish(request, error("VD_FRAME_ALLOCATION_FAILED"))
        } catch (_: RuntimeException) {
            return finish(request, error("VD_FRAME_ALLOCATION_FAILED"))
        }
        try {
            PixelCopy.request(surface, rect, bitmap, { code ->
                val observed = SystemClock.uptimeMillis()
                val failure = when {
                    request.done || closed || !surface.isValid -> "VD_FRAME_SURFACE_LOST"
                    code == PixelCopy.ERROR_SOURCE_NO_DATA -> "VD_FRAME_NO_FRAME"
                    code != PixelCopy.SUCCESS -> "VD_FRAME_COPY_FAILED_$code"
                    else -> null
                }
                if (failure != null) {
                    bitmap.recycle()
                    finish(request, error(failure))
                } else {
                    // Sequence counts successful observations, never producer submissions.
                    // frame() takes exclusive ownership, even on transport failure.
                    val result = VdStreamResult.frame(bitmap, epoch, ++sequence, observed, source,
                        rect.left, rect.top, knownSequence, compare)
                    finish(request, result)
                }
            }, handler)
        } catch (_: RuntimeException) {
            bitmap.recycle()
            finish(request, error("VD_FRAME_COPY_FAILED"))
        }
    }

    private fun finish(request: VdPipResult<Bundle>, result: Bundle) {
        val delivered = synchronized(this) {
            active = null
            if (closed) retire()
            request.complete(result)
        }
        // Timeout, interruption or detach may have won while the bitmap was being sent.
        if (!delivered) VdStreamResult.discard(result)
    }

    @Synchronized override fun close() {
        closed = true
        independent.close()
        active?.complete(error("VD_FRAME_SOURCE_CHANGED"))
        // Keep the callback looper until the GPU releases its destination bitmap.
        if (active == null) retire()
    }

    private fun retire() {
        worker?.looper?.quitSafely()
        VdStreamResult.retire(epoch)
    }

    private fun error(code: String) = VdStreamResult.error(code)
}
