package com.jdkshen.aijspro.vd

import android.view.MotionEvent

/**
 * FLT-04: turns one Android touch event into a complete pointer snapshot for VdTouchQueue.
 *
 * Android already reports every active pointer on every event, including the one being
 * lifted in ACTION_POINTER_UP, so the sender does not need per-pointer bookkeeping. Pure
 * state: unit tests drive this without allocating MotionEvent.
 */
internal class VdTouchFrames {
    class Frame(
        val action: Int,
        val actionIndex: Int,
        val pointerIds: IntArray,
        val xs: IntArray,
        val ys: IntArray,
        val time: Long
    )

    private var active: Frame? = null

    /**
     * Feed the snapshot of one MotionEvent. Returns the frames to queue in order: a CANCEL
     * for a still-active stream before a fresh DOWN, otherwise the event itself. Unknown
     * actions are ignored; a malformed snapshot cancels the active stream instead of leaking
     * a half-tracked pointer into the guest.
     */
    fun accept(maskedAction: Int, actionIndex: Int,
               pointerIds: IntArray, xs: IntArray, ys: IntArray, time: Long): List<Frame> {
        val count = pointerIds.size
        if (count < 1 || count > VdTouchQueue.MAX_POINTERS || xs.size != count || ys.size != count) {
            return cancelFrames(time)
        }
        for (i in 0 until count) {
            if (pointerIds[i] < 0) return cancelFrames(time)
            for (j in 0 until i) if (pointerIds[j] == pointerIds[i]) return cancelFrames(time)
        }
        val current = active
        when (maskedAction) {
            MotionEvent.ACTION_DOWN -> {
                if (count != 1 || actionIndex != 0) return cancelFrames(time)
                val fresh = Frame(VdTouchQueue.DOWN, 0, pointerIds, xs, ys, time)
                active = fresh
                return if (current == null) listOf(fresh) else listOf(cancelFrame(current, time), fresh)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (current == null || count < 2 || actionIndex !in 0 until count) return cancelFrames(time)
                val frame = Frame(VdTouchQueue.POINTER_DOWN, actionIndex, pointerIds, xs, ys, time)
                active = frame
                return listOf(frame)
            }
            MotionEvent.ACTION_MOVE -> {
                if (current == null) return emptyList()
                val frame = Frame(VdTouchQueue.MOVE, 0, pointerIds, xs, ys, time)
                active = frame
                return listOf(frame)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (current == null || count < 2 || actionIndex !in 0 until count) return cancelFrames(time)
                val frame = Frame(VdTouchQueue.POINTER_UP, actionIndex, pointerIds, xs, ys, time)
                active = remaining(frame)
                return listOf(frame)
            }
            MotionEvent.ACTION_UP -> {
                if (current == null || count != 1) return cancelFrames(time)
                active = null
                return listOf(Frame(VdTouchQueue.UP, 0, pointerIds, xs, ys, time))
            }
            MotionEvent.ACTION_CANCEL -> return cancelFrames(time)
            else -> return emptyList()
        }
    }

    /** CANCEL for the still-active snapshot, then clears the stream; null when idle. */
    fun cancel(time: Long): Frame? {
        val current = active ?: return null
        active = null
        return cancelFrame(current, time)
    }

    fun reset() { active = null }

    private fun cancelFrames(time: Long): List<Frame> = cancel(time)?.let { listOf(it) } ?: emptyList()

    private fun cancelFrame(current: Frame, time: Long) =
        Frame(VdTouchQueue.CANCEL, 0, current.pointerIds, current.xs, current.ys, time)

    /** After POINTER_UP only the pointers still down stay active for a later CANCEL. */
    private fun remaining(frame: Frame): Frame {
        val count = frame.pointerIds.size - 1
        val ids = IntArray(count); val xs = IntArray(count); val ys = IntArray(count)
        var at = 0
        for (i in frame.pointerIds.indices) {
            if (i == frame.actionIndex) continue
            ids[at] = frame.pointerIds[i]; xs[at] = frame.xs[i]; ys[at] = frame.ys[i]; at++
        }
        return Frame(VdTouchQueue.MOVE, 0, ids, xs, ys, frame.time)
    }
}
