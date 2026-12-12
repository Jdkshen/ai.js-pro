package com.jdkshen.aijspro.mcp

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lookup IDs are opaque to clients; the independently stored sequence orders cursor pages. */
internal class McpExecutionIdentity(val instance: UUID = UUID.randomUUID()) {
    private val prefix = "mcp-$instance-"

    fun id(sequence: Int): String = "$prefix$sequence"

    fun missingCode(id: String): String =
        if (!id.startsWith(prefix) && (legacyId.matches(id) || issuedId.matches(id))) {
            "SERVICE_RESTARTED"
        } else {
            "EXECUTION_NOT_FOUND"
        }

    companion object {
        private val legacyId = Regex("mcp-[1-9][0-9]{0,9}")
        private val issuedId = Regex("mcp-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-[1-9][0-9]{0,9}")
    }
}

/** Result data is published before the terminal state, which wakes all current waiters. */
internal class McpExecutionSignal {
    private val finished = CountDownLatch(1)

    @Volatile
    var state = "QUEUED"
        private set

    @Synchronized
    fun start(onStart: () -> Unit): Boolean {
        if (state != "QUEUED") return false
        onStart()
        state = "RUNNING"
        return true
    }

    @Synchronized
    fun requestStop(onStop: () -> Unit): Boolean {
        if (state != "QUEUED" && state != "RUNNING") return false
        onStop()
        state = "STOPPING"
        return true
    }

    @Synchronized
    fun finish(stateIfUninterrupted: String, publish: (String) -> Unit): String? {
        if (state !in ACTIVE_STATES) return null
        val terminal = if (state == "STOPPING") "STOPPED" else stateIfUninterrupted
        publish(terminal)
        state = terminal
        finished.countDown()
        return terminal
    }

    @Throws(InterruptedException::class)
    fun await(timeout: Long, unit: TimeUnit): Boolean = finished.await(timeout, unit)

    companion object {
        val ACTIVE_STATES = setOf("QUEUED", "RUNNING", "STOPPING")
    }
}
