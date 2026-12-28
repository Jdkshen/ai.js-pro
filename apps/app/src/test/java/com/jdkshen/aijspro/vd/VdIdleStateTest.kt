package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdIdleStateTest {
    @Test fun idleInventoryKeepsProviderAndGeometryContract() {
        for (provider in listOf("shizuku", "internal-adb")) for (slot in 1..3) {
            val state = VdHost.idleStatus(slot, provider)
            assertFalse(state["ok"].asBoolean)
            assertFalse(state.has("error"))
            assertEquals(slot, state["slot"].asInt)
            assertEquals(provider, state["backend"].asString)
            for (key in listOf("displayId", "width", "height", "dpi")) assertEquals(-1, state[key].asInt)
            for (key in listOf("frames", "frameBytes", "lastFrameAgoMs")) assertTrue(state[key].isJsonNull)
        }
    }
}
