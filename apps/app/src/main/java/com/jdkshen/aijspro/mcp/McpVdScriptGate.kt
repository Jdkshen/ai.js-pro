package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/**
 * In-process admission for script launches on the virtual displays.
 *
 * Every display change goes through [McpVdTool.withDisplayLifecycle]. [launch] keeps the
 * "screen is still the same incarnation" check and the actual submit inside that same lock,
 * so an explicit vdstop which has already returned can no longer be followed by a late
 * submit for the stopped screen. A vdtriple run additionally reserves its screen between
 * the last busy check and the launch acknowledgement ([reserve]); any other launch admitted
 * while that reservation or an admitted launch is in flight gets VD_SCRIPT_BUSY.
 *
 * A confirmed vdstop advances the per-display generation. The attach wait in
 * [McpVdScript.confirm] compares that generation, so a different screen which happens to
 * reuse the same displayId cannot be mistaken for the screen the script was submitted to.
 */
internal object McpVdScriptGate {
    class Ticket internal constructor(val displayId: Int, val generation: Long) {
        internal var reserved = false
        internal var active = false
        internal var released = false
    }

    private class Slot(var generation: Long = 0L, var reserved: Ticket? = null, var active: Int = 0)

    // Guarded by @Synchronized on the functions below; always taken after withDisplayLifecycle.
    private val slots = HashMap<Int, Slot>()
    private val own = ThreadLocal<Ticket?>()

    private fun slot(displayId: Int) = slots.getOrPut(displayId) { Slot() }

    /**
     * Check the live screen and submit while holding the display lifecycle lock.
     * Throws VD_DISPLAY_CHANGED before submit when the screen is gone, and
     * VD_SCRIPT_BUSY when another thread is launching (or has reserved) this display.
     */
    fun <T> launch(displayId: Int, screen: () -> JsonObject, submit: () -> T): Pair<Ticket, T> =
        McpVdTool.withDisplayLifecycle { launchLocked(displayId, screen, submit) }

    @Synchronized
    private fun <T> launchLocked(displayId: Int, screen: () -> JsonObject, submit: () -> T): Pair<Ticket, T> {
        McpVdScript.checkScreen(displayId, screen())
        val ticket = admit(displayId)
        try {
            return ticket to submit()
        } catch (error: Throwable) {
            releaseLocked(ticket)
            throw error
        }
    }

    /**
     * Admit a phone-side launch while the caller holds the display lifecycle lock.
     * Throws VD_SCRIPT_BUSY when another thread holds a vdtriple reservation.
     */
    @Synchronized
    fun admit(displayId: Int): Ticket {
        val state = slot(displayId)
        val reserved = state.reserved
        if (reserved != null && reserved !== own.get())
            throw ToolkitException("VD_SCRIPT_BUSY", "该屏已有脚本正在启动，请稍后重试")
        val ticket = Ticket(displayId, state.generation)
        ticket.active = true
        state.active++
        return ticket
    }

    /**
     * Reserve a display for a vdtriple run. The caller already checked busy under the same
     * display lifecycle lock. Returns null when another reservation already exists.
     */
    @Synchronized
    fun reserve(displayId: Int): Ticket? {
        val state = slot(displayId)
        if (state.reserved != null) return null
        val ticket = Ticket(displayId, state.generation).also { it.reserved = true }
        state.reserved = ticket
        own.set(ticket)
        return ticket
    }

    /** True while a script is being admitted or confirmed, or a vdtriple run holds a reservation. */
    @Synchronized
    fun busy(displayId: Int): Boolean {
        val state = slots[displayId] ?: return false
        return state.reserved != null || state.active > 0
    }

    /** True while [ticket] still names the same screen incarnation (no confirmed vdstop since). */
    @Synchronized
    fun live(ticket: Ticket): Boolean = slot(ticket.displayId).generation == ticket.generation

    fun release(ticket: Ticket) = releaseLocked(ticket)

    @Synchronized
    private fun releaseLocked(ticket: Ticket) {
        if (ticket.released) return
        ticket.released = true
        val state = slots[ticket.displayId]
        if (state != null) {
            if (state.reserved === ticket) state.reserved = null
            if (ticket.active) {
                ticket.active = false
                state.active = (state.active - 1).coerceAtLeast(0)
            }
        }
        if (own.get() === ticket) own.remove()
    }

    /** A confirmed vdstop invalidates every ticket issued for that display. */
    @Synchronized
    fun stopped(displayId: Int) {
        slot(displayId).generation++
    }

    /** Test-only reset. Never call while a launch or reservation is in flight. */
    @Synchronized
    fun reset() {
        slots.clear()
        own.remove()
    }
}
