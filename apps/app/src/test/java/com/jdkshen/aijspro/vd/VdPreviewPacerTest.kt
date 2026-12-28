package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VdPreviewPacerTest {
    @Test fun previewSamplesCountUniqueBuffersAndExpireOnIdleOrDetach() {
        val meter = VdPreviewMeter()
        assertEquals(null, meter.read(0))
        for (i in 0L..30) {
            val time = 100 + i * 1000 / 30
            meter.record(time, i + 1)
            meter.record(time, i + 1)
        }
        assertEquals(30.0, meter.read(1100))
        assertEquals(null, meter.read(2700))
        meter.record(4000, 55)
        assertEquals(null, meter.read(4000))
        meter.record(5000, 56)
        assertEquals(1.0, meter.read(5000))
        meter.reset()
        assertEquals(null, meter.read(5000))
    }

    @Test fun keepsThirtyForSixtyNinetyAndHighRefreshPanels() {
        for (hz in listOf(60, 90, 120, 121, 144)) {
            val pacer = VdPreviewPacer()
            val accepted = (0 until hz * 60).count { pacer.due(it * 1_000_000_000L / hz) }
            assertEquals("panel $hz Hz", 1800, accepted)
        }
    }

    @Test fun finalDirtyFrameIsDueEvenIfGameStopsAndAnIdleGapCannotCauseCatchUp() {
        val pacer = VdPreviewPacer()
        assertTrue(pacer.due(0))
        assertFalse(pacer.due(8_333_333))
        assertFalse(pacer.due(25_000_000))
        assertTrue(pacer.due(33_333_332))
        assertTrue(pacer.due(6_000_000_000L))
        assertFalse(pacer.due(6_008_333_333L))
        pacer.reset()
        assertTrue(pacer.due(6_016_666_666L))
    }

    @Test fun asynchronousFiftyFiveFrameGameIsNotSampledOnlyOnDivisibleVsyncs() {
        val clock = VdPreviewPacer()
        var dirty = false
        var frames = 0
        var nextUpdate = 1L
        for (i in 0 until 120 * 60) {
            val now = i * 1_000_000_000L / 120
            if (now >= nextUpdate) {
                dirty = true
                nextUpdate += 1_000_000_000L / 55
            }
            if (dirty && clock.due(now)) {
                dirty = false
                frames++
            }
        }
        assertEquals(1800, frames)
    }
}
