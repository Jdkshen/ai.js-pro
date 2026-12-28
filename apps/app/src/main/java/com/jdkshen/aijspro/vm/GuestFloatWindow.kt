package com.jdkshen.aijspro.vm

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.jdkshen.aijspro.R
import com.jdkshen.aijspro.vm.GuestFloatLayout.Point
import com.jdkshen.aijspro.vm.GuestFloatLayout.Size
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs
import kotlin.math.roundToInt

/** One guest overlay per host process. No Activity, local input injection or screen recording. */
object GuestFloatWindow {
    private val ui = Handler(Looper.getMainLooper())
    // A VMOS+ transfer can hold its transport for a long time. Never stall the other backend.
    private val internalWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "guest-float-lite") }
    private val vmosWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "guest-float-vmos") }
    // Attached views already own their panel. Do not pin an obsolete WindowContext.
    @Volatile private var panelRef: java.lang.ref.WeakReference<Panel>? = null
    private var active: Panel?
        get() = panelRef?.get()
        set(value) { panelRef = value?.let { java.lang.ref.WeakReference(it) } }

    @JvmStatic fun isShowing(backend: String) = active?.source?.backend == backend

    @JvmStatic @JvmOverloads
    fun show(context: Context, backend: String, expected: AndroidGuestVm.Target? = null, connectionId: String? = null): Boolean {
        val app = context.applicationContext
        check(Settings.canDrawOverlays(app)) { "请先允许 AI.js Pro 显示悬浮窗" }
        val source = GuestFloatSource(app, backend)
        VmosGuestVm.requireConnection(connectionId, (source.token as? VmosGuestVm.Instance)?.connectionId)
        check(expected == null || source.token == expected) { "当前会话已变化，请刷新后再打开小窗" }
        return onMain {
            if (active?.source?.token != source.token) {
                val panel = Panel(overlayContext(app), source)
                active?.close()
                panel.open()
            }
            true
        }
    }

    @JvmStatic @JvmOverloads
    fun hide(backend: String, expected: AndroidGuestVm.Target? = null, connectionId: String? = null): Boolean = onMain {
        active?.takeIf { it.source.backend == backend }?.let { panel ->
            VmosGuestVm.requireConnection(connectionId, (panel.source.token as? VmosGuestVm.Instance)?.connectionId)
            check(expected == null || panel.source.token == expected) { "当前小窗已切换至其他会话" }
            panel.close()
        }
        !isShowing(backend)
    }

    // Only attach/detach runs here. Never wait for ADB, provider IPC or a worker under a UI lock.
    private fun onMain(block: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask { block() }
        check(ui.post(task)) { "无法切换到界面线程" }
        return try {
            task.get(5, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            throw IllegalStateException("小窗操作超时，请检查当前状态", e)
        } finally {
            task.cancel(false)
            ui.removeCallbacks(task)
        }
    }

    private fun overlayContext(app: Context): Context {
        if (Build.VERSION.SDK_INT < 30) return app
        val display = checkNotNull(app.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)) { "未找到手机屏幕" }
        return app.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private class Panel(val context: Context, val source: GuestFloatSource) {
        private val manager = context.getSystemService(WindowManager::class.java)
        private val power = context.getSystemService(PowerManager::class.java)
        private val bar = dp(44)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            title = "AI.js Pro 虚拟机小窗"
        }
        private val root = object : LinearLayout(context) {
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                post { if (active === this@Panel) updateBounds() }
            }

            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                if (active === this@Panel) close(detached = true)
            }
        }
        private val screen = ImageView(context)
        private val note = TextView(context)
        private val refresh = Runnable { pump() }
        private var expanded = false
        private var original = Size(4, 3)
        private var inFlight = false
        private var waiting: (() -> Unit)? = null
        private var failedFrames = 0
        private var idleFrames = 0

        fun open() {
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(0xff222331.toInt())
            }
            fun icon(drawable: Int, label: String, color: Int = 0xffe5e6f7.toInt(), click: (() -> Unit)? = null) =
                ImageButton(context).apply {
                    contentDescription = label
                    tooltipText = label
                    background = RippleDrawable(ColorStateList.valueOf(0x36ffffff), null, null)
                    setImageResource(drawable)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(11), dp(11), dp(11), dp(11))
                    setColorFilter(color)
                    if (click != null) setOnClickListener { if (active === this@Panel) click() }
                    header.addView(this, LinearLayout.LayoutParams(0, bar, 1f))
                }
            val name = if (source.backend == "internal") "Android" else "VMOS+"
            val grip = icon(R.drawable.ic_drag_handle_black_48dp, "拖动 $name 小窗", 0xff95dcff.toInt())
            grip.tooltipText = null
            grip.setOnTouchListener(dragListener())
            icon(R.drawable.ic_arrow_back_black_48dp, "返回") { send { source.navigation(false, it) } }
            icon(R.drawable.ic_home_black_48dp, "主页") { send { source.navigation(true, it) } }
            icon(R.drawable.ic_fullscreen_black_48dp, "放大小窗").setOnClickListener { view ->
                expanded = !expanded
                (view as ImageButton).setImageResource(if (expanded) R.drawable.ic_fullscreen_exit_black_48dp
                    else R.drawable.ic_fullscreen_black_48dp)
                view.contentDescription = if (expanded) "缩小小窗" else "放大小窗"
                view.tooltipText = view.contentDescription
                updateBounds()
            }
            icon(R.drawable.ic_close_black_48dp, "关闭小窗，保持虚拟机运行", 0xffffbbb7.toInt()) { close() }
            screen.contentDescription = context.getString(R.string.host_guest_screen, name)
            screen.scaleType = ImageView.ScaleType.FIT_XY
            screen.setOnTouchListener(touchListener())
            note.text = context.getString(R.string.host_guest_loading, name)
            note.gravity = Gravity.CENTER
            note.textSize = 13f
            note.setTextColor(0xffdcdef5.toInt())
            val content = FrameLayout(context)
            content.addView(screen, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))
            content.addView(note, FrameLayout.LayoutParams(-1, -1))
            root.apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(0xff10111a.toInt())
                    cornerRadius = dp(16).toFloat()
                }
                clipToOutline = true
                elevation = dp(8).toFloat()
                addView(header, LinearLayout.LayoutParams(-1, bar))
                addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            updateBounds(initial = true)
            manager.addView(root, params)
            active = this
            pump()
        }

        fun close(detached: Boolean = false) {
            if (active !== this) return
            active = null
            waiting = null
            ui.removeCallbacks(refresh)
            screen.setImageDrawable(null)
            if (!detached) runCatching { manager.removeViewImmediate(root) }
        }

        private fun dp(amount: Int) = (context.resources.displayMetrics.density * amount).roundToInt()

        @Suppress("DEPRECATION")
        private fun available(): Size {
            if (Build.VERSION.SDK_INT >= 30) {
                val metrics = manager.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                return Size(metrics.bounds.width() - insets.left - insets.right,
                    metrics.bounds.height() - insets.top - insets.bottom)
            }
            val out = android.graphics.Point()
            manager.defaultDisplay.getSize(out)
            return Size(out.x, out.y)
        }

        private fun updateBounds(initial: Boolean = false) {
            val area = available()
            if (area.width <= 0 || area.height <= bar) {
                if (initial) error("没有足够的空间显示小窗")
                close()
                return
            }
            val fitted = GuestFloatLayout.preset(area, bar, original, expanded)
            val x = if (initial) area.width - dp(12) - fitted.outer.width else params.x
            val y = if (initial) area.height / 6 else params.y
            params.width = fitted.outer.width
            params.height = fitted.outer.height
            screen.layoutParams = FrameLayout.LayoutParams(fitted.image.width, fitted.image.height, Gravity.CENTER)
            move(area, x, y, !initial)
        }

        private fun move(area: Size, x: Int, y: Int, apply: Boolean) {
            val position = GuestFloatLayout.clamp(area, Size(params.width, params.height), x, y)
            params.x = position.x
            params.y = position.y
            if (apply && active === this) {
                try {
                    manager.updateViewLayout(root, params)
                } catch (_: RuntimeException) {
                    close()
                }
            }
        }

        private fun dragListener(): View.OnTouchListener {
            var startX = 0f
            var startY = 0f
            var area = available()
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX - params.x
                        startY = event.rawY - params.y
                        area = available()
                    }
                    MotionEvent.ACTION_MOVE -> move(area, (event.rawX - startX).roundToInt(),
                        (event.rawY - startY).roundToInt(), true)
                }
                true
            }
        }

        private fun touchListener(): View.OnTouchListener {
            var from: Point? = null
            var touchX = 0f
            var touchY = 0f
            var startSize = original
            return View.OnTouchListener { view, event ->
                fun hit() = GuestFloatLayout.hit(Size(view.width, view.height), original, event.x, event.y)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        touchX = event.x
                        touchY = event.y
                        startSize = original
                        from = if (screen.drawable != null) hit() else null
                    }
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> from = null
                    MotionEvent.ACTION_UP -> {
                        val start = from
                        from = null
                        val end = hit()
                        if (start != null && end != null && screen.drawable != null && startSize == original) {
                            val swipe = abs(event.x - touchX) > slop || abs(event.y - touchY) > slop
                            send { source.touch(start, if (swipe) end else start, it) }
                        }
                    }
                }
                true
            }
        }

        private fun send(action: (() -> Boolean) -> Unit) {
            if (active !== this || waiting != null) return
            val expires = SystemClock.elapsedRealtime() + 2500
            val valid = { active === this && SystemClock.elapsedRealtime() <= expires }
            waiting = { if (valid()) action(valid) }
            pump()
        }

        // A tap can queue behind one capture. Never replay an input after a timeout.
        private fun pump() {
            ui.removeCallbacks(refresh)
            if (active !== this || inFlight) return
            inFlight = true
            val started = SystemClock.uptimeMillis()
            val action = waiting
            waiting = null
            val worker = if (source.backend == "internal") internalWorker else vmosWorker
            worker.execute {
                if (active !== this) return@execute
                var failure: Exception? = null
                val reading = action == null && power.isInteractive
                val frame = try {
                    if (action != null) {
                        action()
                        null
                    } else if (reading) source.capture() else null
                } catch (e: Exception) {
                    failure = e
                    null
                }
                // v4 validates instance and session while serving each preview request.
                // A successful response already confirms the source, including unchanged frames.
                val connected = (source.incremental && reading && failure == null) || source.connected()
                ui.post {
                    if (active !== this) return@post
                    inFlight = false
                    if (!connected) {
                        close()
                        return@post
                    }
                    if (failure != null) {
                        if (action == null) {
                            waiting = null
                            screen.setImageDrawable(null)
                            note.visibility = View.VISIBLE
                            note.text = "正在重新获取画面…"
                            if (++failedFrames >= 3) {
                                close()
                                Toast.makeText(context, "虚拟机画面不可用，小窗已关闭", Toast.LENGTH_SHORT).show()
                                return@post
                            }
                        } else Toast.makeText(context, "操作未确认，请核对画面", Toast.LENGTH_SHORT).show()
                    } else if (frame != null) {
                        failedFrames = 0
                        if (original != frame.original) {
                            original = frame.original
                            waiting = null
                            updateBounds()
                        }
                        screen.setImageBitmap(frame.bitmap)
                        note.visibility = View.GONE
                    }
                    if (action != null || frame != null) idleFrames = 0
                    else if (source.incremental && reading) idleFrames = minOf(6, idleFrames + 1)
                    if (waiting != null) pump()
                    else if (active === this) ui.postDelayed(refresh, when {
                        action != null -> if (source.incremental) 12L else 100L
                        source.incremental && reading && failure == null -> when {
                            idleFrames < 3 -> (50L - (SystemClock.uptimeMillis() - started)).coerceAtLeast(1L)
                            idleFrames < 6 -> 140L
                            else -> 500L
                        }
                        frame == null -> 1600L
                        else -> 540L
                    })
                }
            }
        }
    }
}
