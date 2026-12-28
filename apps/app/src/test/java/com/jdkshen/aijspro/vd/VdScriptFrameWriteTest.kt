package com.jdkshen.aijspro.vd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * L-03 回归：openScriptFrame 的许可不能永久绑在“读端拿 fd 不读不关”的写线程上。
 * 写入有 deadline；超时关闭 pipe 两端，许可恰好释放一次（不能双释放）；正常读取保持原样。
 */
class VdScriptFrameWriteTest {
    @Test fun normalWriteDeliversEveryByteAndReleasesPermitOnce() {
        val permits = Semaphore(1)
        assertTrue(permits.tryAcquire())
        val permit = VdScriptFrameWrite.Permit(permits)
        val payload = ByteArray(256 * 1024) { (it * 31 + 7).toByte() }
        val sink = PipedOutputStream()
        val source = PipedInputStream(sink, 8192)
        val closeBoth = AtomicInteger()
        val writer = VdScriptFrameWrite.start(
            "test-normal", sink, payload,
            Runnable { closeBoth.incrementAndGet(); runCatching { source.close() }; runCatching { sink.close() } },
            permit, 5_000L)
        val read = source.use { it.readBytes() }
        writer.join(5_000)
        assertFalse("writer must finish", writer.isAlive)
        assertArrayEquals("normal reader must see the complete frame", payload, read)
        assertEquals("permit must be released exactly once", 1, permits.availablePermits())
        assertTrue(permit.isReleased())
        assertEquals("a completed write must not trip the timeout reclaim", 0, closeBoth.get())
    }

    @Test fun blockedReadTimesOutClosesBothEndsAndReleasesPermitExactlyOnce() {
        val permits = Semaphore(1)
        assertTrue(permits.tryAcquire())
        val permit = VdScriptFrameWrite.Permit(permits)
        val sink = PipedOutputStream()
        val source = PipedInputStream(sink, 1024)
        val closeBoth = AtomicInteger()
        val closed = CountDownLatch(1)
        val started = System.nanoTime()
        // Nobody reads: 200 KiB cannot fit in the 1 KiB pipe buffer, so write blocks.
        val writer = VdScriptFrameWrite.start(
            "test-timeout", sink, ByteArray(200 * 1024) { 7 },
            Runnable {
                closeBoth.incrementAndGet()
                runCatching { source.close() }
                runCatching { sink.close() }
                closed.countDown()
            },
            permit, 120L)
        assertTrue("deadline must close both pipe ends", closed.await(3, TimeUnit.SECONDS))
        writer.join(3_000)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertFalse("blocked writer must stop after the deadline", writer.isAlive)
        assertEquals("timed-out lease must release its permit exactly once", 1, permits.availablePermits())
        assertTrue(permit.isReleased())
        assertEquals("both ends are closed through exactly one reclaim", 1, closeBoth.get())
        assertTrue("timeout must be bounded, elapsed=$elapsedMs", elapsedMs < 3_000L)
        // The read end is closed too: a consumer that starts reading late gets a definite error.
        val lateRead = runCatching { source.read() }
        assertTrue("late reader must see closed pipe", lateRead.isFailure || lateRead.getOrNull() == -1)
        assertTrue("the reclaimed permit is usable again", permits.tryAcquire())
    }

    @Test fun threeUnreadPipesExhaustTheGateAndTimeoutsRestoreIt() {
        val permits = Semaphore(3)
        val writers = mutableListOf<Thread>()
        repeat(3) { index ->
            assertTrue(permits.tryAcquire())
            val sink = PipedOutputStream()
            val source = PipedInputStream(sink, 1024)
            val permit = VdScriptFrameWrite.Permit(permits)
            writers.add(VdScriptFrameWrite.start(
                "test-leak-$index", sink, ByteArray(128 * 1024) { index.toByte() },
                Runnable { runCatching { source.close() }; runCatching { sink.close() } },
                permit, 150L))
        }
        assertFalse("3 unread pipes hold every permit (the old VD_FRAME_BUSY state)", permits.tryAcquire())
        val deadline = System.nanoTime() + 5_000_000_000L
        while (permits.availablePermits() < 3 && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals("all three timed-out writers must return their permits", 3, permits.availablePermits())
        for (writer in writers) {
            writer.join(3_000)
            assertFalse("writer must be stopped", writer.isAlive)
        }
        assertTrue("a later script frame can acquire a permit again", permits.tryAcquire())
    }

    @Test fun timeoutThenLateCompletionReleasesPermitOnlyOnce() {
        val permits = Semaphore(1)
        assertTrue(permits.tryAcquire())
        val permit = VdScriptFrameWrite.Permit(permits)
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val reclaimed = CountDownLatch(1)
        val closeBoth = AtomicInteger()
        val stream = object : OutputStream() {
            override fun write(b: Int) = throw UnsupportedOperationException()
            override fun write(b: ByteArray, off: Int, len: Int) {
                writeEntered.countDown()
                releaseWrite.await(3, TimeUnit.SECONDS)
            }
        }
        val writer = VdScriptFrameWrite.start(
            "test-race", stream, ByteArray(16),
            Runnable { closeBoth.incrementAndGet(); reclaimed.countDown() },
            permit, 80L)
        assertTrue(writeEntered.await(2, TimeUnit.SECONDS))
        assertTrue("deadline must reclaim while the write is stuck", reclaimed.await(2, TimeUnit.SECONDS))
        val releasedBy = System.nanoTime() + 2_000_000_000L
        while (!permit.isReleased() && System.nanoTime() < releasedBy) Thread.sleep(5)
        assertTrue("deadline must release the permit", permit.isReleased())
        assertEquals("deadline released the permit", 1, permits.availablePermits())
        // A write that completes after the deadline already fired is still a late path only.
        releaseWrite.countDown()
        writer.join(3_000)
        assertFalse(writer.isAlive)
        assertEquals("late completion must not release the permit a second time", 1, permits.availablePermits())
        assertEquals(1, closeBoth.get())
        assertTrue(permit.isReleased())
    }

    @Test fun writeFailureReleasesPermitOnceAndStillClosesBothEnds() {
        val permits = Semaphore(1)
        assertTrue(permits.tryAcquire())
        val permit = VdScriptFrameWrite.Permit(permits)
        val closeBoth = AtomicInteger()
        val closeCalls = AtomicInteger()
        val stream = object : OutputStream() {
            override fun write(b: Int): Unit = throw IOException("broken pipe")
            override fun close() {
                closeCalls.incrementAndGet()
            }
        }
        val writer = VdScriptFrameWrite.start(
            "test-fail", stream, ByteArray(32),
            Runnable { closeBoth.incrementAndGet() }, permit, 5_000L)
        writer.join(3_000)
        assertFalse(writer.isAlive)
        assertEquals("a failed write must not leak the permit", 1, permits.availablePermits())
        assertEquals("peer must be closed after a failed write", 1, closeBoth.get())
        assertEquals("closeBoth owns the write end after a failed write; do not close it twice", 0, closeCalls.get())
    }

    @Test fun closeFailureAfterSuccessfulWriteStillReleasesThePermitOnce() {
        val permits = Semaphore(1)
        assertTrue(permits.tryAcquire())
        val permit = VdScriptFrameWrite.Permit(permits)
        val closeCalls = AtomicInteger()
        val stream = object : OutputStream() {
            override fun write(b: Int) { }
            override fun close() {
                closeCalls.incrementAndGet()
                throw IllegalStateException("close failed")
            }
        }
        val writer = VdScriptFrameWrite.start(
            "test-close-fail", stream, ByteArray(32),
            Runnable { error("closeBoth must not run after a completed write") }, permit, 5_000L)
        writer.join(3_000)
        assertFalse(writer.isAlive)
        assertEquals("a throwing close() must not leak the permit", 1, permits.availablePermits())
        assertEquals("the stream close is attempted exactly once", 1, closeCalls.get())
    }

    @Test fun permitIsIdempotentUnderRepeatedReleases() {
        val permits = Semaphore(0)
        val permit = VdScriptFrameWrite.Permit(permits)
        permit.releaseOnce()
        permit.releaseOnce()
        permit.releaseOnce()
        assertEquals("only one release regardless of how many paths race", 1, permits.availablePermits())
        assertTrue(permit.isReleased())
    }

}
