package com.jdkshen.aijspro.mcp

import com.jdkshen.runtime.contract.RunRequest
import com.jdkshen.runtime.contract.RunState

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
internal class McpExecutionSignal(
    val request: RunRequest = RunRequest("", RunRequest.Origin.MCP, "")
) {
    private val finished = CountDownLatch(1)

    // The host owns process totals. This projection orders the MCP listener and waiters only.
    private val events = RunState(request, false).apply { queue("") }
    val snapshot: RunState.Snapshot get() = events.snapshot()
    val state: String get() = snapshot.phase.legacy()

    @Synchronized
    fun starting(): Boolean = events.advance(RunState.Phase.STARTING)

    @Synchronized
    fun start(onStart: () -> Unit): Boolean {
        if (state != "QUEUED") return false
        onStart()
        events.advance(RunState.Phase.RUNNING)
        return true
    }

    @Synchronized
    fun requestStop(onStop: () -> Unit): Boolean {
        if (state != "QUEUED" && state != "RUNNING") return false
        onStop()
        events.advance(RunState.Phase.STOPPING)
        return true
    }

    /** A phone-side stop is already in flight. Mirror it once, never infer a terminal result. */
    fun observeHostStop(hostRunId: String?, stopRequested: Boolean): RunState.Snapshot {
        if (stopRequested && hostRunId == request.runId) requestStop {}
        return snapshot
    }

    @Synchronized
    fun finish(stateIfUninterrupted: String, publish: (String) -> Unit): String? {
        if (state !in ACTIVE_STATES) return null
        // A stop request can race a terminal reply already in flight.
        val terminal = stateIfUninterrupted
        publish(terminal)
        events.advance(if (terminal == "STOPPED") RunState.Phase.CANCELLED else RunState.Phase.valueOf(terminal))
        finished.countDown()
        return terminal
    }

    @Throws(InterruptedException::class)
    fun await(timeout: Long, unit: TimeUnit): Boolean = finished.await(timeout, unit)

    companion object {
        val ACTIVE_STATES = setOf("QUEUED", "RUNNING", "STOPPING")
    }
}
