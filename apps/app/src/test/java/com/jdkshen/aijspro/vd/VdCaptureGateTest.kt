package com.jdkshen.aijspro.vd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** FLT-03: detach() retires the in-flight PixelCopy; the next attach may grab at once. */
class VdCaptureGateTest {
    @Test fun detachInvalidatesTheInFlightCopySoTheNextAttachCanGrab() {
        val gate = VdCaptureGate()
        assertFalse(gate.inFlight)
        assertTrue(gate.begin(7))
        assertTrue(gate.inFlight)
        assertFalse("a second copy cannot start while one is in flight", gate.begin(7))
        gate.invalidate()
        assertFalse("detach must publish that no capture is in flight", gate.inFlight)
        assertTrue("the new generation may grab immediately after detach", gate.begin(8))
    }

    @Test fun aLateCallbackFromTheOldGenerationCannotCompleteOrUnblockTheNewOne() {
        val gate = VdCaptureGate()
        assertTrue(gate.begin(7))
        gate.invalidate()
        assertTrue(gate.begin(8))
        assertFalse("old generation callback must not complete the new copy", gate.complete(7))
        assertTrue("the new copy is still in flight", gate.inFlight)
        assertFalse("the new copy cannot be claimed twice", gate.begin(8))
        assertTrue(gate.complete(8))
        assertFalse(gate.inFlight)
        assertFalse("a duplicate completion is ignored", gate.complete(8))
        assertTrue(gate.begin(9))
    }

    @Test fun aStaleCallbackWithoutANewCaptureIsJustIgnored() {
        val gate = VdCaptureGate()
        assertTrue(gate.begin(1))
        gate.invalidate()
        assertFalse(gate.complete(1))
        assertFalse(gate.inFlight)
        assertTrue(gate.begin(2))
    }

    @Test fun detachDropsInFlightSnapshotsAndLateCallbacksReturnBeforeTouchingNewState() {
        val source = locate("src/main/java/com/jdkshen/aijspro/vd/VdPipActivity.kt").readText()
        val lose = source.substringAfter("private fun loseSnapshots()", "")
            .substringBefore("private fun enqueueSnapshot")
        assertTrue("loseSnapshots must drop the in-flight snapshot list",
            lose.contains("inFlightSnapshots = emptyList()"))
        assertTrue("loseSnapshots must invalidate the capture gate", lose.contains("captureGate.invalidate()"))
        val detach = source.substringAfter("private fun detach(", "")
            .substringBefore("private fun handleTouch")
        assertTrue("detach must call loseSnapshots", detach.contains("loseSnapshots()"))
        assertTrue("detach must reset the initial-copy latch so the next attach grabs",
            detach.contains("initialCopyIssued = false"))
        val complete = source.substringAfter("fun complete(error: String?", "")
            .substringBefore("try {\n            PixelCopy.request")
        val gateCheck = complete.indexOf("if (!captureGate.complete(generation))")
        val clear = complete.indexOf("inFlightSnapshots = emptyList()")
        assertTrue("a stale callback must return before clearing the new generation's in-flight snapshots",
            gateCheck >= 0 && clear > gateCheck)
        assertTrue("stale completions must not run the new generation's scheduling",
            complete.contains("if (stillCurrent) {\n                if (snapshotRequests.isNotEmpty()) grabOnce() else scheduleGrab()"))
        assertTrue("grabOnce must consult the gate", source.contains("if (captureGate.inFlight) return"))
        assertTrue("a started capture must claim the gate", source.contains("if (!captureGate.begin(generation))"))
        assertTrue("scheduleGrab must consult the gate", source.contains("captureGate.inFlight || grabScheduled"))
    }

    private fun locate(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fallback = File("apps/app/$relative")
        if (fallback.isFile) return fallback
        error("missing test input: $relative (cwd=${File("").absolutePath})")
    }
}
