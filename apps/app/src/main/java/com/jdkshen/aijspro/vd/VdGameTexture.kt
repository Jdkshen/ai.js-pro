package com.jdkshen.aijspro.vd

import android.content.Context
import android.view.Choreographer
import android.view.TextureView

/**
 * TextureView marks its layer dirty before calling invalidate() on producer frames.
 * Preserve its listener and consume the latest buffer once per preview deadline.
 * Only schedule while dirty, including the last frame of a burst. Do not throttle
 * the host window, its controls, layout, or the other virtual displays.
 */
internal class VdGameTexture(context: Context) : TextureView(context), Choreographer.FrameCallback {
    private val pacer = VdPreviewPacer()
    private var clock: Choreographer? = null
    private var queued = false

    // The app icon fully covers the texture. Keep the lease and PixelCopy alive
    // without redrawing the hidden preview at 30 fps. Restore on the next vsync.
    private var icon = false

    fun setIconMode(value: Boolean) {
        if (icon == value) return
        icon = value
        clock?.removeFrameCallback(this)
        queued = false
        pacer.reset()
        if (!icon) super.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        clock = Choreographer.getInstance()
    }

    override fun onDetachedFromWindow() {
        clock?.removeFrameCallback(this)
        clock = null
        queued = false
        pacer.reset()
        super.onDetachedFromWindow()
    }

    override fun invalidate() {
        val scheduler = clock
        if (scheduler == null || !isAvailable || isLayoutRequested) {
            super.invalidate()
        } else if (!queued) {
            queued = true
            if (icon) scheduler.postFrameCallbackDelayed(this, 500L)
            else scheduler.postFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        val scheduler = clock ?: return
        if (!isAvailable || pacer.due(frameTimeNanos)) {
            queued = false
            super.invalidate()
        } else {
            scheduler.postFrameCallback(this)
        }
    }
}
