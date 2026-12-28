package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdIndependentFenceTest {
    @Test fun duplicateContentDoesNotLendAConcurrentCopy() {
        val fence = VdIndependentFence<Any>("float", 4L)
        val stamp = fence.observe(0, 7L)!!
        assertEquals(4L, stamp.createdNs)
        val first = Any()
        val second = Any()
        assertTrue(fence.claim(first, stamp))
        assertFalse(fence.claim(second, stamp))
        assertFalse(fence.release(second))
        assertTrue(fence.release(first))
        assertSame(stamp, fence.observe(0, 9L))
        assertTrue(fence.claim(second, stamp))
        assertFalse(fence.release(first))
        assertSame(second, fence.owner)
        assertTrue(fence.release(second))
    }

    @Test fun rotationOrInvalidDisplayDoesNotResurrectAStamp() {
        val fence = VdIndependentFence<Any>("pip", 1L)
        val old = fence.observe(0, 2L)!!
        val rotated = fence.observe(1, 3L)!!
        val returned = fence.observe(0, 4L)!!
        assertNotEquals(old.epoch, rotated.epoch)
        assertNotEquals(old.epoch, returned.epoch)
        assertEquals(4L, returned.createdNs)
        assertFalse(fence.claim(Any(), old))
        assertNull(fence.observe(null, 5L))
        assertFalse(fence.current(returned))
        assertNotEquals(returned.epoch, fence.observe(0, 6L)!!.epoch)
    }

    @Test fun timeoutAndPauseDoNotFreeTheDestinationWhileGpuOwnsIt() {
        val fence = VdIndependentFence<VdPipResult<String>>("pip", 1L)
        val stamp = fence.observe(0, 2L)!!
        val request = VdPipResult<String>()
        assertTrue(fence.claim(request, stamp))
        assertEquals("timeout", request.await(0, "timeout", "interrupted"))
        fence.invalidate(3L)
        val resumed = fence.observe(0, 4L)!!
        assertFalse(fence.current(stamp))
        assertFalse(fence.claim(VdPipResult(), resumed))
        assertFalse(request.complete("late"))
        assertTrue(fence.release(request))
        assertFalse(fence.release(request))
        assertTrue(fence.claim(VdPipResult(), resumed))
    }

    @Test fun detachOrSameSizeOnADifferentScreenRejectsTheOldLease() {
        val old = VdIndependentFence<Any>("screen1", 7L)
        val replacement = VdIndependentFence<Any>("screen2", 7L)
        val first = old.observe(0, 9L)!!
        val token = Any()
        assertTrue(old.claim(token, first))
        old.close()
        assertNull(old.observe(0, 11L))
        assertFalse(old.current(first))
        assertFalse(replacement.claim(token, first))
        val second = replacement.observe(0, 12L)!!
        assertTrue(replacement.claim(token, second))
        assertTrue(old.release(token))
        assertSame(token, replacement.owner)
        assertFalse(old.claim(Any(), first))
    }
}
