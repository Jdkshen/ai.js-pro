package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import com.jdkshen.aijspro.vd.VdPipActivity.SnapshotRefresh
import java.util.concurrent.Executors

/** One instance per surface lease. The initial frame and explicit reads share a single copy slot. */
internal class VdFloatingFrames(
    private val ui: Handler,
    private val owner: String,
    private val surface: Surface,
    private val size: VdSize,
    displayId: Int,
    private val firstResult: (SnapshotRefresh) -> Unit
) {
    val stream = VdSurfaceFrames(surface, size.width, size.height, "PIXEL_COPY_FLOATING", displayId)
    private val pending = ArrayList<VdPipResult<SnapshotRefresh>>()
    private var active = emptyList<VdPipResult<SnapshotRefresh>>()
    private var copying = false
    private var observed = 0L
    private var attempted = 0L
    private var initial = true
    @Volatile private var closed = false

    fun onDrawn() {
        if (!initial || closed) return
        observed++
        capture()
    }

    fun read(request: VdPipResult<SnapshotRefresh>) {
        pending.removeAll { it.done }
        if (request.done) return
        if (closed || !surface.isValid) {
            request.complete(SnapshotRefresh(error = "VD_FRAME_SURFACE_LOST"))
        } else if (pending.size + active.size >= VdImageSnapshotter.Options.DEFAULT_MAX_CONCURRENT_READS) {
            request.complete(SnapshotRefresh(error = "VD_FRAME_BUSY"))
        } else {
            pending.add(request)
            capture()
        }
    }

    fun close() {
        closed = true
        stream.close()
        val lost = SnapshotRefresh(error = "VD_FRAME_SURFACE_LOST")
        active.forEach { it.complete(lost) }
        pending.forEach { it.complete(lost) }
        pending.clear()
    }

    private fun capture() {
        if (closed || copying) return
        pending.removeAll { it.done }
        if (pending.isEmpty() && (!initial || attempted == observed)) return
        // Reads submitted after PixelCopy starts must wait for another copy.
        active = pending.toList()
        pending.clear()
        attempted = observed
        copying = true
        val bitmap = stream.independent.takeScratch() ?: runCatching {
            Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            finish(null, SnapshotRefresh(error = "VD_FRAME_ALLOCATION_FAILED"))
            return
        }
        try {
            val started = SystemClock.elapsedRealtimeNanos()
            PixelCopy.request(surface, bitmap, { code ->
                when {
                    closed -> finish(bitmap, SnapshotRefresh(error = "VD_FRAME_SURFACE_LOST"))
                    code == PixelCopy.ERROR_SOURCE_NO_DATA -> finish(bitmap, SnapshotRefresh(error = "VD_FRAME_NO_FRAME"))
                    code != PixelCopy.SUCCESS -> finish(bitmap, SnapshotRefresh(error = "VD_FRAME_COPY_FAILED_" + code))
                    else -> {
                        val observedAt = SystemClock.uptimeMillis()
                        val copied = SystemClock.elapsedRealtimeNanos()
                        encoder.execute {
                            val result = runCatching { publish(bitmap, observedAt, started, copied) }
                                .getOrElse { SnapshotRefresh(error = "VD_FRAME_ENCODE_FAILED") }
                            ui.post { finish(bitmap, result) }
                        }
                    }
                }
            }, ui)
        } catch (_: RuntimeException) {
            finish(bitmap, SnapshotRefresh(error = "VD_FRAME_COPY_FAILED"))
        }
    }

    private fun publish(bitmap: Bitmap, observedAt: Long, started: Long, copied: Long): SnapshotRefresh {
        if (closed) return SnapshotRefresh(error = "VD_FRAME_SURFACE_LOST")
        val receipt = VdHost.encodeAndPublish(jpeg, bitmap, owner, "PIXEL_COPY_FLOATING",
            observedAt, started, copied) { !closed }
            ?: return SnapshotRefresh(error = if (closed) "VD_FRAME_SURFACE_LOST" else "VD_FRAME_PUBLISH_FAILED")
        return SnapshotRefresh(frame = receipt)
    }

    private fun finish(bitmap: Bitmap?, result: SnapshotRefresh) {
        if (closed) {
            bitmap?.recycle()
            return
        }
        if (bitmap != null) {
            if (result.error == null) stream.independent.releaseScratch(bitmap, ui)
            else bitmap.recycle()
        }
        copying = false
        active.forEach { it.complete(result) }
        active = emptyList()
        if (initial && result.error != "VD_FRAME_NO_FRAME") {
            initial = false
            firstResult(result)
        }
        capture()
    }

    companion object {
        private val jpeg = VdJpegEncoder() // only used by the single encoder worker
        private val encoder = Executors.newSingleThreadExecutor { Thread(it, "vd-float-jpeg").apply { isDaemon = true } }
    }
}
