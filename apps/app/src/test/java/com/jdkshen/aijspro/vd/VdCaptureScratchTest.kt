package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class VdCaptureScratchTest {
    private val discarded = mutableListOf<Any>()
    private val timers = mutableListOf<Runnable>()
    private val cancelled = mutableListOf<Runnable>()
    private val slot = VdCaptureScratch<Any> { discarded.add(it) }

    private fun release(value: Any) {
        slot.offer(value) { task ->
            timers.add(task)
            return@offer { cancelled.add(task) }
        }
    }

    @Test fun jpegAndRawNeverAcquireTheSameDestinationConcurrently() {
        val first = Any()
        release(first)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val readers = List(2) {
            FutureTask<Any?> {
                ready.countDown()
                check(start.await(5, TimeUnit.SECONDS))
                slot.take()
            }.also { Thread(it).start() }
        }
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
        } finally {
            start.countDown()
        }
        val acquired = readers.map { it.get(5, TimeUnit.SECONDS) }
        assertSame(first, acquired.filterNotNull().single())
        assertEquals(1, acquired.count { it == null })
        assertEquals(timers, cancelled)
        assertTrue(discarded.isEmpty())
        val concurrent = Any()
        release(concurrent)
        release(first)
        assertEquals(listOf(first), discarded)
        assertSame(concurrent, slot.take())
    }

    @Test fun dequeuedExpiryCannotRecycleInFlightOrReissuedBitmap() {
        val value = Any()
        release(value)
        val old = timers.single()
        assertSame(value, slot.take())
        old.run()
        assertTrue(discarded.isEmpty())
        release(value)
        old.run()
        assertTrue(discarded.isEmpty())
        timers.last().run()
        assertNull(slot.take())
        assertEquals(listOf(value), discarded)
        slot.close()
        assertEquals(listOf(value), discarded)
    }

    @Test fun closeRecyclesOnlyIdleUntilTheGpuFinishes() {
        val held = Any()
        val idle = Any()
        release(held)
        assertSame(held, slot.take())
        release(idle)
        slot.close()
        slot.close()
        timers.forEach { it.run() }
        assertEquals(listOf(idle), discarded)
        assertEquals(timers, cancelled)
        release(held)
        assertEquals(listOf(idle, held), discarded)
        assertNull(slot.take())
        assertEquals(2, timers.size)
    }

    @Test fun pauseAndStoppedHandlerDoNotRetainBitmaps() {
        val beforePause = Any()
        val unscheduled = Any()
        val resumed = Any()
        release(beforePause)
        slot.clear()
        slot.offer(unscheduled) { null }
        assertNull(slot.take())
        release(resumed)
        timers.first().run()
        assertEquals(listOf(beforePause, unscheduled), discarded)
        assertSame(resumed, slot.take())
    }
}
