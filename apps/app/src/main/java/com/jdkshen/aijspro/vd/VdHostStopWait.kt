package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * L-02：PiP 活跃时 stop() 会把停屏排到主线程/surfaceWorker 上；等待必须有界，否则
 * withDisplayLifecycle（全局生命周期锁）会被无限期占住，所有 vdstart/vdstop 一起卡死。
 *
 * 超时只停止等待，**不取消** FutureTask：它仍是唯一会执行 stopOnDisplay 的请求，
 * 取消会让虚拟屏永远停不掉。超时返回显式的未确认结果（stopVerified=false），
 * 调用方稍后用 vdlist/vdstatus 确认。
 */
internal object VdHostStopWait {
    const val TIMEOUT_MILLIS = 5_000L
    const val INTERRUPTED_ERROR = "VD_STOP_INTERRUPTED"
    const val TIMEOUT_ERROR =
        "VD_STOP_TIMEOUT：画中画关闭后的停屏在 5 秒内未完成，请求仍在后台排队；请稍后用 vdlist/vdstatus 确认是否已停止再重试"

    sealed class Outcome {
        class Done(val result: JsonObject) : Outcome()
        object Timeout : Outcome()
        object Interrupted : Outcome()
    }

    fun await(task: Future<JsonObject>, timeoutMillis: Long = TIMEOUT_MILLIS): Outcome = try {
        Outcome.Done(task.get(timeoutMillis, TimeUnit.MILLISECONDS))
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        Outcome.Interrupted
    } catch (_: TimeoutException) {
        Outcome.Timeout
    }

    fun timeoutResult(): JsonObject =
        VdHost.failure(TIMEOUT_ERROR).apply { addProperty("stopVerified", false) }
}
