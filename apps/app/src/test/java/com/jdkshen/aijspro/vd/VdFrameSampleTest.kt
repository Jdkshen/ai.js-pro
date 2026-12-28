package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdFrameSampleTest {
    private val pkg = "com.example.demo"
    private val first = "taskId=16: $pkg/.Main userId=0 visible=true topActivity=ComponentInfo{$pkg/.Main}"
    private val second = first.replace("16:", "178:")
    private val tasks = "RootTask id=16 displayId=0\n  $first\nRootTask id=178 displayId=44\n  $second"
    private val layer = "abd12 SurfaceView[$pkg/$pkg.Main](BLAST)"
    private val dump = """
        RequestedLayerState{Task=16#5 parentId=1}
        RequestedLayerState{Task=178#15 parentId=3}
        RequestedLayerState{VRI-$pkg/$pkg.Main#16 parentId=15}
        RequestedLayerState{$layer#17 parentId=5}
        RequestedLayerState{$layer#18 parentId=19}
        RequestedLayerState{Bounds for - $pkg/$pkg.Main#19 parentId=15}
    """.trimIndent()
    @Test fun noMainScreenFallbackAndNoAmbiguousTarget() {
        assertNull(VdFrameSample.taskFor(tasks, 0))
        assertNull(VdFrameSample.taskFor(tasks, 45))
        assertNull(VdFrameSample.taskFor(tasks.replace("visible=true", "visible=false"), 44))
        assertNull(VdFrameSample.taskFor("$tasks\n$first", 44))
        val task = VdFrameSample.taskFor(tasks, 44)!!
        assertEquals(178, task.id)
        assertEquals("$layer#18", VdFrameSample.layerFor(dump, task)?.name)
        assertNull(VdFrameSample.layerFor("$dump\nRequestedLayerState{$layer#22 parentId=15}", task))
        assertNull(VdFrameSample.layerFor(dump.replace(pkg, "other.app"), task))
        assertNull(VdFrameSample.layerFor(dump.replace(pkg, "abc';echo hi"), task))
        assertEquals("Window", VdFrameSample.layerFor(dump.replace("parentId=19", "parentId=5"), task)?.type)
    }
    @Test fun actualPresentTimesOnlyAndNoStaleSample() {
        val now = 10_000_000_000L
        val rows = (0..30).joinToString("\n") { "111\t"+(now-1_000_000_000L+it*1_000_000_000L/30)+"\t222" }
        val data = "8333333\n0 0 0\n$rows\n1 $now 2\n1 9223372036854775807 1"
        val sample = VdFrameSample.measure(data, now)!!
        assertEquals(30.0, sample.fps, .01)
        assertEquals(31, sample.frames)
        assertEquals(33.3, sample.p95Ms, .01)
        assertEquals(1000L, sample.spanMs)
        assertNull(VdFrameSample.measure(data, now+500_000_000L))
        assertNull(VdFrameSample.measure("$rows\n1 9900000000 2", now))
        assertNull(VdFrameSample.measure("123\n1 0 0\n1 $now 0", now))
    }
}
