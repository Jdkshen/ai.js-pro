package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * L-02 回归：PiP 活跃时排队停屏的等待必须有界；超时不能当成功（stopVerified=false），
 * 也不能取消仍在排队的 FutureTask（它是唯一会执行 stopOnDisplay 的请求）。
 */
class VdHostStopWaitTest {
    @Test fun pendingStopTimesOutWithoutBeingCancelled() {
        val gate = CountDownLatch(1)
        val task = FutureTask {
            gate.await()
            JsonObject().apply { addProperty("ok", true); addProperty("result", "OK") }
        }
        val runner = Thread { task.run() }
        runner.start()
        val from = System.nanoTime()
        val outcome = VdHostStopWait.await(task, 80L)
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from)
        assertTrue(outcome is VdHostStopWait.Outcome.Timeout)
        assertTrue("timeout wait must be bounded, elapsed=$elapsed", elapsed < 2_000L)
        assertFalse("a queued stop must not be cancelled on timeout", task.isCancelled)
        assertFalse(task.isDone)
        // The queued stop can still run later and finish the display teardown.
        gate.countDown()
        val done = task.get(2, TimeUnit.SECONDS)
        runner.join(2_000)
        assertTrue(done["ok"].asBoolean)
    }

    @Test fun completedStopReturnsItsOwnResult() {
        val result = JsonObject().apply { addProperty("ok", true); addProperty("result", "OK") }
        val task = FutureTask { result }
        task.run()
        val outcome = VdHostStopWait.await(task, 1_000L)
        assertTrue(outcome is VdHostStopWait.Outcome.Done)
        assertSame(result, (outcome as VdHostStopWait.Outcome.Done).result)
    }

    @Test fun interruptedWaitRestoresInterruptFlagAndReportsInterrupted() {
        val gate = CountDownLatch(1)
        val task = FutureTask { gate.await(); JsonObject() }
        val seen = AtomicReference<VdHostStopWait.Outcome>()
        val interrupted = AtomicBoolean(false)
        val runner = Thread { task.run() }
        runner.start()
        val waiter = Thread {
            seen.set(VdHostStopWait.await(task, 60_000L))
            interrupted.set(Thread.currentThread().isInterrupted)
        }
        waiter.start()
        Thread.sleep(60)
        waiter.interrupt()
        waiter.join(5_000)
        assertTrue(seen.get() is VdHostStopWait.Outcome.Interrupted)
        assertTrue("interrupt flag must be preserved", interrupted.get())
        gate.countDown()
        task.get(2, TimeUnit.SECONDS)
        runner.join(2_000)
    }

    @Test fun timeoutResultIsExplicitlyUnverified() {
        val result = VdHostStopWait.timeoutResult()
        assertFalse(result["ok"].asBoolean)
        assertEquals("VD_STOP_TIMEOUT", result["code"].asString)
        assertFalse("a timeout must never claim stopVerified", result["stopVerified"].asBoolean)
        assertTrue(result["error"].asString.startsWith("VD_STOP_TIMEOUT："))
        assertEquals(result["error"].asString, result["err"].asString)
        assertEquals(5_000L, VdHostStopWait.TIMEOUT_MILLIS)
    }
}
