package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * L-01 回归：外部 Shizuku 绑定在中断、超时、切换后端、attachHost 失败、迟到回调下都必须
 * 清掉 pending、至多认领一次解绑，且超时临界点不能把已成功的绑定误报成 VD_SERVICE_NOT_READY。
 */
class VdExternalBindTest {
    private val timeoutError = "VD_BIND_TIMEOUT：测试超时"

    private fun started(bind: VdExternalBind): VdExternalBind.Attempt {
        val attempt = VdExternalBind.Attempt()
        assertTrue(bind.begin(attempt))
        return attempt
    }

    @Test fun interruptedWaitClearsPendingAndOwnsSingleUnbind() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        val seen = AtomicReference<VdExternalBind.Wait>()
        val waiter = Thread { seen.set(bind.await(attempt)) }
        waiter.start()
        Thread.sleep(60)
        waiter.interrupt()
        waiter.join(5_000)
        assertEquals(VdExternalBind.Wait.INTERRUPTED, seen.get())

        val claimed = bind.afterWait(attempt, VdExternalBind.Wait.INTERRUPTED, timeoutError)
        assertSame(attempt, claimed)
        assertNull(bind.pending)
        assertEquals("VD_BIND_INTERRUPTED", attempt.error)
        assertEquals(0L, attempt.latch.count)
        // Cleanup is idempotent: nothing may claim a second unbind or revive the attempt.
        assertNull(bind.claimLate(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.TIMEOUT, timeoutError))
        assertNull(bind.cancel("again"))
        assertFalse(bind.succeed(attempt))
    }

    @Test fun timedOutAttemptIsAbandonedAndLateCallbackDoesNotLeak() {
        val bind = VdExternalBind(20L)
        val attempt = started(bind)
        assertEquals(VdExternalBind.Wait.TIMEOUT, bind.await(attempt))
        val claimed = bind.afterWait(attempt, VdExternalBind.Wait.TIMEOUT, timeoutError)
        assertSame(attempt, claimed)
        assertNull(bind.pending)
        assertEquals(timeoutError, attempt.error)
        assertFalse(attempt.succeeded)
        assertEquals(0L, attempt.latch.count)
        // A late onServiceConnected after the timeout must not attach or claim another unbind.
        assertNull(bind.claimLate(attempt))
        assertFalse(bind.succeed(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.COMPLETED, timeoutError))
    }

    @Test fun timeoutRaceKeepsSuccessWhenCallbackFinishedFirst() {
        // Mirrors: await() times out, then onServiceConnected wins bindLock before the waiter's check.
        val bind = VdExternalBind(20L)
        val attempt = started(bind)
        assertEquals(VdExternalBind.Wait.TIMEOUT, bind.await(attempt))
        assertTrue(bind.succeed(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.TIMEOUT, timeoutError))
        assertTrue(attempt.succeeded)
        assertNull(attempt.error)
        assertNull(bind.pending)
        assertNull(bind.claimLate(attempt))
    }

    @Test fun attachHostFailureReleasesWaiterAndUnbindsOnce() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        val failure = "VD_BIND_FAILED：外部服务已退出或无法绑定宿主，请重新启动服务"
        val claimed = bind.fail(attempt, failure)
        assertSame(attempt, claimed)
        assertNull(bind.pending)
        assertEquals(failure, attempt.error)
        assertEquals(0L, attempt.latch.count)
        assertEquals(VdExternalBind.Wait.COMPLETED, bind.await(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.COMPLETED, timeoutError))
        assertNull(bind.claimLate(attempt))
        assertNull(bind.fail(attempt, "again"))
        assertFalse(bind.succeed(attempt))
    }

    @Test fun backendChangeCancelReleasesPendingAndLateCallback() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        val claimed = bind.cancel("VD_BACKEND_CHANGED")
        assertSame(attempt, claimed)
        assertNull(bind.pending)
        assertEquals("VD_BACKEND_CHANGED", attempt.error)
        assertEquals(0L, attempt.latch.count)
        assertNull(bind.cancel("again"))
        assertNull(bind.claimLate(attempt))
        assertFalse(bind.succeed(attempt))
    }

    @Test fun binderDeathCancelAlsoUnbindsPendingAttempt() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        assertSame(attempt, bind.cancel("VD_BIND_FAILED：Shizuku Binder 断开"))
        assertNull(bind.pending)
        assertEquals("VD_BIND_FAILED：Shizuku Binder 断开", attempt.error)
        assertNull(bind.claimLate(attempt))
    }

    @Test fun singleFlightReusesThePendingAttempt() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        assertFalse(bind.begin(VdExternalBind.Attempt()))
        assertSame(attempt, bind.pending)
    }

    @Test fun completedWaitReportsCallbackFailureWithoutAnotherUnbind() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        assertSame(attempt, bind.fail(attempt, "VD_BIND_FAILED：UserService 断开"))
        assertEquals(VdExternalBind.Wait.COMPLETED, bind.await(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.COMPLETED, timeoutError))
        assertEquals("VD_BIND_FAILED：UserService 断开", attempt.error)
    }

    @Test fun interruptAfterSuccessKeepsTheEstablishedBinding() {
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        assertTrue(bind.succeed(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.INTERRUPTED, timeoutError))
        assertTrue(attempt.succeeded)
        assertNull(attempt.error)
        assertNull(bind.claimLate(attempt))
    }

    @Test fun firstWaiterSeesLateSuccessInsteadOfServiceNotReady() {
        // Two callers wait on the same attempt; success is published before either acquires bindLock.
        val bind = VdExternalBind(60_000L)
        val attempt = started(bind)
        assertFalse(bind.begin(VdExternalBind.Attempt()))
        assertTrue(bind.succeed(attempt))
        assertEquals(VdExternalBind.Wait.COMPLETED, bind.await(attempt))
        assertNull(bind.afterWait(attempt, VdExternalBind.Wait.COMPLETED, timeoutError))
        assertTrue(attempt.succeeded)
        assertNull(attempt.error)
    }
}
