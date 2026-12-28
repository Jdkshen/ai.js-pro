package com.jdkshen.aijspro.vd

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 外部 Shizuku UserService 单飞绑定的状态机（L-01）。
 *
 * VdHost 只在持有 bindLock 时调用本类的状态变更方法；本类不接触 Android / Shizuku。
 * 需要解绑时返回 [Attempt]，由调用方在释放 bindLock 之后调用 Shizuku.unbindUserService；
 * [Attempt.unbound] 保证同一次绑定至多认领一次解绑，迟到回调不会重复解绑或误杀成功绑定。
 */
internal class VdExternalBind(private val timeoutMillis: Long = 45_000L) {
    class Attempt {
        val latch = CountDownLatch(1)
        @Volatile var error: String? = null
        @Volatile var connection: Any? = null
        var succeeded = false
        var unbound = false
    }

    enum class Wait { COMPLETED, TIMEOUT, INTERRUPTED }

    /** 仅由绑定线程在 bindLock 内读写。 */
    var pending: Attempt? = null
        private set

    /** 已有等待中的 attempt 就复用（返回 false）；否则登记并返回 true（由调用方发起 bindUserService）。 */
    fun begin(attempt: Attempt): Boolean {
        if (pending != null) return false
        pending = attempt
        return true
    }

    /** 等待 latch。返回后仍需在 bindLock 内调用 [afterWait] 决定最终归属。 */
    fun await(attempt: Attempt): Wait = try {
        if (attempt.latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) Wait.COMPLETED else Wait.TIMEOUT
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        Wait.INTERRUPTED
    }

    /** attachHost 成功且 service 已安装：绑定完成。此后重复/迟到的回调不得再解绑。 */
    fun succeed(attempt: Attempt): Boolean {
        if (pending !== attempt || attempt.succeeded || attempt.unbound) return false
        attempt.succeeded = true
        pending = null
        attempt.latch.countDown()
        return true
    }

    /** 仍处于 pending 的失败出口（attachHost 失败、断开、bindUserService 抛错等）。返回需要锁外解绑的 attempt。 */
    fun fail(attempt: Attempt, error: String): Attempt? {
        if (pending !== attempt) return null
        pending = null
        attempt.error = error
        attempt.latch.countDown()
        return claim(attempt)
    }

    /**
     * 等待返回后的统一收尾：超时/中断且 attempt 仍 pending 就放弃它并认领唯一一次解绑；
     * 若回调恰好抢先成功（超时临界点竞态），则保留成功结果，不误报 VD_SERVICE_NOT_READY、不清掉已建立的绑定。
     * 返回需要解绑的 attempt，调用方必须在锁外解绑。
     */
    fun afterWait(attempt: Attempt, wait: Wait, timeoutError: String): Attempt? {
        when (wait) {
            Wait.COMPLETED -> return null
            Wait.TIMEOUT -> {
                if (pending === attempt) {
                    pending = null
                    attempt.error = timeoutError
                    attempt.latch.countDown()
                    return claim(attempt)
                }
                return claimLate(attempt)
            }
            Wait.INTERRUPTED -> {
                if (pending === attempt) {
                    pending = null
                    if (attempt.error == null) attempt.error = "VD_BIND_INTERRUPTED"
                    attempt.latch.countDown()
                    return claim(attempt)
                }
                return claimLate(attempt)
            }
        }
    }

    /**
     * pending 已被别人清掉之后才到的 onServiceConnected：成功绑定保留；其余情况认领解绑。
     * 已经认领/已经成功的返回 null（不重复解绑、不误杀成功绑定）。
     */
    fun claimLate(attempt: Attempt): Attempt? {
        if (pending === attempt) return null
        return claim(attempt)
    }

    /** 取消仍 pending 的 attempt（切换后端 / Shizuku binder 死亡）。 */
    fun cancel(error: String): Attempt? {
        val attempt = pending ?: return null
        pending = null
        attempt.error = error
        attempt.latch.countDown()
        return claim(attempt)
    }

    private fun claim(attempt: Attempt): Attempt? {
        if (attempt.succeeded || attempt.unbound) return null
        attempt.unbound = true
        return attempt
    }
}
