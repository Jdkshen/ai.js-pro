package com.jdkshen.aijspro.vd

/**
 * One lane per surface lease. Rotation A -> B -> A must not revive A's first stamp.
 * Timeout cancels a waiter, never the GPU's ownership of a destination.
 */
internal class VdIndependentFence<T : Any>(private val lease: String, createdNs: Long) {
    class Stamp(val epoch: String, val createdNs: Long)
    private var current = Stamp(lease, createdNs)
    private var rotation: Int? = null
    private var revision = 0L
    private var closed = false
    var owner: T? = null
        private set

    fun observe(angle: Int?, now: Long): Stamp? {
        if (closed) return null
        if (rotation != null && rotation != angle) invalidate(now)
        rotation = angle
        return if (angle != null) current else null
    }

    fun invalidate(now: Long) {
        rotation = null
        current = Stamp("$lease-${++revision}", now)
    }

    fun close() { closed = true }
    fun current(stamp: Stamp): Boolean = !closed && current === stamp

    fun claim(token: T, stamp: Stamp): Boolean {
        if (owner != null || !current(stamp)) return false
        owner = token
        return true
    }

    fun release(token: T): Boolean {
        if (owner !== token) return false
        owner = null
        return true
    }
}
