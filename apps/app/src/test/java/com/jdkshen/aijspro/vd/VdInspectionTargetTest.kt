package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdInspectionTargetTest {
    private val target = VdInspectionTarget(2, 78, 1080, 2400, 105, 22, 221, 993, 2285)

    @Test fun guestEdgesAreClippedToTheVisibleTexture() {
        assertEquals(22, target.xEdge(-200))
        assertEquals(993, target.xEdge(1080))
        assertEquals(221, target.yEdge(0))
        assertEquals(221, target.yEdge(105))
        assertEquals(2285, target.yEdge(2550))
    }

    @Test fun touchAndInspectionAgreeOnAllRowsOfThreeScaledWindows() {
        for (t in listOf(target, target.copy(top = 0, bottom = 2378),
            VdInspectionTarget(1, 93, 720, 1600, 0, 12, 160, 342, 893))) {
            val guest = VdInspectionTarget.decode(t.encode())
            assertEquals(t, guest)
            for (y in t.y until t.bottom) {
                val source = t.top + VdFloatingLayout.coordinate((y - t.y).toFloat(), t.bottom - t.y, t.height - t.top)
                assertTrue(guest.yEdge(source) <= y && y < guest.yEdge(source + 1))
            }
            for (x in t.left until t.right) {
                val source = VdFloatingLayout.coordinate((x - t.left).toFloat(), t.right - t.left, t.width)
                assertTrue(guest.xEdge(source) <= x && x < guest.xEdge(source + 1))
            }
        }
    }

    @Test fun invalidProjectionDoesNotResolveToTheHost() {
        assertThrows(IllegalArgumentException::class.java) { target.copy(displayId = 0) }
        assertThrows(IllegalArgumentException::class.java) { target.copy(top = target.height) }
        assertThrows(IllegalArgumentException::class.java) { target.copy(left = target.right) }
        assertThrows(IllegalArgumentException::class.java) { VdInspectionTarget.decode(intArrayOf(1, 2)) }
    }
}
