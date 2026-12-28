package com.jdkshen.aijspro.vd

import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VdKeepAliveTest {
    private fun json(s: String) = JsonParser().parse(s).asJsonObject

    @Test fun anyLiveScreenKeepsMainProcessAlive() {
        val inventory = json("{\"ok\":true,\"screens\":[{\"ok\":false},{\"ok\":true,\"displayId\":7},{\"ok\":false}]}")
        assertTrue(VdKeepAlive.hasActiveScreen(inventory))
    }

    @Test fun allIdleScreensDoNotKeepAlive() {
        val inventory = json("{\"ok\":true,\"screens\":[{\"ok\":false},{\"ok\":false},{\"ok\":false}]}")
        assertFalse(VdKeepAlive.hasActiveScreen(inventory))
    }

    @Test fun missingOrMalformedInventoryIsNotActive() {
        assertFalse(VdKeepAlive.hasActiveScreen(null))
        assertFalse(VdKeepAlive.hasActiveScreen(json("{}")))
        assertFalse(VdKeepAlive.hasActiveScreen(json("{\"screens\":null}")))
    }
}
