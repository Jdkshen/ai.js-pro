package com.jdkshen.aijspro.vd

/**
 * FLT-03: PixelCopy is single-flight per surface generation.
 *
 * detach() invalidates the token so the next attach can grab immediately and a late
 * callback from the old generation can neither complete nor unblock the new generation.
 */
internal class VdCaptureGate {
    private var owner: Long = NONE

    val inFlight: Boolean get() = owner != NONE

    /** Returns false when a copy is already in flight; otherwise claims it for generation. */
    fun begin(generation: Long): Boolean {
        if (owner != NONE) return false
        owner = generation
        return true
    }

    /** True only for the generation that started the copy; clears the in-flight claim. */
    fun complete(generation: Long): Boolean {
        if (owner != generation) return false
        owner = NONE
        return true
    }

    /** detach() retires the copy: callbacks that arrive afterwards are stale no-ops. */
    fun invalidate() { owner = NONE }

    private companion object { const val NONE = Long.MIN_VALUE }
}
