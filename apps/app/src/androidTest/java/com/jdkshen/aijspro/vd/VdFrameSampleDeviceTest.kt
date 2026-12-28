package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Android uses ICU. Host JDK tests alone can miss unmatched literal braces and brackets. */
class VdFrameSampleDeviceTest {
    @Test fun androidParsesTaskAndSurfaceWithoutShellAccess() {
        val tasks = """
            RootTask id=12 displayId=46 userId=0
              taskId=12: com.example/.Main visible=true topActivity=ComponentInfo{com.example/.Main}
        """.trimIndent()
        val task = VdFrameSample.taskFor(tasks, 46)
        assertNotNull(task)
        val layers = """
            RequestedLayerState{Task=12#14 parentId=2}
            RequestedLayerState{af1 SurfaceView[com.example/com.example.Main](BLAST)#15 parentId=14}
        """.trimIndent()
        assertEquals("SurfaceView", VdFrameSample.layerFor(layers, task!!)?.type)
    }
}
