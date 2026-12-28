package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdIndependentReadTest {
    @Test fun rejectsLateOrRebuiltSources() {
        assertTrue(VdIndependentRead.accepts(100, 200, 199, 99))
        assertFalse(VdIndependentRead.accepts(100, 200, 199, 101))
        assertFalse(VdIndependentRead.accepts(100, 200, 200, 100))
        assertFalse(VdIndependentRead.accepts(100, 200, 150, 0))
        assertFalse(VdIndependentRead.accepts(100, 200, 99, 1))
        assertFalse(VdIndependentRead.accepts(100, 5_000_000_101L, 105, 1))
    }
    @Test fun jpegOutputCannotAliasScratch() {
        val scratch = VdJpegEncoder.Buffer()
        scratch.write(byteArrayOf(10, 20, 30))
        val bytes = scratch.toByteArray()
        scratch.reset()
        scratch.write(255)
        assertArrayEquals(byteArrayOf(10, 20, 30), bytes)
        assertTrue(scratch.reusable())
        scratch.write(ByteArray(VdJpegEncoder.KEEP_BYTES + 1))
        assertFalse(scratch.reusable())
    }
}
