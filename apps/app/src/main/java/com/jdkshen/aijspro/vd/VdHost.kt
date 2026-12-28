package com.jdkshen.aijspro.vd

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import com.google.gson.JsonObject
import com.jdkshen.aijspro.mcp.McpVdTool
import com.stardust.app.GlobalAppContext
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker
import rikka.shizuku.Shizuku
import java.util.concurrent.FutureTask

/**
 * 三屏共用用户选择的服务。内置 ADB 复用本机配对后的 broker，外部 Shizuku 独立绑定。
 * 两条路径使用相同的虚拟屏接口，未激活时不自动换用其他后端。
 *
 * 失败一律返回明确的 code（而不是抛给上层变 internal）：
 *  · VD_SHIZUKU_UNAVAILABLE   Shizuku 没运行 / 没授权
 *  · VD_INTERNAL_ADB_UNAVAILABLE   内置 ADB 未激活
 *  · VD_BIND_TIMEOUT          绑定超时
 *  · VD_BIND_FAILED           其它绑定异常
 */
object VdHost {
    // 45 秒：Shizuku 首次冷启动 UserService 实测要 25 秒以上（8 秒/25 秒都超时过），45 秒留余量。
    private const val BIND_TIMEOUT_SECONDS = 45L
    @Volatile private var service: IVdVirtualDisplay? = null
    @Volatile private var internalBound = false
    private val bindLock = Any()
    private val internalConnect = Any()
    // L-01：外部 Shizuku 单飞绑定状态机；它的所有状态变更都必须在 bindLock 内（见 bindExternal）。
    private val externalBind = VdExternalBind(BIND_TIMEOUT_SECONDS * 1000L)
    private fun backendName() = if (if (service != null) internalBound
        else InternalAdbBroker.isSelected(GlobalAppContext.get())) "internal-adb" else "shizuku"

    // Never use a process-wide "selected screen". Nested MCP calls inherit only the
    // synchronous request scope. UI workers and script providers always pass a live id.
    private val scope = ThreadLocal<Int>()
    private val routes = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private data class Channel(val root: IVdVirtualDisplay, val target: IVdVirtualDisplay)
    private val channels = java.util.concurrent.ConcurrentHashMap<Int, Channel>()
    fun currentSlot(): Int = scope.get() ?: 1

    private fun endpoint(root: IVdVirtualDisplay, slot: Int): IVdVirtualDisplay {
        require(slot in 1..IVdVirtualDisplay.MAX_SCREENS) { "VD_INVALID_SLOT" }
        if (slot == 1) return root
        // Drag/move events can arrive every frame. Do not ask the first display to
        // look up another Binder on each event. Never reuse a previous service's channel.
        channels[slot]?.takeIf { it.root === root }?.let { return it.target }
        val target = checkNotNull(IVdVirtualDisplay.Stub.asInterface(root.screen(slot))) {
            "VD_SERVICE_NOT_READY"
        }
        channels[slot] = Channel(root, target)
        return target
    }

    private fun record(slot: Int, status: JsonObject) {
        val id = status["displayId"]?.asInt ?: return
        routes.forEach { (key, value) -> if (value == slot && key != id) routes.remove(key, slot) }
        if (id > 0 && status["ok"]?.asBoolean == true) routes[id] = slot
    }

    private fun liveSlot(id: Int): Int? {
        if (id <= 0) return null
        val root = service ?: return null
        // The cache is only a routing hint. The service checks the expected displayId
        // on every input/frame call, even after a concurrent stop or screen replacement.
        routes[id]?.let { return it }
        for (slot in 1..IVdVirtualDisplay.MAX_SCREENS) {
            val status = try {
                parseStatus(endpoint(root, slot).status(), slot)
            } catch (e: Exception) {
                // L-04: destroyed 的 root 在 screen(slot) 上抛 VD_SERVICE_DESTROYED；清掉旧绑定，
                // 让调用方按“屏已不存在”（VD_DISPLAY_CHANGED）处理，而不是 VD_STATUS_FAILED。
                if (destroyedError(e)) { evictBinding(root); return null }
                throw e
            }
            if (status["displayId"]?.asInt == id && status["ok"]?.asBoolean == true) return slot
        }
        return null
    }

    private fun endpointFor(id: Int): IVdVirtualDisplay? {
        val root = service?.takeIf { it.asBinder().isBinderAlive } ?: return null
        return endpoint(root, liveSlot(id) ?: return null)
    }

    fun withTarget(slot: Int?, displayId: Int?, action: () -> JsonObject): JsonObject {
        if (slot != null && slot !in 1..IVdVirtualDisplay.MAX_SCREENS) return failure("VD_INVALID_SLOT")
        if (displayId != null && displayId <= 0) return failure("VD_INVALID_DISPLAY")
        val previous = scope.get()
        val resolved = if (displayId != null) {
            val live = statusForDisplay(displayId)
            if (live["ok"]?.asBoolean != true) return live
            val matched = live["slot"].asInt
            if (slot != null && matched != slot) return failure("VD_DISPLAY_CHANGED")
            matched
        } else slot ?: previous ?: 1
        scope.set(resolved)
        return try { action() } finally {
            if (previous == null) scope.remove() else scope.set(previous)
        }
    }

    fun statusForDisplay(id: Int): JsonObject {
        if (id <= 0) return failure("VD_INVALID_DISPLAY")
        return try {
            dropDeadBinding()
            val slot = liveSlot(id) ?: return failure("VD_DISPLAY_CHANGED")
            val result = statusAt(slot)
            if (result["ok"]?.asBoolean == true && result["displayId"]?.asInt == id) result
            else if (result.has("error")) result else failure("VD_DISPLAY_CHANGED")
        } catch (e: Exception) { failure("VD_STATUS_FAILED：" + e.javaClass.simpleName) }
    }

    @Suppress("DEPRECATION")
    private fun phoneSize(): VdSize {
        val displays = GlobalAppContext.get().getSystemService(android.hardware.display.DisplayManager::class.java)
        val screen = checkNotNull(displays?.getDisplay(android.view.Display.DEFAULT_DISPLAY))
        val metrics = android.util.DisplayMetrics()
        screen.getRealMetrics(metrics)
        return VdSize.resolve(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, -1, -1, -1)
    }

    fun phoneGeometry(): JsonObject = JsonObject().apply {
        val size = runCatching { phoneSize() }.getOrNull() ?: return@apply
        addProperty("width", size.width)
        addProperty("height", size.height)
        addProperty("dpi", size.dpi)
    }

    fun listScreens(): JsonObject {
        val backend = backendName()
        val items = com.google.gson.JsonArray()
        val active = mutableMapOf<Int, Int>()
        var failure: String? = null
        for (slot in 1..IVdVirtualDisplay.MAX_SCREENS) {
            val status = statusAt(slot, backend)
            if (status.has("error")) {
                // L-04: one unreadable slot must not discard the whole inventory. Keep a
                // row per slot (identity + reason) and mark the system check unverified so
                // no caller acts on a partial snapshot.
                val reason = status["error"].asString
                if (failure == null) failure = reason
                items.add(idleStatus(slot, backend).apply {
                    addProperty("active", false)
                    addProperty("degraded", true)
                    addProperty("error", reason)
                    addProperty("err", reason)
                    status.get("code")?.let { add("code", it) }
                })
                continue
            }
            if (status["ok"].asBoolean) active[slot] = status["displayId"].asInt
            status.remove("result")
            status.addProperty("active", status["ok"].asBoolean)
            items.add(status)
        }
        val check = if (failure == null) VdSystemDisplays.read(active).json()
            else VdSystemDisplays.Check(emptyList(), "VD_STATUS_UNAVAILABLE：无法确认当前服务状态").json()
        val failureText = failure
        return JsonObject().apply {
            addProperty("ok", failureText == null)
            if (failureText != null) {
                addProperty("error", failureText)
                addProperty("err", failureText)
                addProperty("code", failureText.substringBefore('：').substringBefore(' '))
            }
            addProperty("backend", backend)
            addProperty("refreshRateSupported", android.os.Build.VERSION.SDK_INT >= 34)
            add("screens", items)
            add("systemCheck", check)
            add("phone", phoneGeometry())
        }
    }

    /** Active virtual display -> main-process foreground keepalive (also holds the internal ADB link). */
    fun hasActiveScreens(): Boolean = try {
        VdKeepAlive.hasActiveScreen(listScreens())
    } catch (_: Exception) { false }

    fun refreshKeepAlive() {
        VdKeepAliveBridge.sync(GlobalAppContext.get(), hasActiveScreens())
    }

    /** Existing display IDs (0 = phone, plus live virtual/external displays) for stale-task checks. */
    fun liveDisplayIds(): Set<Int>? = try {
        GlobalAppContext.get().getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplays()?.map { it.displayId }?.toSet()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }

    private val hostToken by lazy { android.os.Binder() }

    private val serviceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(GlobalAppContext.get(), VdVirtualDisplayService::class.java.name)
        )// version 必须随服务实现一起 bump：Shizuku 按 version 判断是否复用旧 UserService 进程，
        // 不改版本号时新 APK 的类不会被加载（实测：改了代码但一条日志都没有）。
        // v39 requires previewEpoch (transaction 38) for independent frame transfers.
        .processNameSuffix("vd").debuggable(false).version(39)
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

    private fun clearBindingLocked() {
        service = null
        routes.clear()
        channels.clear()
    }

    /** L-04: 空闲退休先置 destroyed=true 再退出进程；这期间 Binder 仍活着，回执/异常里会带这个标记。 */
    private fun destroyedReply(reply: JsonObject): Boolean {
        for (key in listOf("error", "result")) {
            val text = reply.get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            if (text.contains("VD_SERVICE_DESTROYED")) return true
        }
        return false
    }

    private fun destroyedError(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { it.message?.contains("VD_SERVICE_DESTROYED") == true }

    /** 只清掉仍然指向失败 root 的缓存绑定；期间别人重绑成功的新绑定不能被误清。 */
    private fun evictBinding(root: IVdVirtualDisplay) {
        synchronized(bindLock) {
            if (service?.asBinder() === root.asBinder()) clearBindingLocked()
        }
    }

    /**
     * L-04: destroyed 的服务绑定只重试一次：清掉产生该回执的旧绑定后重新走 [attempt]。
     * 不循环重试；root 为空或回执不是 destroyed 时原样返回，不改绑定。
     */
    internal fun retryDestroyedOnce(
        root: IVdVirtualDisplay?,
        reply: JsonObject,
        attempt: () -> Pair<JsonObject, IVdVirtualDisplay?>,
    ): Pair<JsonObject, IVdVirtualDisplay?> {
        if (root == null || !destroyedReply(reply)) return reply to root
        evictBinding(root)
        return attempt()
    }

    // Switching away from the internal provider also stops its process. Serialize this
    // with starts, including triples, so no slot is ever orphaned by a settings change.
    @JvmStatic fun withBackendChange(nextInternal: Boolean, change: Runnable) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台切换虚拟屏服务" }
        McpVdTool.withDisplayLifecycle {
            dropDeadBinding()
            val root = service
            if (nextInternal != internalBound && root != null && root.asBinder().isBinderAlive) {
                for (slot in 1..IVdVirtualDisplay.MAX_SCREENS) {
                    val live = org.json.JSONObject(endpoint(root, slot).status())
                    check(live.getInt("displayId") == -1 && !live.getBoolean("ok")) {
                        "虚拟屏 $slot 正在使用，请先保存并停止虚拟屏，再切换或停止服务"
                    }
                }
            }
            var unbind: VdExternalBind.Attempt? = null
            try {
                synchronized(bindLock) {
                    // 切到内置 ADB 时，外部 Shizuku 的挂起绑定必须一起放弃并解绑（L-01）。
                    if (nextInternal) unbind = externalBind.cancel("VD_BACKEND_CHANGED")
                    if (nextInternal != internalBound) clearBindingLocked()
                    change.run()
                }
            } finally {
                unbind?.let { unbindExternal(it) }
            }
        }
    }

    private fun connectInternal(): String? = synchronized(internalConnect) {
        val context = GlobalAppContext.get()
        try {
            if (!InternalAdbBroker.isSelected(context)) return@synchronized "VD_BACKEND_CHANGED"
            val broker = InternalAdbBroker.connect(context, 30_000)
            val binder = broker.virtualDisplay() ?: return@synchronized "VD_BIND_FAILED：请重新启动内置 ADB"
            synchronized(bindLock) {
                if (!InternalAdbBroker.isSelected(context)) return "VD_BACKEND_CHANGED"
                if (service?.asBinder() === binder && internalBound) return null
                binder.linkToDeath({
                    synchronized(bindLock) {
                        if (service?.asBinder() === binder) clearBindingLocked()
                    }
                }, 0)
                clearBindingLocked()
                internalBound = true
                service = IVdVirtualDisplay.Stub.asInterface(binder)
            }
            null
        } catch (e: Exception) {
            "VD_INTERNAL_ADB_UNAVAILABLE：" + (e.message?.take(180) ?: "请在内置 ADB 组件中配对并启动")
        }
    }

    internal fun prepareStart(): String? = ensureBound()

    private fun ensureBound(): String? {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            return "VD_MAIN_THREAD_WAIT：虚拟屏绑定必须在后台执行"
        val internal = try { InternalAdbBroker.isSelected(GlobalAppContext.get()) }
            catch (_: Exception) { return "VD_BACKEND_UNAVAILABLE：无法读取虚拟屏服务设置" }
        synchronized(bindLock) {
            val current = service
            if (current != null && current.asBinder().isBinderAlive) {
                if (internalBound == internal) return null
                return "VD_BACKEND_CHANGED：请先停止原虚拟屏再切换服务"
            }
            if (current != null) clearBindingLocked()
        }
        if (internal) return connectInternal()
        return bindExternal()
    }

    /** Single-flight binding: callbacks remain free to run on main while callers wait off main. */
    private fun bindExternal(): String? {
        shizukuReady()?.let { return it }
        var owner = false
        val attempt = synchronized(bindLock) {
            if (InternalAdbBroker.isSelected(GlobalAppContext.get())) return "VD_BACKEND_CHANGED"
            if (service?.asBinder()?.isBinderAlive == true && !internalBound) return null
            externalBind.pending ?: VdExternalBind.Attempt().also {
                it.connection = externalConnection(it)
                owner = externalBind.begin(it)
            }
        }
        if (owner) {
            // L-01：取消（后端切换 / onBinderDead）可能发生在 bindUserService 调用前；此时不再登记连接。
            val stillWanted = synchronized(bindLock) { externalBind.pending === attempt }
            if (stillWanted) {
                var bindFailed = false
                try { Shizuku.bindUserService(serviceArgs, attempt.connection as ServiceConnection) }
                catch (error: Throwable) {
                    bindFailed = true
                    val unbind = synchronized(bindLock) {
                        externalBind.fail(attempt, "VD_BIND_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}")
                    }
                    unbind?.let { unbindExternal(it) }
                }
                // 取消若正好撞上 bindUserService，取消时的 unbind 可能早于连接登记；返回后再解绑一次
                // （Shizuku.unbindUserService(remove=false) 只是把回调从连接集合移除，重复调用安全）。
                val cancelledDuringBind = synchronized(bindLock) {
                    !bindFailed && externalBind.pending !== attempt && !attempt.succeeded
                }
                if (cancelledDuringBind) unbindExternal(attempt)
            }
        }
        val waited = externalBind.await(attempt)
        var unbind: VdExternalBind.Attempt? = null
        val failed: String? = synchronized(bindLock) {
            unbind = externalBind.afterWait(
                attempt, waited,
                "VD_BIND_TIMEOUT：${BIND_TIMEOUT_SECONDS} 秒内没连上 UserService"
            )
            val root = service
            if (attempt.succeeded && root != null && root.asBinder().isBinderAlive && !internalBound) null
            else attempt.error ?: "VD_SERVICE_NOT_READY"
        }
        unbind?.let { unbindExternal(it) }
        if (failed == null) return null
        // 超时临界点：回调在 await 返回后才成功时 attempt.succeeded 已为 true，上面直接返回 null。
        // 另一个等待者也可能已绑定成功；以实际可用状态为准。
        if (service?.asBinder()?.isBinderAlive == true && !internalBound) return null
        return failed
    }

    /** 外部 Shizuku 的 ServiceConnection。所有 pending 状态变更都在 bindLock 内，解绑在锁外。 */
    private fun externalConnection(attempt: VdExternalBind.Attempt): ServiceConnection =
        object : ServiceConnection {
            private var connectedBinder: IBinder? = null

            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                var unbind: VdExternalBind.Attempt? = null
                synchronized(bindLock) {
                    if (externalBind.pending !== attempt) {
                        // 超时 / 后端切换 / Binder 死亡之后才迟到的连接：不能接管，认领一次解绑（L-01）。
                        unbind = externalBind.claimLate(attempt)
                    } else {
                        connectedBinder = binder
                        if (binder != null && binder.isBinderAlive) {
                            clearBindingLocked()
                            internalBound = false
                            try {
                                val root = IVdVirtualDisplay.Stub.asInterface(binder)
                                check(root.attachHost(hostToken))
                                binder.linkToDeath({
                                    synchronized(bindLock) {
                                        if (service?.asBinder() === binder) clearBindingLocked()
                                    }
                                }, 0)
                                service = root
                                externalBind.succeed(attempt)
                            } catch (_: Exception) {
                                clearBindingLocked()
                                unbind = externalBind.fail(
                                    attempt, "VD_BIND_FAILED：外部服务已退出或无法绑定宿主，请重新启动服务"
                                )
                            }
                        } else {
                            unbind = externalBind.fail(attempt, "VD_BIND_FAILED：UserService 返回无效 Binder")
                        }
                    }
                }
                unbind?.let { unbindExternal(it) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                var unbind: VdExternalBind.Attempt? = null
                synchronized(bindLock) {
                    if (connectedBinder != null && service?.asBinder() === connectedBinder) clearBindingLocked()
                    if (externalBind.pending === attempt) {
                        unbind = externalBind.fail(attempt, "VD_BIND_FAILED：UserService 断开")
                    }
                }
                unbind?.let { unbindExternal(it) }
            }
        }

    /** Shizuku.unbindUserService(remove=false) 只从连接集合移除回调；必须在 bindLock 外调用。 */
    private fun unbindExternal(attempt: VdExternalBind.Attempt) {
        val connection = attempt.connection as? ServiceConnection ?: return
        runCatching { Shizuku.unbindUserService(serviceArgs, connection, false) }
    }

    /**
     * 统一入口：**任何情况都返回 JsonObject，绝不抛异常、绝不返回 null**。
     * 接力文档 §4.13：`ensureBound()` 原来在 try 外面，一旦它抛异常就会逃到调用方；
     * 而调用方（`VdPipActivity.onSurfaceTextureAvailable`）抛异常会被 TextureView 内部吞掉，
     * 表现为「日志一条都没有、重试链全断、PiP 不出现」，非常难查。
     */
    internal fun failure(message: String): JsonObject = JsonObject().apply {
        addProperty("ok", false); addProperty("error", message); addProperty("err", message)
        addProperty("code", message.substringBefore('：').substringBefore(' '))
    }

    private fun stringResult(value: String): JsonObject {
        val failed = value.startsWith("ERR") || value == "no-frame"
        return JsonObject().apply {
            addProperty("ok", !failed); addProperty("result", value)
            if (failed) {
                addProperty("error", value); addProperty("err", value)
                if (value.startsWith("ERR VD_PACKAGE_UID_MISMATCH")) addProperty("code", "VD_PACKAGE_UID_MISMATCH")
                if (value == "ERR VD_HOME_NOT_CONFIRMED") addProperty("code", "VD_HOME_NOT_CONFIRMED")
            }
        }
    }

    /** internal（供 JVM 回归测试直接验证 Binder 死亡后的清理），对外行为不变。 */
    internal fun invoke(op: String, target: IVdVirtualDisplay, block: (IVdVirtualDisplay) -> String): JsonObject {
        return try {
            stringResult(block(target))
        } catch (error: Throwable) {
            // L-06：target 可能是 slot 2/3 的 child；用 Binder 身份判断，不能和 root 的 service 做对象引用比较。
            synchronized(bindLock) { dropDeadTargetLocked(target) }
            failure("VD_${op}_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}")
        }
    }

    private fun run(op: String, block: (IVdVirtualDisplay) -> String): JsonObject = runFresh(op, block).first

    /** 与 [run] 相同，但把本次尝试的 root 一并返回：L-04 的 destroyed 重试要精确清掉旧绑定。 */
    private fun runFresh(op: String, block: (IVdVirtualDisplay) -> String): Pair<JsonObject, IVdVirtualDisplay?> {
        var root: IVdVirtualDisplay? = null
        val reply = try {
            val failed = if (op == "START" || op == "ATTACH") ensureBound() else {
                dropDeadBinding()
                null
            }
            if (failed != null) failure(failed)
            else {
                val current = service
                if (current == null) failure("VD_SERVICE_NOT_READY")
                else {
                    root = current
                    invoke(op, endpoint(current, currentSlot()), block)
                }
            }
        } catch (error: Throwable) {
            dropDeadBinding()
            if (root != null && destroyedError(error)) evictBinding(root)
            failure("VD_${op}_FAILED：${error.javaClass.simpleName}: ${error.message ?: ""}")
        }
        return reply to root
    }

    /** Cleanup/input must never start a new shell service or wait for authorization/binding. */
    private fun existing(op: String, id: Int? = null, block: (IVdVirtualDisplay) -> String): JsonObject {
        return try {
            val root = service?.takeIf { it.asBinder().isBinderAlive } ?: return failure("VD_SERVICE_NOT_READY")
            val target = if (id == null) endpoint(root, currentSlot())
                else endpointFor(id) ?: return failure("VD_DISPLAY_CHANGED")
            invoke(op, target, block)
        } catch (e: Exception) {
            dropDeadBinding()
            failure("VD_${op}_FAILED：" + e.javaClass.simpleName)
        }
    }

    fun start(): JsonObject = startSized(0, 0, 0, false)

    /** Omitted dimensions reuse the running display. Sample the main panel only for a new one. */
    fun startSized(w: Int, h: Int, dpi: Int, force: Boolean): JsonObject =
        McpVdTool.withDisplayLifecycle { startLocked(w, h, dpi, force, 0) }

    internal fun startGameScreen(w: Int, h: Int, dpi: Int): JsonObject {
        if (android.os.Build.VERSION.SDK_INT < 34)
            return failure("VD_REFRESH_RATE_UNSUPPORTED：游戏节能刷新率需要 Android 14 或更高版本")
        return McpVdTool.withDisplayLifecycle { startLocked(w, h, dpi, false, IVdVirtualDisplay.GAME_REFRESH_RATE) }
    }

    private fun startLocked(w: Int, h: Int, dpi: Int, force: Boolean, refreshRate: Int): JsonObject {
        fun create() = runFresh("START") { target ->
            val phone = if ((w == 0 || h == 0 || dpi == 0) && org.json.JSONObject(target.status()).getInt("displayId") == -1)
                phoneSize() else null
            val width = if (w == 0 && phone != null) phone.width else w
            val height = if (h == 0 && phone != null) phone.height else h
            val density = if (dpi == 0 && phone != null) phone.dpi else dpi
            if (refreshRate != 0) target.startWithRefreshRate(width, height, density, refreshRate)
            else target.startSized(width, height, density, force)
        }
        // L-04：idle retire 后 destroyed=true 但 Binder 还活着，第一次 vdstart 会拿到
        // ERR VD_SERVICE_DESTROYED。清掉该旧绑定并重连重试一次（不循环）。
        var attempt = create()
        attempt = retryDestroyedOnce(attempt.second, attempt.first) { create() }
        var started = attempt.first
        if (destroyedReply(started)) {
            started = failure("VD_SERVICE_DESTROYED：虚拟屏服务已退出，请重新启动")
        } else if (started["error"]?.asString == "ERR VD_SERVICE_RETIRED") {
            started = failure("VD_SERVICE_RETIRED：服务刚进入待命，请重新启动虚拟屏")
        }
        if (!started.get("ok").asBoolean) {
            if (started.get("error")?.asString == "ERR VD_EXISTS_REFRESH_RATE_MISMATCH") {
                return failure("VD_EXISTS_REFRESH_RATE_MISMATCH：该屏已运行，切换刷新率需手动停止后重新创建").apply {
                    add("current", statusBinder())
                }
            }
            if (started.get("error")?.asString?.startsWith("ERR VD_EXISTS_SIZE_MISMATCH") == true) {
                started.addProperty("code", "VD_EXISTS_SIZE_MISMATCH")
                val current = statusBinder()
                if (current.get("ok").asBoolean) started.add("current", current)
            }
            return started
        }
        val raw = started.get("result").asString
        val id = raw.removePrefix("OK ").substringBefore(' ').toIntOrNull()
            ?: return failure("VD_START_INVALID_RESPONSE")
        val state = statusBinder()
        if (!state.get("ok").asBoolean || id <= 0 || state.get("displayId")?.asInt != id) {
            return failure("VD_DISPLAY_CHANGED")
        }
        state.addProperty("result", "OK $id")
        state.addProperty("resized", raw.endsWith(" resized=true"))
        return state
    }
    private fun confirmStop(slot: Int, id: Int, outcome: JsonObject): JsonObject {
        if (outcome["ok"]?.asBoolean != true) return outcome.apply {
            addProperty("stopVerified", false)
            add("systemCheck", listScreens()["systemCheck"])
        }
        val remaining = mutableMapOf<Int, Int>()
        for (index in 1..IVdVirtualDisplay.MAX_SCREENS) {
            val state = statusAt(index)
            if (state.has("error")) return state.apply { addProperty("stopVerified", false) }
            if (state["ok"].asBoolean) remaining[index] = state["displayId"].asInt
        }
        val check = VdSystemDisplays.confirmRemoval(id, remaining)
        val error = if (slot in remaining || id in remaining.values) "VD_STOP_UNCONFIRMED：服务仍报告虚拟屏在运行"
            else check.stopError(slot, id)
        return (if (error == null) outcome else failure(error)).apply {
            add("systemCheck", check.json())
            addProperty("stopVerified", error == null)
            if (id > 0) addProperty("requestedDisplayId", id)
        }
    }

    /** Confirm the target is gone from both the service and Android's display list. */
    fun stop(): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_STOP_MAIN_THREAD_WAIT")
        val state = statusBinder()
        if (state.has("error")) return state
        val id = state["displayId"].asInt
        if (id <= 0) return confirmStop(currentSlot(), id, stringResult("OK"))
        val target = endpointFor(id) ?: return failure("VD_DISPLAY_CHANGED")
        if (VdFloatingPreview.isRunning(id)) VdFloatingPreview.closePreview(id)
        val stop = FutureTask {
            invoke("STOP", target) {
                it.stopOnDisplay(id).also { result -> if (result == "OK") routes.remove(id) }
            }
        }
        if (VdPipActivity.previewDisplayId() == id) {
            if (!VdPipActivity.closeAndQueueDisplayStop(stop)) return failure("VD_STOP_QUEUE_UNAVAILABLE")
            // L-02：PiP 关闭/解绑排在主线程与 surfaceWorker 上；不能持 withDisplayLifecycle 无界等。
            // 超时只停止等待、不取消 FutureTask（它仍是唯一会执行 stopOnDisplay 的请求），返回未确认结果。
            return when (val outcome = VdHostStopWait.await(stop)) {
                is VdHostStopWait.Outcome.Done -> confirmStop(currentSlot(), id, outcome.result)
                is VdHostStopWait.Outcome.Timeout ->
                    VdHostStopWait.timeoutResult().apply { addProperty("requestedDisplayId", id) }
                is VdHostStopWait.Outcome.Interrupted -> failure(VdHostStopWait.INTERRUPTED_ERROR)
            }
        }
        stop.run()
        return try {
            confirmStop(currentSlot(), id, stop.get())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            failure("VD_STOP_INTERRUPTED")
        }
    }
    fun grab(includeFrame: Boolean = false): JsonObject = exportJpeg("", includeFrame)

    private val exporting = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()

    internal fun traceEnvironment(id: Int, trace: android.os.Bundle) {
        trace.putString("backend", backendName())
        trace.putInt("concurrentExports", exporting[id]?.get() ?: 0)
    }

    internal fun previewEpoch(id: Int, owner: String): String? =
        endpointFor(id)?.previewEpoch(id, owner)?.takeIf { it.isNotBlank() }

    private fun exportJpeg(path: String, includeFrame: Boolean): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_FRAME_MAIN_THREAD_WAIT")
        val target = try {
            dropDeadBinding()
            endpoint(service ?: return failure("VD_SERVICE_NOT_READY"), currentSlot())
        } catch (error: Exception) {
            dropDeadBinding()
            return failure("VD_FRAME_EXPORT_FAILED：" + error.javaClass.simpleName)
        }
        val displayId = try { org.json.JSONObject(target.status()).getInt("displayId") }
            catch (_: Exception) {
                synchronized(bindLock) { dropDeadTargetLocked(target) }
                return failure("VD_STATUS_FAILED")
            }
        if (displayId <= 0) return failure("VD_FRAME_NO_FRAME")
        exporting.compute(displayId) { _, old ->
            (old ?: java.util.concurrent.atomic.AtomicInteger()).apply { incrementAndGet() }
        }
        return try {
            exportOnDisplay(target, displayId, path, includeFrame)
        } finally {
            exporting.computeIfPresent(displayId) { _, count -> count.takeIf { it.decrementAndGet() > 0 } }
        }
    }

    private fun exportOnDisplay(target: IVdVirtualDisplay, displayId: Int, path: String, includeFrame: Boolean): JsonObject {
        val refreshed = refreshFor(displayId)
        refreshed?.error?.let { return failure(it) }
        val receipt = refreshed?.frame
        return try {
            val exported = target.exportJpeg(path, receipt?.epoch.orEmpty(), receipt?.sequence ?: 0L)
                ?: return failure("VD_FRAME_EXPORT_FAILED")
            val result = stringResult(exported.getString("result") ?: return failure("VD_FRAME_EXPORT_FAILED"))
            if (result["ok"].asBoolean && exported.getBundle("frame")?.getInt("displayId") != displayId)
                return failure("VD_DISPLAY_CHANGED")
            if (result.get("ok").asBoolean) {
                val receiptParts = result.get("result").asString.split(" ", limit = 3)
                val bytes = receiptParts.getOrNull(1)?.toIntOrNull()
                if (receiptParts.firstOrNull() != "OK" || bytes == null || bytes <= 0 ||
                    receiptParts.getOrNull(2).orEmpty() != path) return failure("VD_FRAME_INVALID_RECEIPT")
                result.addProperty("bytes", bytes)
                if (path.isNotEmpty()) result.addProperty("path", path)
            }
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
            synchronized(bindLock) { dropDeadTargetLocked(target) }
            failure("VD_FRAME_EXPORT_FAILED：" + error.javaClass.simpleName)
        }
    }

    /** Shizuku binder 断了：清掉缓存的 service（下次 attach 会重新 bind）。 */
    fun onBinderDead() {
        var unbind: VdExternalBind.Attempt? = null
        synchronized(bindLock) {
            if (!internalBound) clearBindingLocked()
            unbind = externalBind.cancel("VD_BIND_FAILED：Shizuku Binder 断开")
        }
        unbind?.let { unbindExternal(it) }
    }

    /** Binder 直连的状态（不依赖 HTTP 端口）。 */
    fun statusBinder(): JsonObject = statusAt(currentSlot())

    /**
     * Legacy vd2 loopback HTTP token (external Shizuku slot 1 only). Deliberately a dedicated
     * AIDL call: status()/vdstatus/vdlist JSON must never contain it. Never starts a binding.
     */
    fun httpToken(): String? = try {
        dropDeadBinding()
        service?.takeIf { it.asBinder().isBinderAlive }?.httpToken()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    // Only an explicit start binds a service. A screen named vd2 does not prove
    // that a service can be rebound or even belongs to this app.
    private fun dropDeadBinding() {
        val current = service ?: return
        if (!current.asBinder().isBinderAlive) synchronized(bindLock) {
            if (service === current) clearBindingLocked()
        }
    }

    /**
     * Binder 在对话中死亡（L-06）。target 可能是 root，也可能是 slot 2/3 的 child；
     * 必须用 Binder 身份而不是对象引用比较。root 也死了就清整个绑定；
     * 仅 child 死（root 仍活）则只清对应 channel 缓存，下次 endpoint() 会重新向服务要 child。
     * 调用方必须持有 bindLock。
     */
    private fun dropDeadTargetLocked(target: IVdVirtualDisplay) {
        val targetBinder = target.asBinder()
        if (targetBinder.isBinderAlive) return
        val root = service
        if (root == null || root.asBinder() === targetBinder || !root.asBinder().isBinderAlive) {
            clearBindingLocked()
            return
        }
        channels.entries.removeAll { it.value.target.asBinder() === targetBinder }
    }

    private fun statusAt(slot: Int, backend: String = backendName()): JsonObject {
        dropDeadBinding()
        val root = service?.takeIf { it.asBinder().isBinderAlive } ?: return idleStatus(slot, backend)
        return try {
            parseStatus(endpoint(root, slot).status(), slot, backend)
        } catch (e: Exception) {
            if (destroyedError(e)) {
                // L-04: root.screen(slot) 在 destroyed 后抛 VD_SERVICE_DESTROYED。清掉旧绑定，
                // 按“服务已退出”的 idle 状态降级，而不是让整个 vdlist/页面变成 VD_STATUS_FAILED。
                evictBinding(root)
                idleStatus(slot, backend)
            } else failure("VD_STATUS_FAILED：" + e.javaClass.simpleName)
        }
    }

    internal fun idleStatus(slot: Int, backend: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("slot", slot)
        addProperty("trustedDisplay", false)
        addProperty("focusIsolated", false)
        for (key in listOf("displayId", "width", "height", "dpi")) addProperty(key, -1)
        addProperty("requestedRefreshRate", 0)
        addProperty("previewTargetFps", 0)
        addProperty("refreshRate", -1)
        for (key in listOf("frames", "frameBytes", "lastFrameAgoMs")) add(key, com.google.gson.JsonNull.INSTANCE)
        addProperty("result", toString())
        addProperty("backend", backend)
    }

    private fun parseStatus(raw: String, slot: Int, backend: String = backendName()): JsonObject {
        val status = com.google.gson.JsonParser().parse(raw).asJsonObject
        if (!status.has("ok") || !status.has("displayId") || status["slot"]?.asInt != slot ||
            if (status["ok"].asBoolean) status["displayId"].asInt <= 0 else status["displayId"].asInt != -1)
            return failure("VD_STATUS_INVALID_RESPONSE")
        status.addProperty("result", raw)
        status.addProperty("backend", backend)
        record(slot, status)
        return status
    }

    private fun refreshFor(displayId: Int, trace: android.os.Bundle? = null): VdPipActivity.SnapshotRefresh? {
        return VdFloatingPreview.refreshSnapshot(expectedId = displayId, trace = trace)
            ?: VdPipActivity.refreshSnapshot(expectedId = displayId, trace = trace)
    }

    /** Save the selected frame, retaining the legacy result string and optional frame metadata. */
    fun saveJpeg(path: String, includeFrame: Boolean = false): JsonObject = exportJpeg(path, includeFrame)
    fun tap(x: Int, y: Int): JsonObject = run("TAP") { it.tap(x, y) }
    fun tap(x: Int, y: Int, displayId: Int): JsonObject =
        existing("TAP", displayId) { it.tapOnDisplay(x, y, displayId) }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): JsonObject =
        run("SWIPE") { it.swipe(x1, y1, x2, y2, ms) }
    internal fun scriptSwipe(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) =
        existing("SWIPE", displayId) { it.swipeOnDisplay(x1, y1, x2, y2, ms, displayId) }

    internal fun scriptKey(displayId: Int, key: String) =
        existing("KEY", displayId) { it.keyOnDisplay(displayId, key) }

    internal fun scriptGesture(displayId: Int, request: android.os.Bundle) =
        existing("GESTURE", displayId) { it.startScriptGesture(displayId, request) }

    internal fun cancelScriptGesture(displayId: Int, token: android.os.IBinder) =
        existing("GESTURE_CANCEL", displayId) { it.cancelScriptGesture(displayId, token) }

    internal fun scriptForeground(displayId: Int): String =
        checkNotNull(endpointFor(displayId)) { "VD_DISPLAY_CHANGED" }.foregroundOnDisplay(displayId).orEmpty()

    internal fun streamFrame(displayId: Int, region: android.graphics.Rect?, timeout: Int,
                             epoch: String, after: Long, compare: Boolean): android.os.Bundle {
        VdFloatingPreview.readStreamFrame(displayId, region, timeout, after, compare, epoch)?.let { return it }
        VdPipActivity.readStreamFrame(displayId, region, timeout, after, compare, epoch)?.let { return it }
        val target = endpointFor(displayId) ?: return VdStreamResult.error("VD_DISPLAY_CHANGED")
        return target.readStreamFrame(displayId, region?.left ?: 0, region?.top ?: 0,
            region?.width() ?: 0, region?.height() ?: 0, epoch, after, timeout, compare)
            ?: VdStreamResult.error("VD_FRAME_UNAVAILABLE")
    }

    internal fun scriptFrame(displayId: Int, trace: android.os.Bundle? = null): android.os.ParcelFileDescriptor {
        val target = checkNotNull(endpointFor(displayId)) { "VD_DISPLAY_CHANGED" }
        val start = android.os.SystemClock.elapsedRealtimeNanos()
        if (trace != null) traceEnvironment(displayId, trace)
        val refreshed = refreshFor(displayId, trace)
        refreshed?.error?.let { error(it) }
        val receipt = refreshed?.frame
        val ready = android.os.SystemClock.elapsedRealtimeNanos()
        if (trace != null) {
            trace.putLong("refreshNs", ready - start)
            trace.putString("transport", "jpegPipe")
            trace.putString("source", receipt?.source ?: "IMAGE_READER")
            receipt?.let {
                trace.putString("epoch", it.epoch)
                trace.putLong("queueNs", (it.copyStartedNs - start).coerceAtLeast(0))
                trace.putLong("pixelCopyNs", it.pixelCopyNs)
                trace.putLong("encoderQueueNs", it.encoderQueueNs)
                trace.putLong("encodeNs", it.encodeNs)
                trace.putLong("publishNs", it.publishNs)
                trace.putInt("encodedBytes", it.bytes)
            }
        }
        return checkNotNull(target.openScriptFrame(displayId, receipt?.epoch.orEmpty(), receipt?.sequence ?: 0L)) {
            "VD_FRAME_NO_FRAME"
        }.also { trace?.putLong("openPipeNs", android.os.SystemClock.elapsedRealtimeNanos() - ready) }
    }

    fun keyOwned(owner: String, displayId: Int, k: String): JsonObject =
        existing("KEY", displayId) { it.keyOwned(owner, displayId, k) }
    fun key(k: String): JsonObject = run("KEY") { it.key(k) }

    /* ---- 路线 A：画中画直通 ---- */

    /** 把 Activity 的 Surface 交给服务建屏（零拷贝），返回 {ok,result:"OK <displayId>"}。 */
    fun attachSurface(surface: android.view.Surface, w: Int, h: Int, dpi: Int): JsonObject =
        run("ATTACH") { it.attachSurface(surface, w, h, dpi) }

    fun detachSurface(): JsonObject = existing("DETACH") { it.detachSurface() }

    /* ---- 实时三段式触摸（§4.39）---- */

    fun touchBegin(displayId: Int, x: Int, y: Int, downTime: Long): JsonObject =
        existing("TOUCH_BEGIN", displayId) { it.touchBegin(displayId, x, y, downTime) }

    fun touchMove(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_MOVE", displayId) { it.touchMove(displayId, x, y, eventTime) }

    fun touchEnd(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_END", displayId) { it.touchEnd(displayId, x, y, eventTime) }

    fun touchCancel(displayId: Int, x: Int, y: Int, eventTime: Long): JsonObject =
        existing("TOUCH_CANCEL", displayId) { it.touchCancel(displayId,x,y,eventTime) }

    fun attachOwnedSurface(surface:android.view.Surface,w:Int,h:Int,dpi:Int,owner:String):JsonObject =
        run("ATTACH") { it.attachOwnedSurface(surface,w,h,dpi,owner) }
    fun attachOwnedSurfaceOnDisplay(surface: android.view.Surface, w: Int, h: Int, dpi: Int,
                                    owner: String, displayId: Int): JsonObject =
        existing("ATTACH", displayId) { it.attachOwnedSurfaceOnDisplay(surface, w, h, dpi, owner, displayId) }

    fun detachOwnedSurface(owner:String):JsonObject = existing("DETACH", leaseDisplay(owner)) { it.detachOwnedSurface(owner) }
    fun touchOwned(owner:String,action:Int,display:Int,x:Int,y:Int,time:Long):JsonObject =
        existing("TOUCH", display) { it.touchOwned(owner,action,display,x,y,time) }
    /** FLT-04: complete pointer snapshot per edge (single finger = one-element arrays). */
    fun touchOwnedPointers(owner:String,action:Int,display:Int,actionIndex:Int,
                           pointerIds:IntArray,xs:IntArray,ys:IntArray,time:Long):JsonObject =
        existing("TOUCH", display) { it.touchOwnedPointers(owner,action,display,actionIndex,pointerIds,xs,ys,time) }
    // Lease IDs are generated in our preview code and carry the live display, not a mutable slot.
    private fun leaseDisplay(owner: String) = owner.substringBefore(':').toIntOrNull() ?: -1
    internal data class PublishedFrame(val epoch: String, val sequence: Long,
        val source: String = "", val pixelCopyNs: Long = 0, val encodeNs: Long = 0,
        val publishNs: Long = 0, val bytes: Int = 0, val copyStartedNs: Long = 0, val encoderQueueNs: Long = 0)

    internal fun encodeAndPublish(encoder: VdJpegEncoder, image: android.graphics.Bitmap, owner: String,
        source: String, observed: Long, started: Long, copied: Long, current: () -> Boolean): PublishedFrame? {
        if (!current()) return null
        val encoding = android.os.SystemClock.elapsedRealtimeNanos()
        val bytes = encoder.encode(image, VdImageSnapshotter.Options.DEFAULT_JPEG_QUALITY)
        if (!current()) return null
        val encoded = android.os.SystemClock.elapsedRealtimeNanos()
        val result = pushOwnedJpegFrame(owner, bytes, observed) ?: return null
        return result.copy(source = source, pixelCopyNs = copied - started, encodeNs = encoded - encoding,
            publishNs = android.os.SystemClock.elapsedRealtimeNanos() - encoded, bytes = bytes.size,
            copyStartedNs = started, encoderQueueNs = encoding - copied)
    }

    internal fun pushOwnedJpegFrame(owner: String, jpeg: ByteArray, observedUptimeMs: Long): PublishedFrame? {
        val target = endpointFor(leaseDisplay(owner)) ?: return null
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
