package com.jdkshen.aijspro.vd

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import com.google.gson.JsonObject
import com.stardust.app.GlobalAppContext
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * 把 vd 虚拟屏（vd2 的自建服务，跑在 Shizuku UserService / shell uid）绑定进 AI.js Pro。
 *
 * 为什么要 UserService：createVirtualDisplay 需要 CAPTURE_VIDEO_OUTPUT，只有 shell/系统有。
 * AI.js Pro 已有 ShizukuProvider 与 rish 授权，但之前没有 bindUserService 的用法 —— 这里补上。
 *
 * 失败一律返回明确的 code（而不是抛给上层变 internal）：
 *  · VD_SHIZUKU_UNAVAILABLE   Shizuku 没运行 / 没授权
 *  · VD_BIND_TIMEOUT          8 秒内没连上 UserService
 *  · VD_BIND_FAILED           其它绑定异常
 */
object VdHost {
    // 45 秒：Shizuku 首次冷启动 UserService 实测要 25 秒以上（8 秒/25 秒都超时过），45 秒留余量。
    private const val BIND_TIMEOUT_SECONDS = 45L
    // 预热重试：等 Shizuku binder 就绪（App 冷启动时它常还没起来，实测首次 prewarm 直接报「Shizuku 未运行」）
    private const val PREWARM_ATTEMPTS = 8   // ≈20 秒（先 pingBinder，不 ready 直接跳过，不再空转 97s）：实测 Shizuku 就绪可能晚于 27 秒（K40 dev-1593 prewarm 12 次全失败，之后 attach 才 4ms 成功）
    private const val PREWARM_RETRY_MS = 2500L
    @Volatile private var service: IVdVirtualDisplay? = null
    private val bindLock = Any()
    private class PendingBind {
        val latch = CountDownLatch(1)
        var error: String? = null
        lateinit var connection: ServiceConnection
    }
    private var pendingBind: PendingBind? = null

    private val serviceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(GlobalAppContext.get(), VdVirtualDisplayService::class.java.name)
        )// version 必须随服务实现一起 bump：Shizuku 按 version 判断是否复用旧 UserService 进程，
        // 不改版本号时新 APK 的类不会被加载（实测：改了代码但一条日志都没有）。
        // 20 adds source-bound screenshot receipts and structured export.
        .processNameSuffix("vd").debuggable(false).version(20)
    }

    private fun shizukuReady(): String? {
        return try {
            if (!Shizuku.pingBinder()) "VD_SHIZUKU_UNAVAILABLE：Shizuku 未运行"
            else if (!Shizuku.isPreV11() && Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED)
                "VD_SHIZUKU_UNAVAILABLE：AI.js Pro 未获得 Shizuku 授权"
            else null
        } catch (error: Throwable) {
            "VD_SHIZUKU_UNAVAILABLE：" + error.javaClass.simpleName
        }
    }

    /** Single-flight binding: callbacks remain free to run on main while callers wait off main. */
    private fun ensureBound(): String? {
        service?.let { if (it.asBinder().isBinderAlive) return null else service = null }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            return "VD_MAIN_THREAD_WAIT：虚拟屏绑定必须在后台执行"
        shizukuReady()?.let { return it }
        var owner = false
        val attempt = synchronized(bindLock) {
            pendingBind ?: PendingBind().also { pendingBind = it; owner = true }
        }
        if (owner) {
            attempt.connection = object : ServiceConnection {
                private var connectedBinder: IBinder? = null
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    synchronized(bindLock) {
                        if (pendingBind !== attempt) return
                        connectedBinder = binder
                        if (binder != null && binder.isBinderAlive) service = IVdVirtualDisplay.Stub.asInterface(binder)
                        else attempt.error = "VD_BIND_FAILED：UserService 返回无效 Binder"
                        pendingBind = null
                        attempt.latch.countDown()
                    }
                }
                override fun onServiceDisconnected(name: ComponentName?) {
                    synchronized(bindLock) {
                        if (connectedBinder != null && service?.asBinder() === connectedBinder) service = null
                        if (pendingBind === attempt) {
                            attempt.error = "VD_BIND_FAILED：UserService 断开"
                            pendingBind = null
                            attempt.latch.countDown()
                        }
                    }
                }
            }
            try { Shizuku.bindUserService(serviceArgs, attempt.connection) }
            catch (error: Throwable) {
                synchronized(bindLock) {
                    attempt.error = "VD_BIND_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}"
                    if (pendingBind === attempt) pendingBind = null
                    attempt.latch.countDown()
                }
            }
        }
        val completed = try { attempt.latch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        catch (interrupted: InterruptedException) { Thread.currentThread().interrupt(); return "VD_BIND_INTERRUPTED" }
        if (service?.asBinder()?.isBinderAlive == true) return null
        if (!completed) {
            val expired = synchronized(bindLock) {
                if (pendingBind === attempt) { pendingBind = null; true } else false
            }
            if (expired) {
                attempt.error = "VD_BIND_TIMEOUT：${BIND_TIMEOUT_SECONDS} 秒内没连上 UserService"
                attempt.latch.countDown()
                // Remove this callback, but retain the shell process for the next explicit request.
                runCatching { Shizuku.unbindUserService(serviceArgs, attempt.connection, false) }
            }
        }
        return attempt.error ?: "VD_SERVICE_NOT_READY"
    }

    /**
     * 统一入口：**任何情况都返回 JsonObject，绝不抛异常、绝不返回 null**。
     * 接力文档 §4.13：`ensureBound()` 原来在 try 外面，一旦它抛异常就会逃到调用方；
     * 而调用方（`VdPipActivity.onSurfaceTextureAvailable`）抛异常会被 TextureView 内部吞掉，
     * 表现为「日志一条都没有、重试链全断、PiP 不出现」，非常难查。
     */
    private fun failure(message: String): JsonObject = JsonObject().apply {
        addProperty("ok", false); addProperty("error", message); addProperty("err", message)
    }

    private fun stringResult(value: String): JsonObject {
        val failed = value.startsWith("ERR") || value == "no-frame"
        return JsonObject().apply {
            addProperty("ok", !failed); addProperty("result", value)
            if (failed) { addProperty("error", value); addProperty("err", value) }
        }
    }

    private fun invoke(op: String, target: IVdVirtualDisplay, block: (IVdVirtualDisplay) -> String): JsonObject {
        return try {
            stringResult(block(target))
        } catch (error: Throwable) {
            if (!target.asBinder().isBinderAlive && service === target) service = null
            failure("VD_${op}_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}")
        }
    }

    private fun run(op: String, block: (IVdVirtualDisplay) -> String): JsonObject = try {
        val failed = ensureBound()
        if (failed != null) failure(failed)
        else service?.let { invoke(op, it, block) } ?: failure("VD_SERVICE_NOT_READY")
    } catch (error: Throwable) {
        failure("VD_${op}_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}")
    }

    /** Cleanup/input must never start a new shell service or wait for authorization/binding. */
    private fun existing(op: String, block: (IVdVirtualDisplay) -> String): JsonObject =
        service?.takeIf { it.asBinder().isBinderAlive }?.let { invoke(op,it,block) }
            ?: failure("VD_SERVICE_NOT_READY")

    fun start(): JsonObject = run("START") { it.start() }
    /** Explicit stop reconnects to a shell service that may have survived an app-process restart. */
    fun stop(): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_STOP_MAIN_THREAD_WAIT")
        val stop = FutureTask { run("STOP") { it.stop() } }
        if (!VdPipActivity.closeAndQueueDisplayStop(stop)) return failure("VD_STOP_QUEUE_UNAVAILABLE")
        return try {
            stop.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            failure("VD_STOP_INTERRUPTED")
        }
    }
    fun grab(includeFrame: Boolean = false): JsonObject = exportJpeg("", includeFrame)

    private fun exportJpeg(path: String, includeFrame: Boolean): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_FRAME_MAIN_THREAD_WAIT")
        val target = try {
            ensureBound()?.let { return failure(it) }
            service ?: return failure("VD_SERVICE_NOT_READY")
        } catch (error: Exception) {
            return failure("VD_FRAME_EXPORT_FAILED：" + error.javaClass.simpleName)
        }
        val refreshed = VdPipActivity.refreshSnapshot()
        refreshed?.error?.let { return failure(it) }
        val receipt = refreshed?.frame
        return try {
            val exported = target.exportJpeg(path, receipt?.epoch.orEmpty(), receipt?.sequence ?: 0L)
                ?: return failure("VD_FRAME_EXPORT_FAILED")
            val result = stringResult(exported.getString("result") ?: return failure("VD_FRAME_EXPORT_FAILED"))
            if (includeFrame && result.get("ok").asBoolean) {
                val fields = exported.getBundle("frame") ?: return failure("VD_FRAME_METADATA_UNAVAILABLE")
                val frame = JsonObject()
                for (key in fields.keySet()) {
                    when (val value = fields.get(key)) {
                        is String -> frame.addProperty(key, value)
                        is Number -> frame.addProperty(key, value)
                        is Boolean -> frame.addProperty(key, value)
                    }
                }
                result.add("frame", frame)
            }
            result
        } catch (error: Exception) {
            if (!target.asBinder().isBinderAlive && service === target) service = null
            failure("VD_FRAME_EXPORT_FAILED：" + error.javaClass.simpleName)
        }
    }

    /**
     * 预热：后台线程先 bind 一次，把 Shizuku 的 UserService 进程拉起来。
     *
     * 为什么需要：首次冷启动要 Shizuku fork 一个 shell 进程并加载我们 113MB APK 的 dex，
     * 实测 >45 秒（K40 dev-1585：attach done 45003ms 才超时；进程起来后第二次 12ms 就成功）。
     * 预热之后用户再点 pip/vdstart 就是 12ms 级，不会先黑 45 秒。
     * 失败无害（Shizuku 没跑/没授权时直接跳过），不抛异常。
     */
    /** Shizuku binder 断了：清掉缓存的 service（下次 attach 会重新 bind）。 */
    fun onBinderDead() {
        synchronized(bindLock) {
            service = null
            pendingBind?.let { it.error = "VD_BIND_FAILED：Shizuku Binder 断开"; it.latch.countDown() }
            pendingBind = null
        }
        prewarming = false
    }

    /** :script / :tools 进程里 Shizuku 的 binder 根本不投递（pingBinder 恒 false，§4.17.3），先判再绑。 */
    private fun isShizukuPingable(): Boolean = try {
        rikka.shizuku.Shizuku.pingBinder()
    } catch (error: Throwable) {
        false
    }

    fun prewarm() {
        if (service != null) return
        // §4.17.3：:script/:tools 进程里 Shizuku 的 binder 根本不投递（pingBinder 恒 false），
        // 硬等只是空转 97 秒。这里先判一次，不 ready 直接跳过。
        if (!isShizukuPingable()) {
            android.util.Log.i("VdHost", "prewarm skip: Shizuku binder not ready in this process")
            return
        }
        synchronized(bindLock) { if (prewarming) return; prewarming=true }
        val started = System.currentTimeMillis()
        Thread({
            try {
                // App 刚起来时 Shizuku 的 binder 往往还没就绪（实测 prewarm 0ms 就报「Shizuku 未运行」，
                // 预热白做、用户点 pip 仍要等 45 秒）⇒ 带重试等 binder 回来。
                var attempts = PREWARM_ATTEMPTS
                while (attempts > 0 && service == null) {
                    if (!isShizukuPingable()) {
                        android.util.Log.i("VdHost", "prewarm pause: binder lost")
                        return@Thread
                    }
                    val failed = try { ensureBound() } catch (error: Throwable) { "EX:" + error }
                    if (failed == null && service != null) {
                        android.util.Log.i("VdHost", "prewarm done in " + (System.currentTimeMillis() - started) + "ms bound=true")
                        return@Thread
                    }
                    if (failed?.startsWith("VD_BIND_TIMEOUT") == true || failed?.contains("未获得") == true) return@Thread
                    attempts--
                    android.util.Log.i("VdHost", "prewarm attempt failed in " + (System.currentTimeMillis() - started) +
                        "ms: " + failed + " (left=" + attempts + ")")
                    if (attempts <= 0) break
                    try { Thread.sleep(PREWARM_RETRY_MS) } catch (ignored: InterruptedException) { return@Thread }
                }
                android.util.Log.w("VdHost", "prewarm gave up after " + (System.currentTimeMillis() - started) + "ms")
            } finally {
                prewarming = false
            }
        }, "vd-prewarm").apply { isDaemon = true }.start()
    }

    @Volatile private var prewarming = false

    /** Binder 直连的状态（不依赖 HTTP 端口）。 */
    fun statusBinder(): JsonObject = run("STATUS") { it.status() }

    /** Save the selected frame, retaining the legacy result string and optional frame metadata. */
    fun saveJpeg(path: String, includeFrame: Boolean = false): JsonObject = exportJpeg(path, includeFrame)
    fun tap(x: Int, y: Int): JsonObject = run("TAP") { it.tap(x, y) }
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): JsonObject =
        run("SWIPE") { it.swipe(x1, y1, x2, y2, ms) }
    fun key(k: String): JsonObject = run("KEY") { it.key(k) }

    /* ---- 路线 A：画中画直通 ---- */

    /** 把 Activity 的 Surface 交给服务建屏（零拷贝），返回 {ok,result:"OK <displayId>"}。 */
    fun attachSurface(surface: android.view.Surface, w: Int, h: Int, dpi: Int): JsonObject =
        run("ATTACH") { it.attachSurface(surface, w, h, dpi) }

    fun detachSurface(): JsonObject = existing("DETACH") { it.detachSurface() }

    /* ---- 实时三段式触摸（§4.39）---- */

    fun touchBegin(displayId: Int, x: Int, y: Int, downTime: Long): JsonObject =
        existing("TOUCH_BEGIN") { it.touchBegin(displayId, x, y, downTime) }

    fun touchMove(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_MOVE") { it.touchMove(displayId, x, y, eventTime) }

    fun touchEnd(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_END") { it.touchEnd(displayId, x, y, eventTime) }

    fun touchCancel(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_CANCEL") { it.touchCancel(displayId,x,y,eventTime) }

    fun attachOwnedSurface(surface:android.view.Surface,w:Int,h:Int,dpi:Int,owner:String):JsonObject =
        run("ATTACH") { it.attachOwnedSurface(surface,w,h,dpi,owner) }
    fun detachOwnedSurface(owner:String):JsonObject = existing("DETACH") { it.detachOwnedSurface(owner) }
    fun touchOwned(owner:String,action:Int,display:Int,x:Int,y:Int,time:Long):JsonObject =
        existing("TOUCH") { it.touchOwned(owner,action,display,x,y,time) }
    internal data class PublishedFrame(val epoch: String, val sequence: Long)

    internal fun pushOwnedJpegFrame(owner: String, jpeg: ByteArray, observedUptimeMs: Long): PublishedFrame? {
        val target = service?.takeIf { it.asBinder().isBinderAlive } ?: return null
        return runCatching {
            val receipt = target.pushOwnedJpegFrame(owner, jpeg, observedUptimeMs) ?: return null
            val epoch = receipt.getString("epoch") ?: return null
            val sequence = receipt.getLong("sequence")
            if (sequence > 0) PublishedFrame(epoch, sequence) else null
        }.getOrNull()
    }

    /** Legacy callers retain their API; Activity preview uses owner-scoped operations above. */
    fun pushJpeg(jpeg: ByteArray): Boolean {
        val target = service?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching { target.pushJpeg(jpeg); true }.getOrDefault(false)
    }
}
