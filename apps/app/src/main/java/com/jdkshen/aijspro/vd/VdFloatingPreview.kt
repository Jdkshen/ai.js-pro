package com.jdkshen.aijspro.vd

import android.app.Activity
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import com.google.gson.JsonObject
import com.jdkshen.aijspro.vd.VdPipActivity.SnapshotRefresh
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.ConcurrentHashMap

/** A non-focusable interactive preview. Never creates, resizes or stops the virtual display. */
object VdFloatingPreview {
    private const val TIMEOUT_MS = 5000L
    private val ui = Handler(Looper.getMainLooper())
    // Attach, gesture edges and detach remain ordered even when the user hides a pending window.
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "vd-float").apply { isDaemon = true } }
    private val changing = AtomicInteger()
    // Display IDs identify live views. Slots are stable across recreation and retain only
    // placement and the generation for a script waiting for its first UI window.
    private val sessions = ConcurrentHashMap<Int, Session>()
    private val placements = mutableMapOf<Int, VdFloatingLayout.Placement>() // main thread
    // WindowManager has no child index. Remember the order of our own successful adds.
    private var desktopSequence = 0L // main thread
    private val hidden = AtomicLongArray(IVdVirtualDisplay.MAX_SCREENS + 1)
    fun hiddenRevision(slot: Int) = hidden.get(slot)
    @Volatile var onShown: ((Int) -> Unit)? = null
    @Volatile var onHidden: ((Int) -> Unit)? = null
    @Volatile var onCollapsedChanged: ((Int, Boolean) -> Unit)? = null
    // While our page is visible, render as normal activity content. Some system
    // pages suppress every APPLICATION_OVERLAY even on another display.
    @Volatile private var host = WeakReference<FrameLayout>(null)
    private var comparison = WeakReference<FrameLayout>(null)

    @JvmStatic fun comparePage(activity: Activity, active: Boolean) {
        val parent = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (active) comparison = WeakReference(parent)
        else if (comparison.get() === parent) comparison.clear()
        if (host.get() === parent) sessions.values.forEach { it.comparePage(active) }
    }

    // The optional foreground workspace is a regular Activity, never a second overlay.
    internal var onSlotsChanged: (() -> Unit)? = null

    internal fun previewSlots(): List<Int> = sessions.values.filter { it.opened }.map { it.slot }.sorted()

    internal fun focusSlot(slot: Int): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        return sessions.values.firstOrNull { it.slot == slot && it.opened }?.focusWindow() == true
    }

    @JvmStatic fun hostVisible(activity: Activity) {
        activity.findViewById<FrameLayout>(android.R.id.content)?.let { hostVisible(it) }
    }

    internal fun hostVisible(parent: FrameLayout) {
        if (parent === host.get()) return
        host = WeakReference(parent)
        reparent(parent)
    }

    @JvmStatic fun hostStopped(activity: Activity) {
        activity.findViewById<FrameLayout>(android.R.id.content)?.let { hostStopped(it) }
    }

    internal fun hostStopped(parent: FrameLayout) {
        if (parent !== host.get()) return
        host.clear()
        reparent(null)
    }

    private fun reparent(parent: FrameLayout?) {
        // Capture the stack before moving any window changes the old parent's indices.
        // Reattach bottom to top in both directions, including a second notification tap.
        sessions.values.sortedBy { it.stackOrder }.forEach { it.move(parent) }
    }

    fun available(context: Context): Boolean = host.get() != null || Settings.canDrawOverlays(context)
    private val bound = mutableMapOf<Int, String>() // worker only, one surface lease per display

    /** Read the committed viewport position on the main thread, never its requested size. */
    @JvmStatic fun inspectionTargets(): List<VdInspectionTarget> =
        sessions.values.mapNotNull { it.inspectionTarget() }.sortedBy { it.slot }

    @JvmStatic fun inspectionTarget(id: Int): VdInspectionTarget? = sessions[id]?.inspectionTarget()

    @JvmStatic fun watchInspection(target: VdInspectionTarget, changed: Runnable): Runnable? {
        val session = sessions[target.displayId] ?: return null
        if (session.inspectionTarget() != target) return null
        val view = session.inspectionView
        val position = IntArray(2)
        val observer = object : android.view.ViewTreeObserver.OnGlobalLayoutListener,
            android.view.ViewTreeObserver.OnPreDrawListener,
            android.view.View.OnAttachStateChangeListener, Runnable {
            private var watching = true
            override fun onViewAttachedToWindow(v: android.view.View) = Unit
            override fun onViewDetachedFromWindow(v: android.view.View) = invalidate()
            // A pure drag offsets the parent without scheduling a layout pass.
            override fun onPreDraw(): Boolean {
                onGlobalLayout()
                return true
            }
            override fun onGlobalLayout() {
                view.getLocationOnScreen(position)
                if (position[0] != target.left || position[1] != target.y ||
                    view.width != target.right - target.left || view.height != target.bottom - target.y ||
                    session.collapsed || session.inspectionTop != target.top) invalidate()
            }
            private fun invalidate() {
                if (!watching) return
                run()
                ui.post(changed)
            }
            override fun run() {
                watching = false
                view.removeOnAttachStateChangeListener(this)
                view.viewTreeObserver.takeIf { it.isAlive }?.let {
                    it.removeOnPreDrawListener(this)
                    it.removeOnGlobalLayoutListener(this)
                }
            }
        }
        view.addOnAttachStateChangeListener(observer)
        view.viewTreeObserver.addOnPreDrawListener(observer)
        view.viewTreeObserver.addOnGlobalLayoutListener(observer)
        return observer
    }

    fun runningDisplayIds(): List<Int> = sessions.keys.toList()
    fun isRunning(): Boolean = sessions.isNotEmpty() || changing.get() != 0
    fun isRunning(displayId: Int): Boolean = sessions.containsKey(displayId)

    @JvmStatic fun refreshScripts() {
        ui.post { sessions.values.forEach { it.refreshScripts() } }
    }
    // A session survives the brief TextureView handoff between activity and overlay.
    fun isPreviewActive(): Boolean = sessions.values.any { it.opened }
    fun isPreviewActive(displayId: Int): Boolean = sessions[displayId]?.opened == true
    fun isPreviewOnly(displayId: Int): Boolean = sessions[displayId]?.let { it.opened && it.previewOnly } == true
    fun isCollapsed(displayId: Int): Boolean = sessions[displayId]?.let { it.opened && it.collapsed } == true
    fun measuredFps(displayId: Int): Double? =
        sessions[displayId]?.takeIf { it.opened && it.attached && !it.collapsed }
            ?.meter?.read(SystemClock.elapsedRealtime())

    fun scale(displayId: Int): Float? = sessions[displayId]?.takeIf { it.opened }?.scale

    /** FLT-06: what hide() remembers after window.dismiss(); the live placement may be mid-drag. */
    internal fun savedPlacement(current: VdFloatingLayout.Placement): VdFloatingLayout.Placement =
        current.dock().expand()

    fun select(displayId: Int, mode: String): JsonObject = updateWindow(displayId) { active ->
        if (active.collapsed && mode != "expand" && mode != "collapse") {
            failure("VD_FLOAT_COLLAPSED")
        } else {
            active.select(mode)
            active.receipt(true)
        }
    }

    /** Restore one existing window's column without recreating its display or output surface. */
    fun tile(displayId: Int): JsonObject = updateWindow(displayId) { active ->
        if (active.tile()) active.receipt(true) else failure("VD_FLOAT_WINDOW_LOST")
    }

    private fun updateWindow(displayId: Int, update: (Session) -> JsonObject): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_FLOAT_MAIN_THREAD_WAIT")
        val result = VdPipResult<JsonObject>()
        val active = sessions[displayId] ?: return failure("VD_FLOAT_NOT_OPEN")
        if (!ui.post {
            if (result.done) return@post
            result.complete(when {
                sessions[displayId] !== active -> failure("VD_DISPLAY_CHANGED")
                !active.attached || !active.opened -> failure("VD_FLOAT_BUSY")
                else -> try {
                    val reply = update(active)
                    if (active !== sessions[displayId]) failure("VD_FLOAT_WINDOW_LOST") else reply
                } catch (error: RuntimeException) {
                    failure("VD_FLOAT_WINDOW_FAILED: " + error.javaClass.simpleName)
                }
            })
        }) return failure("VD_FLOAT_QUEUE_UNAVAILABLE")
        return result.await(TIMEOUT_MS, failure("VD_FLOAT_TIMEOUT"), failure("VD_FLOAT_INTERRUPTED"))
    }

    private fun failure(reason: String) = JsonObject().apply {
        addProperty("ok", false)
        addProperty("code", reason.removePrefix("ERR ").substringBefore(' ').substringBefore(':'))
        addProperty("error", reason)
        addProperty("err", reason)
    }

    private fun overlayContext(app: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return app
        val displays = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val main = checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY))
        return app.createDisplayContext(main)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }

    fun open(context: Context, displayId: Int, width: Int, height: Int, dpi: Int): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_FLOAT_MAIN_THREAD_WAIT")
        if (displayId <= 0) return failure("VD_DISPLAY_CHANGED")
        if (!available(context)) return failure("VD_OVERLAY_PERMISSION_REQUIRED")
        if (VdPipActivity.previewDisplayId() != null) return failure("VD_SYSTEM_PIP_ACTIVE")
        val size = try {
            VdSize.resolve(width, height, dpi, -1, -1, -1)
        } catch (_: IllegalArgumentException) {
            return failure("VD_INVALID_SIZE")
        }
        val result = VdPipResult<JsonObject>()
        val screen = VdHost.statusForDisplay(displayId)
        if (screen["ok"]?.asBoolean != true) return screen
        val slot = screen["slot"]?.asInt ?: return failure("VD_DISPLAY_CHANGED")
        if (slot !in 1..IVdVirtualDisplay.MAX_SCREENS) return failure("VD_INVALID_SLOT")
        changing.incrementAndGet()
        try {
            if (!ui.post {
                if (result.done) return@post
                val old = sessions[displayId]
                if (old != null) {
                    result.complete(when {
                        old.id != displayId || old.size != size -> failure("VD_DISPLAY_CHANGED")
                        !old.attached -> failure("VD_FLOAT_BUSY")
                        else -> old.receipt(true)
                    })
                    return@post
                }
                try {
                    if (sessions.values.any { it.slot == slot }) {
                        result.complete(failure("VD_FLOAT_BUSY"))
                        return@post
                    }
                    val targetFps = screen["previewTargetFps"]?.asInt ?: 0
                    val session = Session(overlayContext(context.applicationContext), displayId, slot, size, result, targetFps)
                    sessions[displayId] = session
                    session.show()
                } catch (e: RuntimeException) {
                    val error = "VD_FLOAT_WINDOW_FAILED: " + e.javaClass.simpleName
                    sessions[displayId]?.hide(error)
                    result.complete(failure(error))
                }
            }) return failure("VD_FLOAT_QUEUE_UNAVAILABLE")
            val answer = result.await(TIMEOUT_MS, failure("VD_FLOAT_TIMEOUT"), failure("VD_FLOAT_INTERRUPTED"))
            if (!answer.get("ok").asBoolean) ui.post {
                sessions[displayId]?.takeIf { it.opening === result }?.hide()
            }
            return answer
        } finally {
            changing.decrementAndGet()
        }
    }

    fun closePreview(expectedId: Int?): JsonObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_FLOAT_MAIN_THREAD_WAIT")
        val id = expectedId ?: return failure("VD_FLOAT_NOT_OPEN")
        val result = VdPipResult<JsonObject>()
        if (!ui.post {
            if (result.done) return@post
            val old = sessions[id]
            if (old == null) {
                result.complete(failure("VD_FLOAT_NOT_OPEN"))
                return@post
            }
            old.hide()
            worker.execute {
                // Retry a failed handoff without touching another screen's lease.
                val error = bound[id]?.let { release(id, it) }
                val status = if (error == null) VdHost.statusForDisplay(id) else null
                result.complete(VdPipCloseResult.build(true, id, error, status))
            }
        }) return failure("VD_FLOAT_QUEUE_UNAVAILABLE")
        return result.await(TIMEOUT_MS, failure("VD_FLOAT_CLOSE_TIMEOUT"), failure("VD_FLOAT_INTERRUPTED"))
    }

    private fun independentSession(displayId: Int): Session? =
        sessions[displayId]?.takeIf { it.opened && it.attached && it.lease != null && it.frames != null }

    internal fun independentEpoch(displayId: Int): String? =
        independentSession(displayId)?.frames?.stream?.independent?.epoch(displayId)

    internal fun independentOwner(displayId: Int): String? = independentSession(displayId)?.lease

    internal fun captureIndependent(
        displayId: Int, requestId: String, deadlineNs: Long, trace: Boolean
    ): Bundle? {
        val session = sessions[displayId] ?: return null
        val lease = session.lease ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
        val frames = session.frames ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
        return frames.stream.independent.capture(displayId, requestId, deadlineNs, trace) {
            sessions[displayId] === session && session.opened && session.attached &&
                session.lease == lease && session.frames === frames
        }
    }

    internal fun readStreamFrame(
        displayId: Int, region: Rect?, timeoutMs: Int, knownSequence: Long, compare: Boolean, knownEpoch: String
    ): Bundle? {
        val session = sessions[displayId] ?: return null
        val lease = session.lease ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
        val frames = session.frames ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
        if (!session.attached) return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
        return frames.stream.read(region, timeoutMs, knownSequence, compare, knownEpoch) {
            session === sessions[displayId] && session.attached && session.lease == lease && session.frames === frames
        }
    }

    internal fun refreshSnapshot(
        timeoutMs: Long = VdImageSnapshotter.Options.DEFAULT_READ_TIMEOUT_MILLIS, expectedId: Int,
        trace: Bundle? = null
    ): SnapshotRefresh? {
        val session = sessions[expectedId] ?: return null
        val queued = if (trace != null) SystemClock.elapsedRealtimeNanos() else 0
        if (Looper.myLooper() == Looper.getMainLooper()) return SnapshotRefresh(error = "VD_FRAME_MAIN_THREAD_WAIT")
        val owner = session.lease
        val request = VdPipResult<SnapshotRefresh>()
        if (!ui.post {
            trace?.putLong("uiQueueNs", SystemClock.elapsedRealtimeNanos() - queued)
            val frames = session.frames
            if (session !== sessions[expectedId] || session.lease != owner || !session.attached || frames == null) {
                request.complete(SnapshotRefresh(error = "VD_FRAME_PREVIEW_NOT_READY"))
            } else frames.read(request)
        }) return SnapshotRefresh(error = "VD_FRAME_PREVIEW_NOT_READY")
        return request.await(timeoutMs, SnapshotRefresh(error = "VD_FRAME_TIMEOUT"),
            SnapshotRefresh(error = "VD_FRAME_INTERRUPTED"))
    }

    private fun release(id: Int, owner: String): String? {
        if (bound[id] != owner) return null
        val response = runCatching { VdHost.detachOwnedSurface(owner) }.getOrNull()
        if (response?.get("result")?.asString == "OK") {
            bound.remove(id)
            return null
        }
        val error = response?.get("error")?.asString ?: "VD_DETACH_FAILED"
        if (error.contains("owner-expired") || error == "VD_SERVICE_NOT_READY") bound.remove(id)
        android.util.Log.w("VdFloat", "后台画面恢复失败: " + error)
        return error
    }

    private class Session(
        context: Context, val id: Int, val slot: Int, val size: VdSize, val opening: VdPipResult<JsonObject>,
        val targetFps: Int
    ) : TextureView.SurfaceTextureListener, DisplayManager.DisplayListener {
        private val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val meter = VdPreviewMeter()
        private val window = VdFloatingWindow(context, id, size,
            placements[slot] ?: VdFloatingLayout.initial(slot), this, ::touch, ::cancel, ::back,
            onCollapsedChanged = { compact ->
                meter.reset()
                if (sessions[id] === this) onCollapsedChanged?.invoke(id, compact)
            }, lost = { ui.post { hide("VD_FLOAT_WINDOW_LOST") } },
            closePreview = { ui.post { hide() } },
            neighbours = { sessions.values.mapNotNull { if (it === this) null else it.visibleFrame() } },
            slot = slot, pacePreview = targetFps == IVdVirtualDisplay.GAME_REFRESH_RATE)
        private val input = VdTouchQueue(worker) { owner, event ->
            VdHost.touchOwnedPointers(owner, event.action, event.display, event.actionIndex,
                event.pointerIds, event.xs, event.ys, event.time)
        }
        private val touchFrames = VdTouchFrames()
        val previewOnly: Boolean get() = window.placement.previewOnly
        val collapsed: Boolean get() = window.placement.collapsed
        val scale: Float get() = window.placement.scale
        private fun visibleFrame(): VdFloatingLayout? = window.visibleFrame()
        fun select(mode: String) = window.select(mode)
        fun tile() = window.tile()
        fun focusWindow() = window.focusWindow()
        @Volatile var opened = false
        @Volatile var attached = false
        @Volatile var lease: String? = null
        @Volatile var frames: VdFloatingFrames? = null
        private var surface: Surface? = null
        private var texture: SurfaceTexture? = null
        private var drawn = false
        private var first: SnapshotRefresh? = null

        private var desktopOrder = 0L
        val stackOrder: Long get() = window.hostOrder.takeIf { it >= 0 }?.toLong() ?: desktopOrder
        val inspectionView get() = window.inspectionView
        val inspectionTop get() = window.contentTop()
        fun inspectionTarget(): VdInspectionTarget? {
            if (!opened || !attached || !drawn || sessions[id] !== this) return null
            val rect = window.inspectionBounds() ?: return null
            return VdInspectionTarget(slot, id, size.width, size.height, window.contentTop(),
                rect.left, rect.top, rect.right, rect.bottom)
        }

        fun refreshScripts() = window.refreshScripts()
        fun comparePage(active: Boolean) = window.comparePage(active)

        fun show() {
            displays.registerDisplayListener(this, ui)
            move(host.get())
        }

        fun move(parent: FrameLayout?) {
            if (sessions[id] !== this) return
            if (parent == null && !window.canFloatOutsideApp()) {
                hide()
                return
            }
            cancel()
            try {
                window.show(parent)
                if (parent == null) desktopOrder = ++desktopSequence
                window.comparePage(parent != null && comparison.get() === parent)
            } catch (e: RuntimeException) {
                hide("VD_FLOAT_WINDOW_FAILED: " + e.javaClass.simpleName)
            }
        }

        fun hide(reason: String = "VD_FLOAT_CLOSED") {
            if (sessions[id] !== this) return
            changing.incrementAndGet()
            sessions.remove(id)
            if (opened) onSlotsChanged?.invoke()
            hidden.incrementAndGet(slot)
            opening.complete(failure(reason))
            runCatching { displays.unregisterDisplayListener(this) }
            window.dismiss()
            // Save only after dismissing. An explicit close ends icon mode and
            // must not retain a transient position from a drag or docking animation.
            placements[slot] = savedPlacement(window.placement)
            detach()
            input.close()
            worker.execute {
                changing.decrementAndGet()
                ui.post { if (!sessions.containsKey(id)) onHidden?.invoke(id) }
            }
        }

        fun receipt(reused: Boolean) = JsonObject().apply {
            addProperty("ok", true)
            addProperty("displayId", id)
            addProperty("slot", slot)
            addProperty("width", size.width)
            addProperty("height", size.height)
            addProperty("dpi", size.dpi)
            addProperty("enteredPip", false)
            addProperty("floating", true)
            addProperty("previewMode", "floating")
            addProperty("previewTargetFps", targetFps)
            addProperty("scale", scale)
            addProperty("previewOnly", previewOnly)
            addProperty("collapsed", collapsed)
            addProperty("reusedPreview", reused)
            addProperty("firstFramePending", !drawn)
            addProperty("firstFramePublished", first?.frame != null)
            first?.error?.let { addProperty("framePublishError", it) }
        }

        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == id) hide("VD_DISPLAY_CHANGED")
        }
        override fun onDisplayChanged(displayId: Int) {
            if (sessions[id] === this && displayId == Display.DEFAULT_DISPLAY) window.reposition()
            if (displayId == id) frames?.stream?.independent?.epoch(id)
        }

        override fun onSurfaceTextureAvailable(buffer: SurfaceTexture, w: Int, h: Int) {
            if (sessions[id] !== this) return
            val target = try {
                buffer.setDefaultBufferSize(size.width, size.height)
                Surface(buffer)
            } catch (e: RuntimeException) {
                // Never remove the overlay during a TextureView traversal.
                ui.post { hide("VD_FLOAT_SURFACE_FAILED: " + e.javaClass.simpleName) }
                return
            }
            val owner = "$id:" + UUID.randomUUID()
            texture = buffer
            surface = target
            lease = owner
            worker.execute {
                if (lease != owner) return@execute
                val result = VdHost.attachOwnedSurfaceOnDisplay(target, size.width, size.height, size.dpi, owner, id)
                val success = result.get("ok")?.asBoolean == true &&
                    result.get("result")?.asString?.split(' ')?.getOrNull(1)?.toIntOrNull() == id
                if (success) bound[id] = owner
                ui.post {
                    if (lease != owner || sessions[id] !== this) return@post
                    if (!success) {
                        hide(result.get("error")?.asString ?: "VD_ATTACH_FAILED")
                        return@post
                    }
                    frames = VdFloatingFrames(ui, owner, target, size, id) { snapshot ->
                        first = snapshot
                        opening.complete(receipt(false))
                    }
                    attached = true
                    if (!opened) {
                        opened = true
                        onShown?.invoke(id)
                        onSlotsChanged?.invoke()
                    }
                    if (drawn) reveal()
                    // An idle display may legitimately have no frame yet.
                    ui.postDelayed({
                        if (lease == owner && attached && !opening.done) opening.complete(receipt(false))
                    }, VdSize.HANDOFF_TIMEOUT_MS)
                }
            }
        }

        override fun onSurfaceTextureUpdated(buffer: SurfaceTexture) {
            if (texture !== buffer) return
            if (targetFps > 0 && !collapsed) meter.record(SystemClock.elapsedRealtime(), buffer.timestamp)
            drawn = true
            if (attached) reveal()
        }

        private fun reveal() {
            window.ready()
            frames?.onDrawn()
        }

        override fun onSurfaceTextureSizeChanged(buffer: SurfaceTexture, w: Int, h: Int) {
            if (texture !== buffer) return
            try {
                buffer.setDefaultBufferSize(size.width, size.height)
            } catch (e: RuntimeException) {
                ui.post { if (texture === buffer) hide("VD_FLOAT_SURFACE_FAILED: " + e.javaClass.simpleName) }
            }
        }

        override fun onSurfaceTextureDestroyed(buffer: SurfaceTexture): Boolean {
            if (buffer !== texture) return true
            detach()
            return false // Release only after the producer has switched back to ImageReader.
        }

        private fun detach() {
            val owner = lease ?: return
            cancel()
            lease = null
            attached = false
            drawn = false
            meter.reset()
            first = null
            frames?.close()
            frames = null
            val target = surface
            val buffer = texture
            surface = null
            texture = null
            worker.execute {
                release(id, owner)
                runCatching { target?.release() }
                runCatching { buffer?.release() }
            }
        }

        private fun back() {
            val owner = lease ?: return
            if (!attached) return
            cancel()
            worker.execute { VdHost.keyOwned(owner, id, "back") }
        }

        private fun cancel() {
            val frame = touchFrames.cancel(SystemClock.uptimeMillis()) ?: return
            val owner = lease ?: return
            input.offer(owner, frame.action, id, frame.actionIndex,
                frame.pointerIds, frame.xs, frame.ys, frame.time)
        }

        private fun touch(view: android.view.View, event: MotionEvent) {
            val owner = lease ?: return
            if (previewOnly || !attached || !drawn || sessions[id] !== this) return
            // FLT-04: forward every pointer in the event (ACTION_POINTER_DOWN/UP included).
            val count = event.pointerCount
            if (count < 1 || count > VdTouchQueue.MAX_POINTERS) return cancel()
            val ids = IntArray(count) { event.getPointerId(it) }
            val xs = IntArray(count) {
                VdFloatingLayout.coordinate(event.getX(it), view.width, size.width)
            }
            val top = window.contentTop()
            val ys = IntArray(count) {
                top + VdFloatingLayout.coordinate(event.getY(it), view.height, size.height - top)
            }
            val time = if (event.actionMasked == MotionEvent.ACTION_DOWN) event.downTime else event.eventTime
            for (frame in touchFrames.accept(event.actionMasked, event.actionIndex, ids, xs, ys, time)) {
                input.offer(owner, frame.action, id, frame.actionIndex,
                    frame.pointerIds, frame.xs, frame.ys, frame.time)
            }
        }
    }
}
