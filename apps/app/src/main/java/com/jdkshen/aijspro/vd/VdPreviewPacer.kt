package com.jdkshen.aijspro.vd

/** One clock per floating window. Advance by whole periods even after a late vsync. */
internal class VdPreviewPacer {
    private val period = 1_000_000_000L / IVdVirtualDisplay.GAME_REFRESH_RATE
    private var deadline = 0L

    fun reset() { deadline = 0L }

    fun due(now: Long): Boolean {
        // Allow fractional refresh rates and rounding without skipping a complete vsync.
        if (now + 1_000_000L < deadline) return false
        if (deadline == 0L || now - deadline >= period) deadline = now
        deadline += period
        return true
    }
}

/** Rates are texture updates, never a claim about engine FPS or physical scanout.
 * A session writes from its UI thread. Readers can sample the last completed interval. */
internal class VdPreviewMeter {
    private var firstMs = -1L
    private var lastStamp = 0L
    private var intervals = 0
    private data class Reading(val time: Long, val fps: Double)
    @Volatile private var last: Reading? = null

    fun reset() {
        firstMs = -1L
        lastStamp = 0
        intervals = 0
        last = null
    }

    fun record(nowMs: Long, bufferTimestamp: Long) {
        if (bufferTimestamp != 0L && bufferTimestamp == lastStamp) return
        lastStamp = bufferTimestamp
        val elapsed = nowMs - firstMs
        if (firstMs < 0 || elapsed > 2000) {
            firstMs = nowMs
            intervals = 0
            last = null
            return
        }
        intervals++
        if (elapsed >= 1000) {
            last = Reading(nowMs, kotlin.math.round(intervals * 10000.0 / elapsed) / 10.0)
            intervals = 0
            firstMs = nowMs
        }
    }

    fun read(nowMs: Long): Double? = last?.takeIf { nowMs - it.time in 0..1500L }?.fps
}
