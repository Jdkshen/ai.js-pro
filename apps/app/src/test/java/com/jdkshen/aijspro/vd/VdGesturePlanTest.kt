package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdGesturePlanTest {
    private val size = VdSize.resolve(720,1591,320,0,0,0)
    private fun path(start: Int, duration: Int, x: Int = 10) =
        """[{"x":$x,"y":0,"startTime":$start,"t":0},{"x":100,"y":1590,"t":$duration}]"""

    private fun edges(vararg strokes: String): List<String> {
        val plan = VdGesturePlan(strokes.joinToString(",", "[", "]"), size)
        val events = mutableListOf<String>()
        var time = -1
        plan.play(object : VdGesturePlan.Sink {
            override fun waitUntil(ms: Int) {
                assertTrue(ms >= time)
                time = ms
            }
            override fun send(edge: VdGesturePlan.Edge, index: Int, active: List<VdGesturePlan.Finger>) {
                if (edge != VdGesturePlan.Edge.MOVE) {
                    events.add("$time/$edge/$index/" + active.joinToString("") { it.id.toString() })
                }
                if (time == 50 && active[0].id == 0) assertEquals(55f, active[0].x, .01f)
                assertTrue(active.all { it.x >= 0 && it.x < 720 && it.y >= 0 && it.y < 1591 })
            }
        })
        return events
    }

    @Test fun overlapPreservesIdsWhenFirstPointerLifts() {
        assertEquals(listOf("0/DOWN/0/0", "50/DOWN/1/01", "100/UP/0/01", "130/UP/0/1"),
            edges(path(0,100), path(50,80)))
    }

    @Test fun simultaneousReleaseAndLaterStrokeAreSeparate() {
        assertEquals(listOf("0/DOWN/0/0", "0/DOWN/1/01", "80/UP/1/01", "80/UP/0/0", "80/DOWN/0/2", "95/UP/0/2"),
            edges(path(0,80), path(0,80), path(80,15)))
    }

    @Test fun outOfBoundsAndInvalidTimelinesRejectedBeforeDelivery() {
        for (bad in listOf(path(0,30,720), path(0,30,-1), path(0,0), path(1,60000),
            path(0,50).replace("1590","1591"), path(0,50).replace("1590","0.5"),
            path(0,50).replace(":0}",":2}"))) {
            assertThrows(IllegalArgumentException::class.java) { edges(path(0,20),bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { edges(*Array(11){path(0,5)}) }
    }
}
