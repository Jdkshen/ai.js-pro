package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Only overlapping, compatible preview reads share an acquisition. No idle producer. */
internal object VdStreamReads {
    private data class Key(val display: Int, val region: Rect?, val epoch: String, val after: Long,
                           val compare: Boolean, val timeout: Int)
    private class Flight {
        val ready = CountDownLatch(1)
        var readers = 1
        var result: Bundle? = null
    }
    private val flights = mutableMapOf<Key, Flight>()

    @Suppress("DEPRECATION")
    fun read(id: Int, args: Bundle): Bundle {
        if (Looper.myLooper() === Looper.getMainLooper()) return VdStreamResult.error("VD_FRAME_MAIN_THREAD_WAIT")
        val x = args.getInt("x")
        val y = args.getInt("y")
        val w = args.getInt("width")
        val h = args.getInt("height")
        val timeout = args.getInt("waitMs")
        if (timeout !in 0..5000 || x < 0 || y < 0 || w < 0 || h < 0 ||
            (w == 0 || h == 0) && (x != 0 || y != 0 || w != 0 || h != 0) ||
            w > Int.MAX_VALUE - x || h > Int.MAX_VALUE - y || w.toLong() * h > 4194304)
            return VdStreamResult.error("VD_FRAME_INVALID_REGION")
        val key = Key(id, if (w == 0) null else Rect(x,y,x+w,y+h), args.getString("epoch").orEmpty(),
            args.getLong("after"), args.getBoolean("compare"), timeout)
        val leader: Boolean
        val flight = synchronized(flights) {
            val current = flights[key]
            leader = current == null
            if (current == null) {
                if (flights.size >= 4) return VdStreamResult.error("VD_FRAME_BUSY")
                Flight().also { flights[key] = it }
            } else {
                if (current.readers >= 4) return VdStreamResult.error("VD_FRAME_BUSY")
                current.apply { readers++ }
            }
        }
        val start = SystemClock.elapsedRealtimeNanos()
        try {
            if (leader) {
                try {
                    flight.result = VdHost.streamFrame(id, key.region, timeout, key.epoch, key.after, key.compare)
                } finally {
                    synchronized(flights) { flights.remove(key) }
                    flight.ready.countDown()
                }
            } else if (!flight.ready.await(timeout.toLong(), TimeUnit.MILLISECONDS)) {
                return VdStreamResult.error("VD_FRAME_TIMEOUT")
            }
            val answer = flight.result ?: return VdStreamResult.error("VD_FRAME_UNAVAILABLE")
            val result = if (flight.readers == 1) answer else Bundle(answer)
            // Each remote recipient gets its own parcel, backed by immutable pixels.
            // A local reader can recycle even before a remote follower's reply is parcelled.
            if (!leader) result.putBoolean("merged", true)
            if (flight.readers > 1 && android.os.Binder.getCallingPid() == android.os.Process.myPid()) {
                val pixels = answer.getParcelable<Bitmap>("pixels")
                if (pixels != null) {
                    result.putParcelable("pixels", pixels.copy(Bitmap.Config.ARGB_8888, false))
                }
            }
            result.putLong("hostNs", SystemClock.elapsedRealtimeNanos() - start)
            return result
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return VdStreamResult.error("VD_FRAME_INTERRUPTED")
        } catch (_: Exception) {
            return VdStreamResult.error("VD_FRAME_UNAVAILABLE")
        } catch (_: OutOfMemoryError) {
            return VdStreamResult.error("VD_FRAME_ALLOCATION_FAILED")
        }
    }
}
