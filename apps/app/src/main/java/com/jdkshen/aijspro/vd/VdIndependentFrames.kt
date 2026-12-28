package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.PixelCopy
import android.view.Surface
import com.stardust.app.GlobalAppContext
import java.util.concurrent.Semaphore

/**
 * One idle PixelCopy destination per surface, shared by the JPEG and raw lanes.
 * Taking removes it before the GPU can see it. Overlapping copies never wait
 * for one another and only the first returned destination is retained.
 */
internal class VdCaptureScratch<T : Any>(private val recycle: (T) -> Unit) : AutoCloseable {
    private var idle: T? = null
    private var cancel: (() -> Unit)? = null
    private var generation = 0L
    private var closed = false

    @Synchronized fun take(): T? {
        val value = idle ?: return null
        idle = null
        generation++
        cancel?.invoke()
        cancel = null
        return value
    }

    @Synchronized fun offer(value: T, schedule: (Runnable) -> (() -> Unit)?) {
        if (closed || idle != null) {
            recycle(value)
            return
        }
        val ticket = ++generation
        val remove = schedule(Runnable { expire(ticket) })
        if (remove == null) {
            recycle(value)
            return
        }
        idle = value
        cancel = remove
    }

    // A callback may already be dequeued on the other lane when take() cancels it.
    @Synchronized private fun expire(ticket: Long) {
        if (generation != ticket) return
        cancel = null
        clear()
    }

    fun clear() { take()?.let(recycle) }

    @Synchronized override fun close() {
        closed = true
        clear()
    }
}

/**
 * A formal observation is a new PixelCopy, even if the picture is still. No JPEG
 * request, stream cursor, cached pixels or earlier in-flight copy is consulted.
 */
internal class VdIndependentFrames(
    private val surface: Surface, private val width: Int, private val height: Int,
    private val source: String, lease: String, createdNs: Long, private val ownerDisplayId: Int
) : AutoCloseable {
    private class Request(
        val displayId: Int, val id: String, val stamp: VdIndependentFence.Stamp,
        val deadline: Long, val trace: Boolean, val bound: () -> Boolean
    ) {
        val queued = SystemClock.elapsedRealtimeNanos()
        val result = VdPipResult<Bundle>()
    }

    private val fence = VdIndependentFence<Request>(lease, createdNs)
    private var worker: Handler? = null
    private var closed = false
    private val scratch = VdCaptureScratch<Bitmap> { it.recycle() }
    private var lateCount = 0L
    private var lastLate: String? = null

    fun takeScratch(): Bitmap? = scratch.take()

    /** Only after PixelCopy and the encoder or immutable copy have both finished. */
    fun releaseScratch(bitmap: Bitmap, handler: Handler) {
        if (bitmap.isRecycled) return
        if (bitmap.width != width || bitmap.height != height || !bitmap.isMutable) {
            bitmap.recycle()
            return
        }
        scratch.offer(bitmap) { timer ->
            if (handler.postDelayed(timer, IDLE_MS)) {
                { handler.removeCallbacks(timer) }
            } else null
        }
    }

    private fun observe(displayId: Int): VdIndependentFence.Stamp? {
        if (displayId <= 0 || displayId != ownerDisplayId) return null
        val rotation = try {
            if (!surface.isValid) null else
                GlobalAppContext.get().getSystemService(DisplayManager::class.java)
                    ?.getDisplay(displayId)?.takeIf { it.isValid && it.state == Display.STATE_ON }?.rotation
        } catch (_: RuntimeException) { null }
        return synchronized(this) { fence.observe(rotation, SystemClock.elapsedRealtimeNanos()) }
    }

    fun epoch(displayId: Int): String? = observe(displayId)?.epoch

    fun capture(displayId: Int, requestId: String, deadlineNs: Long, trace: Boolean, bound: () -> Boolean): Bundle {
        if (Looper.myLooper() === Looper.getMainLooper()) return error("VD_FRAME_MAIN_THREAD_WAIT")
        if (width.toLong() * height > VdStreamResult.LIMIT / 4) return error("VD_FRAME_TOO_LARGE")
        if (Thread.currentThread().isInterrupted) return error("VD_FRAME_INTERRUPTED")
        if (!bound()) return error("VD_FRAME_SOURCE_CHANGED")
        val stamp = observe(displayId) ?: return error("VD_FRAME_SOURCE_CHANGED")
        val request = Request(displayId, requestId, stamp, deadlineNs, trace, bound)
        if (request.queued >= deadlineNs) return error("VD_FRAME_TIMEOUT")
        synchronized(this) {
            if (!fence.current(stamp)) return error("VD_FRAME_SOURCE_CHANGED")
            if (worker != null && worker?.looper === Looper.myLooper()) return error("VD_FRAME_OWNER_THREAD_WAIT")
            if (!fence.claim(request, stamp)) return error("VD_FRAME_BUSY")
            if (!slots.tryAcquire()) {
                fence.release(request)
                return error("VD_FRAME_BUSY")
            }
            val posted = try {
                val handler = worker ?: Handler(HandlerThread("vd-independent-copy").apply { start() }.looper)
                    .also { worker = it }
                handler.post { submit(request, handler) }
            } catch (_: RuntimeException) { false } catch (_: OutOfMemoryError) { false }
            if (!posted) {
                fence.release(request)
                slots.release()
                return error("VD_FRAME_SCHEDULER_STOPPED")
            }
        }
        val remaining = (deadlineNs - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(0L)
        val answer = request.result.await(remaining / 1_000_000L + if (remaining % 1_000_000L > 0) 1 else 0,
            error("VD_FRAME_TIMEOUT"), error("VD_FRAME_INTERRUPTED"))
        if (!answer.containsKey("error")) {
            val failure = if (Thread.currentThread().isInterrupted) "VD_FRAME_INTERRUPTED" else invalid(request)
            if (failure != null) {
                VdStreamResult.discard(answer)
                answer.putString("error", failure)
                answer.remove("independent")
            }
        }
        if (trace) synchronized(this) {
            answer.putLong("lateCallbacks", lateCount)
            lastLate?.let { answer.putString("lateRequestId", it) }
        }
        return answer
    }

    private fun invalid(request: Request): String? = when {
        SystemClock.elapsedRealtimeNanos() >= request.deadline -> "VD_FRAME_TIMEOUT"
        !request.bound() || observe(request.displayId) !== request.stamp -> "VD_FRAME_SOURCE_CHANGED"
        SystemClock.elapsedRealtimeNanos() >= request.deadline -> "VD_FRAME_TIMEOUT"
        else -> null
    }

    private fun submit(request: Request, handler: Handler) {
        invalid(request)?.let { return finish(request, error(it)) }
        if (request.result.done) return finish(request, error("VD_FRAME_INTERRUPTED"))
        val cpu = if (request.trace) Debug.threadCpuTimeNanos() else 0L
        val start = SystemClock.elapsedRealtimeNanos()
        val spare = takeScratch()
        val destination = spare ?: try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return finish(request, error("VD_FRAME_ALLOCATION_FAILED"))
        } catch (_: RuntimeException) {
            return finish(request, error("VD_FRAME_ALLOCATION_FAILED"))
        }
        val issued = SystemClock.elapsedRealtimeNanos()
        if (issued >= request.deadline || request.result.done || !request.bound() ||
            !synchronized(this) { fence.current(request.stamp) }) {
            destination.recycle()
            return finish(request, error(if (issued >= request.deadline) "VD_FRAME_TIMEOUT" else "VD_FRAME_SOURCE_CHANGED"))
        }
        try {
            PixelCopy.request(surface, destination, { code ->
                val copied = SystemClock.elapsedRealtimeNanos()
                val observed = SystemClock.uptimeMillis()
                val failure = when {
                    copied >= request.deadline -> "VD_FRAME_TIMEOUT"
                    request.result.done -> "VD_FRAME_INTERRUPTED"
                    code == PixelCopy.ERROR_SOURCE_NO_DATA -> "VD_FRAME_NO_FRAME"
                    code != PixelCopy.SUCCESS -> "VD_FRAME_COPY_FAILED_$code"
                    else -> invalid(request)
                }
                val result = if (failure != null) {
                    destination.recycle()
                    error(failure)
                } else transport(request, destination, observed)
                if (request.trace) {
                    result.putLong("queueNs", start - request.queued)
                    result.putLong("allocateNs", issued - start)
                    result.putLong("pixelCopyNs", copied - issued)
                    result.putLong("workerCpuNs", Debug.threadCpuTimeNanos() - cpu)
                    result.putBoolean("bufferHit", spare != null)
                }
                finish(request, result)
            }, handler)
        } catch (_: RuntimeException) {
            destination.recycle()
            finish(request, error("VD_FRAME_COPY_FAILED"))
        } catch (_: OutOfMemoryError) {
            destination.recycle()
            finish(request, error("VD_FRAME_ALLOCATION_FAILED"))
        }
    }

    // A reusable destination is never sent to a caller. The caller owns the
    // immutable FD-backed copy, or the original software Bitmap on older Android.
    private fun transport(request: Request, image: Bitmap, observed: Long): Bundle {
        val start = SystemClock.elapsedRealtimeNanos()
        val pixels = try {
            if (Build.VERSION.SDK_INT >= 31) image.asShared() else image
        } catch (_: RuntimeException) {
            image.recycle()
            return error("VD_FRAME_COPY_FAILED")
        } catch (_: OutOfMemoryError) {
            image.recycle()
            return error("VD_FRAME_ALLOCATION_FAILED")
        }
        if (pixels !== image) synchronized(this) {
            val handler = worker
            if (handler != null && fence.current(request.stamp) && !request.result.done &&
                SystemClock.elapsedRealtimeNanos() < request.deadline)
                releaseScratch(image, handler)
            else image.recycle()
        }
        return Bundle().apply {
            putParcelable("pixels", pixels)
            putString("requestId", request.id)
            putString("source", source)
            putString("epoch", request.stamp.epoch)
            putLong("sourceCreatedNs", request.stamp.createdNs)
            putInt("displayId", request.displayId)
            putInt("width", width)
            putInt("height", height)
            putLong("observed", observed)
            putLong("observedAt", observed)
            putString("timebase", "uptimeMillis")
            putString("transport", "raw")
            putBoolean("independent", true)
            putBoolean("cached", false)
            if (request.trace) putLong("transportNs", SystemClock.elapsedRealtimeNanos() - start)
        }
    }

    private fun finish(request: Request, result: Bundle) {
        val delivered = synchronized(this) {
            if (!fence.release(request)) return@synchronized false
            slots.release()
            if (closed) worker?.looper?.quitSafely()
            request.result.complete(result).also {
                if (!it && request.trace) {
                    lateCount++
                    lastLate = request.id
                }
            }
        }
        if (!delivered) VdStreamResult.discard(result)
    }

    @Synchronized fun invalidate() {
        fence.invalidate(SystemClock.elapsedRealtimeNanos())
        scratch.clear()
        fence.owner?.result?.complete(error("VD_FRAME_SOURCE_CHANGED"))
    }

    @Synchronized override fun close() {
        closed = true
        fence.close()
        scratch.close()
        // Wake the waiter now, but never recycle a GPU-owned Bitmap on detach.
        fence.owner?.result?.complete(error("VD_FRAME_SOURCE_CHANGED"))
        if (fence.owner == null) worker?.looper?.quitSafely()
    }

    private fun error(code: String): Bundle = VdStreamResult.error(code)

    private companion object {
        val slots = Semaphore(IVdVirtualDisplay.MAX_SCREENS)
        const val IDLE_MS = 1500L
    }
}
