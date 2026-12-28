package com.jdkshen.aijspro.vd

import android.view.MotionEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** FLT-04: manual previews must forward every pointer, including POINTER_DOWN/UP edges. */
class VdTouchFramesTest {
    private fun accept(
        frames: VdTouchFrames, action: Int, index: Int,
        ids: IntArray, xs: IntArray, ys: IntArray, time: Long
    ) = frames.accept(action, index, ids, xs, ys, time)

    @Test fun pointerDownIsForwardedWithEveryActivePointerAndPointerUpRemovesOne() {
        val frames = VdTouchFrames()
        val down = accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        assertEquals(1, down.size)
        assertEquals(VdTouchQueue.DOWN, down[0].action)
        assertEquals(0, down[0].actionIndex)
        assertArrayEquals(intArrayOf(0), down[0].pointerIds)

        val second = accept(frames, MotionEvent.ACTION_POINTER_DOWN, 1,
            intArrayOf(0, 1), intArrayOf(10, 30), intArrayOf(20, 40), 110)
        assertEquals(1, second.size)
        assertEquals("ACTION_POINTER_DOWN must no longer be dropped", VdTouchQueue.POINTER_DOWN, second[0].action)
        assertEquals(1, second[0].actionIndex)
        assertArrayEquals(intArrayOf(0, 1), second[0].pointerIds)
        assertArrayEquals(intArrayOf(10, 30), second[0].xs)
        assertArrayEquals(intArrayOf(20, 40), second[0].ys)

        val move = accept(frames, MotionEvent.ACTION_MOVE, 0,
            intArrayOf(0, 1), intArrayOf(12, 32), intArrayOf(22, 42), 120)
        assertEquals(VdTouchQueue.MOVE, move[0].action)
        assertArrayEquals("a second-finger move keeps both pointers", intArrayOf(0, 1), move[0].pointerIds)
        assertArrayEquals(intArrayOf(12, 32), move[0].xs)

        val lifted = accept(frames, MotionEvent.ACTION_POINTER_UP, 0,
            intArrayOf(0, 1), intArrayOf(14, 34), intArrayOf(24, 44), 130)
        assertEquals(VdTouchQueue.POINTER_UP, lifted[0].action)
        assertEquals(0, lifted[0].actionIndex)
        assertArrayEquals(intArrayOf(0, 1), lifted[0].pointerIds)

        val lastMove = accept(frames, MotionEvent.ACTION_MOVE, 0,
            intArrayOf(1), intArrayOf(35), intArrayOf(45), 140)
        assertArrayEquals(intArrayOf(1), lastMove[0].pointerIds)
        val up = accept(frames, MotionEvent.ACTION_UP, 0, intArrayOf(1), intArrayOf(36), intArrayOf(46), 150)
        assertEquals(VdTouchQueue.UP, up[0].action)
        assertNull(frames.cancel(160))
    }

    @Test fun aFreshDownCancelsTheOldStreamBeforeStartingANewOne() {
        val frames = VdTouchFrames()
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        val restart = accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(50), intArrayOf(60), 200)
        assertEquals(2, restart.size)
        assertEquals(VdTouchQueue.CANCEL, restart[0].action)
        assertArrayEquals(intArrayOf(0), restart[0].pointerIds)
        assertArrayEquals(intArrayOf(10), restart[0].xs)
        assertEquals(200, restart[0].time)
        assertEquals(VdTouchQueue.DOWN, restart[1].action)
        assertArrayEquals(intArrayOf(50), restart[1].xs)
        assertEquals(200, restart[1].time)
    }

    @Test fun afterPointerUpOnlyTheRemainingPointerBelongsToTheActiveStream() {
        val frames = VdTouchFrames()
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        accept(frames, MotionEvent.ACTION_POINTER_DOWN, 1, intArrayOf(0, 1), intArrayOf(10, 30), intArrayOf(20, 40), 110)
        accept(frames, MotionEvent.ACTION_POINTER_UP, 0, intArrayOf(0, 1), intArrayOf(14, 34), intArrayOf(24, 44), 130)
        val cancel = frames.cancel(200)
        assertEquals(VdTouchQueue.CANCEL, cancel!!.action)
        assertArrayEquals(intArrayOf(1), cancel.pointerIds)
        assertArrayEquals(intArrayOf(34), cancel.xs)
        assertArrayEquals(intArrayOf(44), cancel.ys)
        assertNull("the active pointer was released", frames.cancel(210))
    }

    @Test fun cancelEventAndCancelCallEmitTheActiveSnapshotAndClearState() {
        val frames = VdTouchFrames()
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        val cancelled = accept(frames, MotionEvent.ACTION_CANCEL, 0, intArrayOf(0), intArrayOf(11), intArrayOf(21), 110)
        assertEquals(1, cancelled.size)
        assertEquals(VdTouchQueue.CANCEL, cancelled[0].action)
        assertArrayEquals(intArrayOf(0), cancelled[0].pointerIds)
        assertNull(frames.cancel(120))
        assertTrue("a move without an active stream is ignored",
            accept(frames, MotionEvent.ACTION_MOVE, 0, intArrayOf(0), intArrayOf(1), intArrayOf(2), 130).isEmpty())
    }

    @Test fun malformedSnapshotsCancelInsteadOfLeakingAHalfTrackedPointer() {
        val frames = VdTouchFrames()
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        val badIndex = accept(frames, MotionEvent.ACTION_POINTER_DOWN, 5,
            intArrayOf(0, 1), intArrayOf(10, 30), intArrayOf(20, 40), 110)
        assertEquals(1, badIndex.size)
        assertEquals(VdTouchQueue.CANCEL, badIndex[0].action)
        assertTrue(frames.cancel(120) == null)
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 200)
        val duplicate = accept(frames, MotionEvent.ACTION_POINTER_DOWN, 1,
            intArrayOf(0, 0), intArrayOf(10, 30), intArrayOf(20, 40), 210)
        assertEquals(VdTouchQueue.CANCEL, duplicate[0].action)
    }

    @Test fun unrelatedActionsAreIgnoredWithoutEndingTheActiveStream() {
        val frames = VdTouchFrames()
        accept(frames, MotionEvent.ACTION_DOWN, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 100)
        assertTrue(accept(frames, MotionEvent.ACTION_OUTSIDE, 0, intArrayOf(0), intArrayOf(10), intArrayOf(20), 110).isEmpty())
        val cancel = frames.cancel(120)
        assertEquals(VdTouchQueue.CANCEL, cancel!!.action)
    }

    @Test fun bothManualPreviewsRouteMotionEventsThroughThisSnapshotTranslator() {
        fun locate(relative: String): File {
            val direct = File(relative)
            if (direct.isFile) return direct
            val fallback = File("apps/app/$relative")
            if (fallback.isFile) return fallback
            error("missing test input: $relative (cwd=${File("").absolutePath})")
        }
        for (name in listOf("VdFloatingPreview.kt", "VdPipActivity.kt")) {
            val source = locate("src/main/java/com/jdkshen/aijspro/vd/$name").readText()
            assertTrue("$name must translate MotionEvents through VdTouchFrames",
                source.contains("touchFrames.accept(event.actionMasked, event.actionIndex"))
            assertTrue("$name must enqueue the whole pointer snapshot",
                source.contains("frame.pointerIds, frame.xs, frame.ys, frame.time"))
            assertTrue("$name must not find only the first pointer index",
                !source.contains("event.findPointerIndex("))
        }
        val service = locate("src/main/java/com/jdkshen/aijspro/vd/VdVirtualDisplayService.java").readText()
        assertTrue(service.contains("touchOwnedPointers(String owner"))
        assertTrue(service.contains("injectTouchSnapshot("))
        assertTrue(service.contains("VdTouchRules.motionAction"))
        val aidl = locate("src/main/aidl/com/jdkshen/aijspro/vd/IVdVirtualDisplay.aidl").readText()
        assertTrue(aidl.contains("touchOwnedPointers("))
    }
}
