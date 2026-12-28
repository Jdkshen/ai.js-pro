package com.stardust.view.accessibility

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.IdentityHashMap
import java.util.ArrayDeque
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.text.SimpleDateFormat

/** Captures bounded offline snapshots without querying providers on the UI thread. */
class LayoutInspector(private val mContext: Context) {
    @Volatile var capture: NodeInfo? = null
        private set
    data class CapturedWindow(val id: Int, val type: Int, val active: Boolean,
                              val focused: Boolean, val layer: Int, val root: NodeInfo?)
    @Volatile var capturedWindows: List<CapturedWindow> = emptyList()
        private set
    @Volatile var isDumping = false
        private set
    @Volatile var captureLog = "尚未进行节点分析。请打开目标页面后点击悬浮窗的布局分析。"
        private set

    private val gate = CaptureRequestGate()
    // The gate admits at most one task. A stuck Binder call does not spawn replacements or queue requests.
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(1),
        { r -> Thread(r, "layout-capture").apply { isDaemon = true } })
    private val deadlines = ScheduledThreadPoolExecutor(1,
        { r -> Thread(r, "layout-capture-deadline").apply { isDaemon = true } }).apply { removeOnCancelPolicy = true }
    private val mCaptureAvailableListeners = CopyOnWriteArrayList<CaptureAvailableListener>()
    @Volatile private var active: Job? = null

    interface CaptureAvailableListener { fun onCaptureAvailable(capture: NodeInfo?) }
    interface WindowsAvailableListener { fun onWindowsAvailable(windows: List<CapturedWindow>) }
    interface CaptureRequest { val id: Long; fun cancel() }
    interface CaptureTransport {
        fun capture(windows: Boolean, budget: NodeCaptureBudget): RemoteCapture
    }
    interface DisplayCaptureTransport : CaptureTransport {
        fun captureDisplay(displayId: Int, budget: NodeCaptureBudget): RemoteCapture
    }
    data class RemoteCapture(val root: NodeInfo?, val windows: List<CapturedWindow>)

    private data class CaptureResult(val root: NodeInfo?, val windows: List<CapturedWindow>)
    private data class WindowSource(val metadata: CapturedWindow, val node: AccessibilityNodeInfo?) {
        val application get() = metadata.type == AccessibilityWindowInfo.TYPE_APPLICATION
        val interactiveSystem get() = metadata.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
            (metadata.active || metadata.focused)
    }

    private inner class Job(val ticket: CaptureRequestGate.Ticket,
                            val listener: WindowsAvailableListener?,
                            val listeners: List<CaptureAvailableListener>,
                            val once: CaptureAvailableListener?,
                            val displayId: Int?) : CaptureRequest {
        override val id: Long get() = ticket.id
        val budget = NodeCaptureBudget(CAPTURE_TIMEOUT_MS, MAX_CAPTURE_NODES, MAX_CAPTURE_DEPTH)
        val started = SystemClock.uptimeMillis()
        private val kind = if (displayId != null) "DISPLAY displayId=$displayId"
            else if (listener == null) "CURRENT" else "WINDOWS"
        val details = StringBuilder("AI.js Pro 节点分析诊断\nrequest=$id kind=$kind\n")
        @Volatile var deadline: ScheduledFuture<*>? = null
        override fun cancel() {
            budget.cancel()
            finish(this, null, "CANCELLED")
        }
    }
    private object RejectedRequest : CaptureRequest {
        override val id = 0L
        override fun cancel() {}
    }

    fun captureVisibleWindows(listener: WindowsAvailableListener) {
        captureVisibleWindowsRequest(listener)
    }

    /** The returned handle only cancels its own request, never a newer capture. */
    fun captureVisibleWindowsRequest(listener: WindowsAvailableListener): CaptureRequest {
        val request = start(listener)
        if (request == null) {
            listener.onWindowsAvailable(emptyList())
            return RejectedRequest
        }
        return request
    }

    fun captureCurrentWindow(): Boolean = captureCurrentWindowRequest() != null

    fun captureCurrentWindowRequest(): CaptureRequest? = start(null)

    fun captureCurrentWindowRequest(listener: CaptureAvailableListener): CaptureRequest? = start(null, listener)

    /** Target only a secondary display, even when the phone owns input focus. */
    fun captureDisplayRequest(displayId: Int, listener: CaptureAvailableListener): CaptureRequest? {
        if (displayId <= 0) {
            captureLog = "status=INVALID_DISPLAY\n请选择已启动的虚拟屏。"
            return null
        }
        return start(null, listener, displayId)
    }

    fun cancelCurrentCapture() {
        val request = active
        if (request != null && request.listener == null) request.cancel()
    }

    @Synchronized private fun start(listener: WindowsAvailableListener?, once: CaptureAvailableListener? = null,
                                    displayId: Int? = null): Job? {
        val ticket = gate.begin()
        if (ticket == null) {
            captureLog = "status=BUSY\n上一轮系统节点调用尚未退出。请稍后重试；取消等待不会强杀 Android Binder。"
            return null
        }
        // Current-window listeners (e.g. IDE requests) must never receive another display's nodes.
        val listeners = if (displayId == null) mCaptureAvailableListeners.toMutableList() else mutableListOf()
        if (once != null && !listeners.contains(once)) listeners.add(once)
        val request = Job(ticket, listener, listeners, once, displayId)
        active = request
        if (listener == null) { isDumping = true; capture = null; capturedWindows = emptyList() }
        trace(request.details, "status=CAPTURING")
        captureLog = request.details.toString()
        request.deadline = deadlines.schedule({
            request.budget.cancel()
            finish(request, null, "TIMEOUT")
        }, CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        try {
            worker.execute { execute(request) }
        } catch (error: RuntimeException) {
            finish(request, null, "EXECUTOR_REJECTED")
            synchronized(this) {
                gate.workerExited(ticket)
                if (active === request) active = null
            }
        }
        return request
    }

    private fun execute(request: Job) {
        try {
            val displayId = request.displayId
            if (displayId != null && Build.VERSION.SDK_INT < 30) {
                finish(request, null, "DISPLAY_CAPTURE_REQUIRES_ANDROID_11")
                return
            }
            val transport = remoteTransport
            if (transport != null) {
                val result = if (displayId == null) transport.capture(request.listener != null, request.budget)
                    else (transport as? DisplayCaptureTransport)?.captureDisplay(displayId, request.budget)
                        ?: error("DISPLAY_CAPTURE_UNSUPPORTED")
                request.budget.check()
                val status = if (request.listener == null) rootStatus(result.root)
                    else if (result.windows.isEmpty()) "NO_READABLE_ROOT" else "SUCCESS"
                finish(request, CaptureResult(result.root, result.windows), status)
                return
            }
            trace(request.details, newCaptureLog().toString())
            request.budget.check()
            val service = AccessibilityService.instance
                ?: throw IllegalStateException("ACCESSIBILITY_SERVICE_NOT_CONNECTED")
            val info = service.serviceInfo
            trace(request.details, "service=${service.javaClass.name} id=${info?.id}")
            trace(request.details, "flags=${info?.flags} feedback=${info?.feedbackType} capabilities=${info?.capabilities}")
            if (Build.VERSION.SDK_INT >= 31) trace(request.details, "isAccessibilityTool=${info?.isAccessibilityTool}")
            if (request.listener != null) {
                service.clearNodeCache()
                val windows = captureWindowPicker(service, request.details, request.budget)
                finish(request, CaptureResult(null, windows), if (windows.isEmpty()) "NO_READABLE_ROOT" else "SUCCESS")
            } else {
                var result = CaptureResult(null, emptyList())
                for (attempt in 0..2) {
                    request.budget.check()
                    trace(request.details, "attempt=${attempt + 1}")
                    service.clearNodeCache()
                    if (displayId == null) {
                        val current = captureForegroundWindow(service, request.details, request.budget)
                        if (current.root != null) result = current
                    } else if (Build.VERSION.SDK_INT >= 30) {
                        result = captureOnDisplay(service, displayId, request.details, request.budget)
                    }
                    if (result.root?.let { it.isReadable() || it.truncated } == true) break
                    if (attempt < 2) SystemClock.sleep(120)
                }
                request.budget.check()
                finish(request, result, rootStatus(result.root))
            }
        } catch (error: Exception) {
            trace(request.details, "exception=${error.javaClass.name}: ${error.message}")
            error.stackTrace.take(6).forEach { trace(request.details, "  at $it") }
            finish(request, null, error.message ?: error.javaClass.simpleName)
            Log.w(LOG_TAG, "Layout capture failed", error)
        } finally {
            synchronized(this) {
                gate.workerExited(request.ticket)
                if (active === request) active = null
            }
        }
    }

    private fun finish(request: Job, result: CaptureResult?, status: String) {
        val accepted = synchronized(this) {
            if (!gate.complete(request.ticket)) false else {
                request.deadline?.cancel(false)
                if (request.listener == null) {
                    capture = result?.root
                    capturedWindows = result?.windows ?: emptyList()
                    isDumping = false
                }
                trace(request.details, "status=$status elapsedMs=${SystemClock.uptimeMillis() - request.started} visited=${request.budget.visitedCount}")
                if (status == "TIMEOUT") trace(request.details, "hint=抓取超时，已退出等待；系统节点调用尚未退出时请稍后重试。")
                if (status == "ROOT_ONLY") trace(request.details, "hint=当前窗口仅公开根节点。自绘或受系统保护的控件可能没有无障碍节点。")
                captureLog = synchronized(request.details) { request.details.toString() }
                true
            }
        }
        if (!accepted) return
        // Listener code runs outside the state lock, so cancellation never waits on a UI callback.
        if (request.listener != null) {
            try { request.listener.onWindowsAvailable(result?.windows ?: emptyList()) }
            catch (error: Exception) { Log.w(LOG_TAG, "Window capture listener failed", error) }
        } else {
            for (listener in request.listeners) {
                if (listener !== request.once && !mCaptureAvailableListeners.contains(listener)) continue
                try { listener.onCaptureAvailable(result?.root) }
                catch (error: Exception) { Log.w(LOG_TAG, "Capture listener failed", error) }
            }
        }
    }

    private fun rethrowBudget(error: RuntimeException, budget: NodeCaptureBudget) {
        if (error is NodeCaptureBudget.CaptureLimitException) throw error
        budget.check()
    }

    fun addCaptureAvailableListener(l: CaptureAvailableListener) {
        mCaptureAvailableListeners.add(l)
    }

    fun removeCaptureAvailableListener(l: CaptureAvailableListener): Boolean {
        return mCaptureAvailableListeners.remove(l)
    }

    /** Resolve roots lazily. Fetching a root can block on its application's Binder. */
    @android.annotation.TargetApi(30)
    @Suppress("DEPRECATION")
    private fun captureOnDisplay(service: AccessibilityService, displayId: Int, details: StringBuilder,
                                 budget: NodeCaptureBudget): CaptureResult {
        val all = service.windowsOnAllDisplays
        try {
            budget.check()
            val candidates = all[displayId].orEmpty().map { window ->
                LayoutCaptureSelector.Window(window, window.id, window.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                    window.isActive, window.isFocused, window.layer, window.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                        (window.isFocused || window.isActive), window.displayId)
            }
            val ordered = LayoutCaptureSelector.onDisplay(candidates, displayId)
            trace(details, "displayId=$displayId windows=${candidates.size} eligible=${ordered.size}")
            var fallback = CaptureResult(null, emptyList())
            for (entry in ordered.take(MAX_WINDOWS)) {
                budget.check()
                val window = entry.root
                val root = try {
                    window.root
                } catch (error: RuntimeException) {
                    rethrowBudget(error, budget)
                    trace(details, "windowException id=${entry.id} ${error.javaClass.simpleName}")
                    null
                } ?: continue
                try {
                    budget.check()
                    if (root.windowId != entry.id || !entry.application &&
                        root.packageName?.toString() == mContext.packageName) continue
                    val snapshot = captureSnapshot(root, details, budget) ?: continue
                    val metadata = CapturedWindow(entry.id, window.type, entry.active, entry.focused, entry.layer, snapshot)
                    val result = CaptureResult(snapshot, listOf(metadata))
                    if (snapshot.isReadable() || snapshot.truncated) return result
                    if (fallback.root == null) fallback = result
                } finally {
                    if (Build.VERSION.SDK_INT < 33) root.recycle()
                }
            }
            return fallback
        } finally {
            if (Build.VERSION.SDK_INT < 33) {
                for (index in 0 until all.size()) all.valueAt(index).forEach { it.recycle() }
            }
        }
    }

    private fun captureForegroundWindow(service: AccessibilityService, details: StringBuilder,
                                        budget: NodeCaptureBudget): CaptureResult = withLiveRoots(service, details, budget) { activeRoot, sources ->
        val activeId = activeRoot?.windowId ?: -1
        val activePackage = activeRoot?.packageName?.toString()
        if (activeRoot != null) traceRoot(details, "activeRoot", activeRoot)
        if (activePackage != null && !synchronized(details) { details.contains("targetApp=$activePackage ") }) {
            try {
                val pkg = mContext.packageManager.getPackageInfo(activePackage, 0)
                trace(details, "targetApp=$activePackage version=${pkg.versionName} code=${pkg.versionCode}")
            } catch (error: Exception) {
                trace(details, "targetApp=$activePackage version=UNKNOWN reason=${error.javaClass.simpleName}")
            }
        }
        val candidates = sources.map { source ->
            val metadata = source.metadata
            val packageName = source.node?.packageName?.toString()
                ?: activePackage.takeIf { metadata.id == activeId }
            LayoutCaptureSelector.Window<AccessibilityNodeInfo>(source.node, metadata.id, source.application, metadata.active,
                metadata.focused, metadata.layer, source.interactiveSystem && packageName != mContext.packageName)
        }
        // Keep fallback content in the foreground package when we have a real target.
        val activeWindow = candidates.firstOrNull { it.id == activeId }
        val targetPackage = activePackage?.takeIf {
            it != mContext.packageName && (activeWindow == null || activeWindow.isEligible())
        }
        val snapshots = IdentityHashMap<AccessibilityNodeInfo, NodeInfo?>()
        fun snapshot(root: AccessibilityNodeInfo): NodeInfo? {
            if (!snapshots.containsKey(root)) {
                snapshots[root] = if (targetPackage == null || root.packageName?.toString() == targetPackage) {
                    captureSnapshot(root, details, budget)
                } else {
                    trace(details, "skip window=${root.windowId} package=${root.packageName} reason=OTHER_APPLICATION")
                    null
                }
            }
            return snapshots[root]
        }
        val selected = LayoutCaptureSelector.select(candidates, activeRoot, activeId) {
            snapshot(it)?.isReadable() == true
        } ?: LayoutCaptureSelector.select(candidates, activeRoot, activeId) {
            // A surface with no exposed descendants is still useful for inspection and diagnostics.
            snapshot(it) != null
        }
        val result = snapshots[selected]
        val windows = if (selected == null || result == null) emptyList() else {
            val metadata = sources.firstOrNull { it.metadata.id == selected.windowId }?.metadata
                ?: activeMetadata(selected.windowId)
            listOf(metadata.copy(root = result))
        }
        CaptureResult(result, windows)
    }

    private fun captureWindowPicker(service: AccessibilityService, details: StringBuilder,
                                    budget: NodeCaptureBudget): List<CapturedWindow> = withLiveRoots(service, details, budget) { activeRoot, sources ->
        val ordered = sources.sortedWith(compareByDescending<WindowSource> { it.metadata.active }
            .thenByDescending { it.metadata.focused }.thenByDescending { it.metadata.layer })
        val windows = ArrayList<CapturedWindow>(ordered.size + 1)
        for ((metadata, windowRoot) in ordered) {
            budget.check()
            if (budget.visitedCount >= MAX_CAPTURE_NODES) break
            val active = activeRoot?.takeIf { it.windowId == metadata.id }
            val root = if (metadata.active || windowRoot == null) active ?: windowRoot else windowRoot
            if (root == null) continue
            if (metadata.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                root.packageName?.toString() == mContext.packageName) continue
            val snapshot = captureSnapshot(root, details, budget) ?: continue
            windows.add(metadata.copy(root = snapshot))
            // The provider yielded a bounded partial tree. Keep it and the windows already read.
            if (snapshot.truncated) return@withLiveRoots windows.sortedByDescending { it.layer }
        }
        if (activeRoot != null && budget.visitedCount < MAX_CAPTURE_NODES &&
            sources.none { it.metadata.id == activeRoot.windowId }) {
            captureSnapshot(activeRoot, details, budget)?.let { snapshot ->
                windows.add(activeMetadata(activeRoot.windowId).copy(root = snapshot))
            }
        }
        windows.sortedByDescending { it.layer }
    }

    private fun activeMetadata(id: Int) = CapturedWindow(id, 0, true, false, 0, null)

    private fun rootStatus(root: NodeInfo?): String = when {
        root == null -> "NO_READABLE_ROOT"
        root.isReadable() -> "SUCCESS"
        else -> "ROOT_ONLY"
    }

    private fun NodeInfo.isReadable(): Boolean = getChildren().isNotEmpty() || text.isNotBlank() ||
        !desc.isNullOrBlank() || clickable || longClickable || scrollable || editable

    private fun captureSnapshot(root: AccessibilityNodeInfo, details: StringBuilder, budget: NodeCaptureBudget): NodeInfo? {
        return try {
            val snapshot = NodeInfo.capture(mContext, root, budget)
            trace(details, "snapshot window=${root.windowId} package=${snapshot.packageName} class=${snapshot.className} nodes=${countNodes(snapshot)} readable=${snapshot.isReadable()} truncated=${snapshot.truncated}")
            snapshot
        } catch (error: RuntimeException) {
            rethrowBudget(error, budget)
            trace(details, "rootException=${error.javaClass.name}: ${error.message}")
            Log.d(LOG_TAG, "Root unavailable during capture", error)
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun <T> withLiveRoots(service: AccessibilityService, details: StringBuilder, budget: NodeCaptureBudget,
                                  read: (AccessibilityNodeInfo?, List<WindowSource>) -> T): T {
        val roots = Collections.newSetFromMap(IdentityHashMap<AccessibilityNodeInfo, Boolean>())
        budget.check()
        val activeRoot = try {
            service.rootInActiveWindow?.also { roots.add(it) }
        } catch (error: RuntimeException) {
            rethrowBudget(error, budget)
            trace(details, "activeRootException=${error.javaClass.simpleName}: ${error.message}")
            null
        }
        try {
            val available = try {
                service.windows
            } catch (error: RuntimeException) {
                rethrowBudget(error, budget)
                trace(details, "windowsException=${error.javaClass.simpleName}: ${error.message}")
                emptyList()
            }
            val sources = ArrayList<WindowSource>(minOf(available.size, MAX_WINDOWS))
            try {
                for (window in available.take(MAX_WINDOWS)) {
                    budget.check()
                    val metadata = CapturedWindow(window.id, window.type, window.isActive,
                        window.isFocused, window.layer, null)
                    val root = try {
                        window.root?.also { roots.add(it) }
                    } catch (error: RuntimeException) {
                        rethrowBudget(error, budget)
                        trace(details, "windowException id=${metadata.id} ${error.javaClass.simpleName}: ${error.message}")
                        null
                    }
                    trace(details, "window id=${metadata.id} type=${metadata.type} active=${metadata.active} focused=${metadata.focused} layer=${metadata.layer} package=${root?.packageName} rawChildren=${root?.childCount}")
                    sources.add(WindowSource(metadata, root))
                }
            } finally {
                if (Build.VERSION.SDK_INT < 33) available.forEach { it.recycle() }
            }
            trace(details, "activeRoot window=${activeRoot?.windowId} package=${activeRoot?.packageName}")
            return read(activeRoot, sources)
        } finally {
            if (Build.VERSION.SDK_INT < 33) roots.forEach { it.recycle() }
        }
    }

    private fun traceRoot(details: StringBuilder, source: String, root: AccessibilityNodeInfo) {
        try {
            val bounds = Rect()
            root.getBoundsInScreen(bounds)
            val sensitive = if (Build.VERSION.SDK_INT >= 34) root.isAccessibilityDataSensitive.toString() else "UNSUPPORTED"
            trace(details, "$source window=${root.windowId} class=${root.className} children=${root.childCount} visible=${root.isVisibleToUser} enabled=${root.isEnabled} bounds=${bounds.toShortString()} dataSensitive=$sensitive")
        } catch (error: RuntimeException) {
            trace(details, "rootMetadataException=${error.javaClass.simpleName}")
        }
    }

    private fun newCaptureLog(): StringBuilder {
        val details = StringBuilder("AI.js Pro 节点分析诊断\n")
        details.append("time=").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date())).append('\n')
        details.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" android=").append(Build.VERSION.RELEASE).append(" sdk=").append(Build.VERSION.SDK_INT).append('\n')
        try {
            val pkg = mContext.packageManager.getPackageInfo(mContext.packageName, 0)
            details.append("app=").append(mContext.packageName).append(" version=").append(pkg.versionName)
                .append(" code=").append(pkg.versionCode).append('\n')
            details.append("enabledServices=").append(android.provider.Settings.Secure.getString(
                mContext.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)).append('\n')
        } catch (error: Exception) {
            details.append("environmentException=").append(error.javaClass.name).append('\n')
        }
        return details
    }

    private fun trace(details: StringBuilder, message: String) {
        Log.d(LOG_TAG, message)
        synchronized(details) {
            details.append(message.take(2000)).append('\n')
            if (details.length > 24000) {
                details.delete(4000, details.length - 16000)
                details.insert(4000, "\n[... earlier lines omitted ...]\n")
            }
        }
    }

    private fun countNodes(root: NodeInfo): Int {
        val queue = ArrayDeque<NodeInfo>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty()) {
            count++
            queue.addAll(queue.removeFirst().getChildren())
        }
        return count
    }

    fun clearCapture() {
        cancelCurrentCapture()
        synchronized(this) {
            capture = null
            capturedWindows = emptyList()
        }
    }

    companion object {

        @Volatile private var remoteTransport: CaptureTransport? = null
        @JvmStatic fun setCaptureTransport(transport: CaptureTransport?) { remoteTransport = transport }

        private val LOG_TAG = LayoutInspector::class.java.simpleName
        private const val CAPTURE_TIMEOUT_MS = 8000L
        private const val MAX_CAPTURE_NODES = 15000
        private const val MAX_CAPTURE_DEPTH = 256
        private const val MAX_WINDOWS = 32
    }
}
