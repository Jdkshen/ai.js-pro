package com.jdkshen.aijspro.vd

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/** Changing the overlay bounds only changes the TextureView presentation, never its content resolution. */
@SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
internal class VdFloatingWindow(
    context: Context, private val displayId: Int, private val size: VdSize, initial: VdFloatingLayout.Placement,
    listener: TextureView.SurfaceTextureListener, touch: (View, MotionEvent) -> Unit,
    private val cancelTouch: () -> Unit, back: () -> Unit,
    private val onCollapsedChanged: (Boolean) -> Unit, private val lost: () -> Unit, private val closePreview: () -> Unit,
    private val neighbours: () -> List<VdFloatingLayout>,
    private val slot: Int, pacePreview: Boolean
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density get() = root.resources.displayMetrics.density
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Keep the non-focusable system overlay behind the IME, like the embedded preview.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        title = "AI.js Pro 虚拟屏$slot"
        gravity = Gravity.TOP or Gravity.LEFT
        windowAnimations = 0
        @Suppress("DEPRECATION")
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    }
    private val root: FrameLayout = object : FrameLayout(context) {
        private var swallowTransition = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // A new press takes over at the current position, including taps on
            // child controls. Never move the window under an active finger.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                discardMotion()
                touching = true
                // A second tap during enlargement still belongs to the host. Completing
                // the animation changes the mode before child hit rectangles are laid out.
                swallowTransition = transitionEnd != null
                finishTransition()
                if (embedded != null && parent != null && !placement.collapsed) bringToFront()
            }
            val handled = swallowTransition || super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touching = false
                swallowTransition = false
                dock()
            }
            return handled
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            post { if (visible) { hideMenu(); updateControls(); reposition() } }
        }
        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            // System removed the overlay, e.g. when permission was revoked.
            if (visible) lost()
        }
    }
    private val previewBackground = GradientDrawable()
    private val rim = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
    private val handle = Handle(context, slot)
    private val bottom = Handle(context, slot, lower = true)
    private val tab = GradientDrawable()
    private val menuShade = FrameLayout(context).apply { visibility = View.GONE }
    private val menu = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val menuButtons = mutableListOf<Icon>()
    private val autoHide = Runnable { hideMenu() }
    private var restoreScale = .70f
    private var transitionEnd: VdFloatingLayout.Placement? = null
    private val compactBackground = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(57, 71, 110), Color.rgb(26, 31, 55))
    ).apply { shape = GradientDrawable.OVAL }
    private val bubble = Bubble(context, slot)
    private val backButton = Icon(context, Tool.BACK)
    private val cropButton = Icon(context, Tool.CROP).apply { visibility = View.GONE }
    private var cropTop = false
    private var statusBarPx = 0
    private var touching = false
    private var queuedMotion: Runnable? = null
    private fun discardMotion() {
        queuedMotion?.let { root.removeCallbacks(it) }
        queuedMotion = null
    }
    private val scriptsButton = Icon(context, Tool.SCRIPTS).apply { visibility = View.GONE }
    private val scriptList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    // Above the texture, never above the toolbar. Eat taps in empty space to protect the app underneath.
    private val panel = android.widget.ScrollView(context).apply {
        setBackgroundColor(Color.rgb(25, 30, 42))
        isClickable = true
        visibility = View.GONE
        addView(scriptList)
    }
    private var scriptsOpen = false
    private val toolbar = FrameLayout(context)
    private val corners = listOf(Handle(context, slot, lower = true, side = -1),
        Handle(context, slot, lower = true, side = 1))
    // Keep TextureView and its producer at guest resolution, independent of the
    // size of the local viewport. Moving a corner never resizes a SurfaceTexture.
    private val texture = (if (pacePreview) VdGameTexture(context) else TextureView(context)).apply {
        pivotX = 0f
        pivotY = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val screen = FrameLayout(context).apply {
        isMotionEventSplittingEnabled = false
        clipChildren = true
        addView(texture, FrameLayout.LayoutParams(size.width, size.height, Gravity.TOP or Gravity.LEFT))
    }
    private val loading = TextView(context)
    private val bounds = Point()
    private var embedded: FrameLayout? = null
    private var offsetX = 0
    private var offsetY = 0
    // Inset changes do not necessarily resize an edge-to-edge Flutter activity.
    // Observe the root without consuming the host's insets or taking keyboard focus.
    private val visibleArea = Rect()
    private var imeTop = 0
    private val imeObserver = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        if (visible) {
            val top = keyboardTop()
            if (top != imeTop) {
                imeTop = top
                if (transitionEnd != null) finishTransition()
                root.removeCallbacks(adjustBounds)
                root.postOnAnimation(adjustBounds)
            }
        }
    }
    private val adjustBounds = Runnable { if (visible) reposition() }
    private val onResize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        // Wait until the activity finishes layout before resizing its child.
        if (visible) {
            root.removeCallbacks(adjustBounds)
            root.postOnAnimation(adjustBounds)
        }
    }
    private var visible = false
    private var geometry: VdFloatingLayout? = null
    private var docking: ValueAnimator? = null
    @Volatile var placement = initial
        private set

    init {
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        if (Build.VERSION.SDK_INT >= 29) {
            root.addOnLayoutChangeListener { view, _, _, _, _, oldLeft, oldTop, oldRight, oldBottom ->
                if (view.width == oldRight - oldLeft && view.height == oldBottom - oldTop) return@addOnLayoutChangeListener
                val edge = (density * 25).toInt().coerceAtMost(view.height)
                view.systemGestureExclusionRects = if (placement.previewOnly) {
                    listOf(Rect(0, 0, view.width, view.height))
                } else listOf(Rect(0, 0, view.width, edge), Rect(0, view.height - edge, view.width, view.height))
            }
        }
        root.clipToOutline = true
        // A guest gesture and a window gesture must never share pointers.
        root.isMotionEventSplittingEnabled = false
        toolbar.isMotionEventSplittingEnabled = false
        gestures(root, previewBody = true)
        texture.surfaceTextureListener = listener
        gestures(screen, previewBody = true) { event -> touch(screen, event) }
        root.addView(screen, FrameLayout.LayoutParams(1, 1, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        loading.setBackgroundColor(Color.rgb(25, 30, 42))
        loading.setTextColor(Color.rgb(203, 215, 235))
        loading.textSize = 12f
        loading.text = "连接中…"
        loading.gravity = Gravity.CENTER
        root.addView(loading, FrameLayout.LayoutParams(-1, -1))
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        gestures(handle)
        handle.setOnClickListener {
            if (scriptsOpen) {
                scriptsOpen = false
                refreshScripts()
            } else showMenu()
        }
        toolbar.addView(handle, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, 1))
        gestures(bottom, side = 0)
        bottom.setOnClickListener { shrink() }
        root.addView(bottom, FrameLayout.LayoutParams(-1, 1, Gravity.BOTTOM))
        corners.forEach { corner ->
            gestures(corner, side = corner.side)
            corner.setOnClickListener { toggleSize() }
            root.addView(corner, FrameLayout.LayoutParams(dp(30), dp(24),
                Gravity.BOTTOM or (if (corner.side < 0) Gravity.LEFT else Gravity.RIGHT)))
        }
        root.addView(menuShade, FrameLayout.LayoutParams(-1, -1))
        menuShade.setOnClickListener { hideMenu() }
        menu.isClickable = true
        menuShade.addView(menu, FrameLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(5)
            rightMargin = leftMargin
            topMargin = dp(6)
        })
        for (action in Tool.entries) {
            val button = when (action) {
                Tool.BACK -> backButton
                Tool.CROP -> cropButton
                Tool.SCRIPTS -> scriptsButton
                else -> Icon(context, action)
            }
            button.setOnClickListener {
                hideMenu()
                when (action) {
                    Tool.BACK -> back()
                    Tool.CROP -> if (geometry?.canCrop == true) {
                        cropTop = !cropTop
                        layout(placement)
                    }
                    Tool.SCRIPTS -> {
                        cancelTouch()
                        scriptsOpen = true
                        refreshScripts()
                    }
                    Tool.MINIMIZE -> layout(placement.minimize().dock())
                    Tool.SMALL -> shrink()
                    Tool.SCALE -> toggleSize()
                    Tool.CLOSE -> closePreview()
                }
            }
            menuButtons += button
        }
        bubble.setOnClickListener { if (placement.collapsed) layout(expandPreview(placement.expand())) }
        gestures(bubble)
        root.addView(bubble, FrameLayout.LayoutParams(-1, -1))
        updateControls()
    }

    private fun dp(value: Int) = (value * density + .5f).toInt()

    private fun showMenu() {
        if (placement.previewOnly || !visible) return
        cancelTouch()
        val buttons = menuButtons.filter { it.visibility == View.VISIBLE }
        val columns = ((root.width - dp(10)) / dp(35)).coerceAtLeast(3)
        val rows = (buttons.size + columns - 1) / columns
        val perRow = (buttons.size + rows - 1) / rows
        val rowHeight = ((root.height - dp(12)) / rows).coerceIn(dp(24), dp(44))
        menu.removeAllViews()
        for (group in buttons.chunked(perRow)) {
            val row = LinearLayout(root.context)
            menu.addView(row, LinearLayout.LayoutParams(-1, rowHeight))
            for (button in group) {
                (button.parent as? LinearLayout)?.removeView(button)
                row.addView(button, LinearLayout.LayoutParams(0, -1, 1f))
            }
        }
        menu.background = GradientDrawable().apply {
            cornerRadius = dp(if (rows == 1) 22 else 17).toFloat()
            setColor(0xfa212226.toInt())
            setStroke(dp(1), 0x20ffffff)
        }
        menu.elevation = dp(4).toFloat()
        menuShade.visibility = View.VISIBLE
        menu.alpha = 0f
        menu.translationY = -dp(6).toFloat()
        menu.animate().alpha(1f).translationY(0f).setDuration(135).start()
        menuShade.removeCallbacks(autoHide)
        menuShade.postDelayed(autoHide, 4500)
    }

    private fun hideMenu() {
        menuShade.removeCallbacks(autoHide)
        menuShade.visibility = View.GONE
        menu.animate().cancel()
    }

    // Leave the TextureView attached for PixelCopy, including on a paused comparison.
    // Translating this child outside its clipped activity parent also removes it from hit testing.
    fun comparePage(comparing: Boolean) {
        val covered = comparing && embedded != null
        root.translationX = if (covered) -(bounds.x + offsetX + 1).toFloat() else 0f
        root.importantForAccessibility = if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (covered) cancelGesture()
    }

    fun canFloatOutsideApp() = android.provider.Settings.canDrawOverlays(root.context)

    fun visibleFrame(): VdFloatingLayout? = if (visible && root.translationX == 0f) geometry else null

    val hostOrder: Int get() = embedded?.indexOfChild(root) ?: -1
    val inspectionView: View get() = screen

    /** Source pixels, not the scaled view's inset. Read on the same UI tick as inspectionBounds. */
    fun contentTop(): Int = geometry?.contentTop ?: 0

    fun inspectionBounds(): Rect? {
        val fit = geometry ?: return null
        if (!visible || placement.collapsed || scriptsOpen || menuShade.isShown || touching || docking?.isRunning == true ||
            root.translationX != 0f || loading.visibility != View.GONE || !screen.isShown ||
            !texture.isAvailable || root.windowVisibility != View.VISIBLE || root.isLayoutRequested ||
            screen.width != fit.contentWidth || screen.height != fit.contentHeight) return null
        val xy = IntArray(2)
        screen.getLocationOnScreen(xy)
        return Rect(xy[0], xy[1], xy[0] + screen.width, xy[1] + screen.height)
    }

    fun show(parent: FrameLayout?) {
        if (visible && parent === embedded) return
        dismiss()
        embedded = parent
        comparePage(false)
        loading.visibility = View.VISIBLE
        geometry = null
        reposition()
        if (parent == null) {
            wm.addView(root, params)
        } else {
            parent.addView(root, localLayout())
            parent.addOnLayoutChangeListener(onResize)
        }
        visible = true
        root.viewTreeObserver.addOnGlobalLayoutListener(imeObserver)
        refreshScripts()
    }

    private fun localLayout() = FrameLayout.LayoutParams(
        params.width, params.height, Gravity.TOP or Gravity.LEFT
    ).apply {
        leftMargin = params.x + offsetX
        topMargin = params.y + offsetY
    }

    fun dismiss() {
        if (!visible) return
        discardMotion()
        visible = false
        touching = false
        scriptsOpen = false
        panel.visibility = View.GONE
        hideMenu()
        finishTransition()
        if (placement.previewOnly) placement = placement.dock()
        root.removeCallbacks(adjustBounds)
        root.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(imeObserver)
        imeTop = 0
        val parent = embedded
        embedded = null
        if (parent != null) {
            parent.removeOnLayoutChangeListener(onResize)
            parent.removeView(root)
        } else runCatching { wm.removeViewImmediate(root) }
    }

    private fun stopDock() {
        docking?.cancel()
        docking = null
        transitionEnd = null
    }

    private fun finishTransition() {
        val pending = transitionEnd
        stopDock()
        if (pending != null) layout(pending)
    }

    private fun expandPreview(next: VdFloatingLayout.Placement): VdFloatingLayout.Placement {
        if (!placement.previewOnly || next.previewOnly) return next
        // WindowManager overlays have independent z-order. Do not reattach their surfaces
        // to bring a window forward: put the expanded controls clear of its neighbours.
        return fitted(next).avoidWindows(next, neighbours())
    }

    private fun toggleSize() {
        val target = if (placement.scale >= .90f) restoreScale.takeIf { it < .90f } ?: .70f else {
            restoreScale = placement.scale
            VdFloatingLayout.MAX_SCALE
        }
        animateTo(placement.copy(scale = target))
    }

    private fun shrink() {
        restoreScale = placement.scale
        animateTo(placement.select("small").dock())
    }

    private fun animateTo(target: VdFloatingLayout.Placement) {
        stopDock()
        if (placement == target) return
        val start = positioned(placement)
        val end = positioned(target)
        val from = geometry ?: return
        val to = fitted(target).aboveKeyboard(imeTop, scriptsOpen)
        transitionEnd = target
        docking = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 215L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val f = animator.animatedValue as Float
                fun between(a: Float, b: Float) = a + (b - a) * f
                if (f >= 1f) {
                    transitionEnd = null
                    layout(target)
                } else layout(end.copy(
                    tiled = false,
                    scale = between(start.scale, end.scale),
                    horizontal = between(start.horizontal, end.horizontal),
                    vertical = between(start.vertical, end.vertical)), from.interpolate(to, f))
            }
            start()
        }
    }

    private fun dock() {
        if (!visible || !placement.previewOnly || transitionEnd != null || placement.horizontal == 0f || placement.horizontal == 1f) return
        val target = placement.dock()
        if (target == placement) return
        stopDock()
        // Move only the local window. Keep its touch area in step with the
        // animation and leave the display surface, guest size and input alone.
        docking = ValueAnimator.ofFloat(placement.horizontal, target.horizontal).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                layout(placement.copy(horizontal = animation.animatedValue as Float))
            }
            start()
        }
    }

    fun ready() {
        if (loading.visibility != View.GONE) loading.visibility = View.GONE
    }

    /** Keyboard boundary in the same coordinates as fit(). A resized parent
     * already excludes some or all of the keyboard, so never subtract it twice. */
    @Suppress("DEPRECATION")
    private fun keyboardTop(): Int {
        val parent = embedded
        if (parent == null) {
            // A small overlay gets window-relative insets. Use the visible display frame
            // instead, or moving the toolbar above the IME could make the reported inset vanish.
            if (!root.isAttachedToWindow) return 0
            root.getWindowVisibleDisplayFrame(visibleArea)
            val height = visibleArea.height()
            return if (height in 1 until bounds.y) height else 0
        }
        val insets = parent.rootWindowInsets ?: return 0
        val ime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.ime()).bottom
        } else insets.systemWindowInsetBottom.takeIf { it > insets.stableInsetBottom } ?: 0
        if (ime <= 0) return 0
        val position = IntArray(2)
        parent.getLocationInWindow(position)
        return (parent.rootView.height - position[1] - offsetY - ime).coerceAtLeast(1)
    }

    @Suppress("DEPRECATION")
    fun reposition() {
        val parent = embedded
        val left = offsetX
        val top = offsetY
        val oldBoundsX = bounds.x
        val oldBoundsY = bounds.y
        offsetX = 0
        offsetY = 0
        if (parent != null && parent.width > 0 && parent.height > 0) {
            // Keep a stable base rectangle. Apply the keyboard constraint separately.
            val insets = parent.rootWindowInsets
            val position = IntArray(2)
            parent.getLocationInWindow(position)
            val stable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && insets != null) {
                val bars = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                android.graphics.Rect(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                android.graphics.Rect(insets?.stableInsetLeft ?: 0, insets?.stableInsetTop ?: 0,
                    insets?.stableInsetRight ?: 0, insets?.stableInsetBottom ?: 0)
            }
            offsetX = (stable.left - position[0]).coerceAtLeast(0)
            statusBarPx = stable.top
            offsetY = (stable.top - position[1]).coerceAtLeast(0)
            val right = min(parent.width, parent.rootView.width - position[0] - stable.right)
            val bottom = min(parent.height, parent.rootView.height - position[1] - stable.bottom)
            bounds.set((right - offsetX).coerceAtLeast(1), (bottom - offsetY).coerceAtLeast(1))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            statusBarPx = insets.top
            bounds.set(metrics.bounds.width() - insets.left - insets.right,
                metrics.bounds.height() - insets.top - insets.bottom)
        } else {
            wm.defaultDisplay.getSize(bounds)
            statusBarPx = root.rootWindowInsets?.stableInsetTop ?: 0
        }
        if (oldBoundsX != bounds.x || oldBoundsY != bounds.y || left != offsetX || top != offsetY) {
            if (touching) cancelGesture()
            finishTransition()
            geometry = null
        }
        if (root.translationX < 0f) comparePage(true)
        imeTop = keyboardTop()
        layout(placement)
    }

    fun refreshScripts() {
        if (!visible) return
        val tasks = VdScriptTasks.list(displayId)
        scriptsButton.visibility = if (tasks.isEmpty()) View.GONE else View.VISIBLE
        if (tasks.isEmpty() || placement.previewOnly) scriptsOpen = false
        handle.scriptsOpen = scriptsOpen
        bottom.visibility = if (scriptsOpen || placement.previewOnly) View.GONE else View.VISIBLE
        corners.forEach { it.visibility = bottom.visibility }
        if (menuShade.isShown) hideMenu()
        panel.visibility = if (scriptsOpen) View.VISIBLE else View.GONE
        scriptsButton.contentDescription = if (scriptsOpen) "返回虚拟屏画面" else Tool.SCRIPTS.label
        scriptList.removeAllViews()
        layout(placement)
        if (!scriptsOpen) return
        fun label(value: String, shade: Int, size: Float) = TextView(root.context).apply {
            setTextColor(shade)
            text = value
            textSize = size
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val inset = (density * 8).toInt()
        val heading = label("屏$slot · 运行中 " + tasks.size, Color.WHITE, 13f)
        heading.setPadding(inset, inset, inset, 0)
        scriptList.addView(heading)
        for (task in tasks) {
            val row = LinearLayout(root.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(inset, inset, inset, inset)
            }
            row.addView(label(task.name, Color.WHITE, 13f))
            val at = android.text.format.DateFormat.format("HH:mm:ss", task.startedAt)
            row.addView(label(task.engine + " · " + at, 0xffb8c6d8.toInt(), 11f))
            val stop = label(if (task.stopping) "正在停止" else "停止脚本", 0xffffb7b2.toInt(), 13f)
            stop.gravity = Gravity.CENTER
            stop.minHeight = (40 * density).toInt()
            stop.contentDescription = "停止 " + task.name + " " + task.engine
            stop.background = GradientDrawable().apply {
                setColor(0xff482e38.toInt())
                cornerRadius = inset.toFloat()
            }
            stop.isEnabled = !task.stopping
            stop.setOnClickListener {
                stop.isEnabled = false
                stop.text = "正在停止"
                // The stop may cross Binder. Recheck ownership on the worker, never on touch-down.
                java.util.concurrent.ForkJoinPool.commonPool().execute {
                    val error = VdScriptTasks.request(displayId, task.id)
                    root.post {
                        if (!visible || !scriptsOpen) return@post
                        if (error != null && stop.isAttachedToWindow) {
                            stop.text = "未停止，点此重试"
                            stop.isEnabled = true
                        } else refreshScripts()
                    }
                }
            }
            row.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = inset / 2 })
            scriptList.addView(row)
        }
    }

    private fun updateControls() {
        val locked = placement.previewOnly
        val compact = placement.collapsed
        (texture as? VdGameTexture)?.setIconMode(compact)
        if (locked) {
            hideMenu()
            panel.visibility = View.GONE
            scriptsOpen = false
            handle.scriptsOpen = false
            scriptsButton.contentDescription = Tool.SCRIPTS.label
        }
        val radius = dp(if (locked) 14 else 18).toFloat()
        val dark = handle.dark
        previewBackground.cornerRadius = radius
        previewBackground.setColor(when {
            locked -> 0xff20222a.toInt()
            dark -> 0xff26272c.toInt()
            else -> 0xfffafafd.toInt()
        })
        val outside = if (placement.horizontal < .5f) 0f else radius
        val inside = radius - outside
        tab.cornerRadii = floatArrayOf(outside, outside, inside, inside, inside, inside, outside, outside)
        tab.setColor(0xff242631.toInt())
        bubble.tabSide = when {
            !placement.tucked -> 0
            placement.horizontal < .5f -> -1
            else -> 1
        }
        root.background = when {
            placement.tucked -> tab
            compact -> compactBackground
            else -> previewBackground
        }
        rim.cornerRadius = radius
        rim.setStroke(dp(if (locked) 3 else 1), if (locked) 0xe623242c.toInt() else 0x23000000)
        root.foreground = if (compact) null else rim
        root.invalidateOutline()
        toolbar.visibility = if (locked) View.GONE else View.VISIBLE
        bottom.visibility = if (locked || scriptsOpen) View.GONE else View.VISIBLE
        corners.forEach { it.visibility = bottom.visibility }
        bubble.visibility = if (compact) View.VISIBLE else View.GONE
        screen.importantForAccessibility = if (compact) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        screen.contentDescription = if (locked) "虚拟屏$slot 预览，轻点放大，按住拖动，拖底角缩放" else "虚拟屏$slot 画面"
    }

    private fun cancelGesture() {
        discardMotion()
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { root.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        stopDock()
        cancelTouch()
        hideMenu()
    }

    fun focusWindow(): Boolean {
        if (embedded == null || !visible) return false
        cancelGesture()
        root.bringToFront()
        val restored = placement.expand()
        val target = if (restored.previewOnly) restored.copy(scale = restoreScale) else restored
        val next = expandPreview(target)
        if (placement.collapsed || placement == next) return layout(next)
        animateTo(next)
        return visible
    }

    fun select(mode: String) {
        if (!visible) return
        cancelGesture()
        if (mode == "small" && !placement.previewOnly) restoreScale = placement.scale
        layout(expandPreview(placement.select(mode)))
    }

    fun tile(): Boolean {
        if (!visible) return false
        // Cancel the local gesture too: a late MOVE or UP must not reapply the old drag,
        // resize the column or click a hidden script action after the reset.
        cancelGesture()
        restoreScale = .70f
        cropTop = false
        scriptsOpen = false
        panel.visibility = View.GONE
        scriptsButton.contentDescription = Tool.SCRIPTS.label
        return layout(VdFloatingLayout.initial(slot))
    }

    // Only the main page needs space for selectors above the tiled windows.
    // The preview activity already has a separate header outside its viewport.
    private fun positioned(next: VdFloatingLayout.Placement) =
        if (next.tiled && embedded?.id == android.R.id.content) next.copy(vertical = 1f) else next

    private fun fitted(next: VdFloatingLayout.Placement) =
        VdFloatingLayout.fit(bounds.x, bounds.y, density, size, positioned(next), imeTop, cropTop, statusBarPx)

    private fun layout(next: VdFloatingLayout.Placement, frame: VdFloatingLayout? = null): Boolean {
        val collapseChanged = placement.collapsed != next.collapsed
        val modeChanged = collapseChanged || placement.previewOnly != next.previewOnly ||
            placement.tucked != next.tucked || (next.tucked && (placement.horizontal < .5f) != (next.horizontal < .5f))
        if (modeChanged && !next.previewOnly && visible && embedded != null) root.bringToFront()
        if (collapseChanged || placement.scale != next.scale) cancelTouch()
        placement = next
        if (modeChanged) updateControls()
        val fit = frame ?: fitted(next).aboveKeyboard(imeTop, scriptsOpen)
        cropButton.visibility = if (fit.canCrop && !scriptsOpen) View.VISIBLE else View.GONE
        if (fit == geometry) return visible
        if (fit.contentTop != geometry?.contentTop) {
            cancelTouch()
            cropButton.isSelected = fit.contentTop > 0
            cropButton.contentDescription = if (cropButton.isSelected) "还原顶部画面" else Tool.CROP.label
        }
        if (fit.contentWidth != geometry?.contentWidth || fit.contentHeight != geometry?.contentHeight ||
            fit.contentTop != geometry?.contentTop) {
            // Keep the same source rectangle for drawing, inspection and touch.
            texture.scaleX = fit.contentWidth.toFloat() / size.width
            texture.scaleY = fit.contentHeight.toFloat() / (size.height - fit.contentTop)
            texture.translationY = -fit.contentTop * texture.scaleY
        }
        if (fit.barHeight != geometry?.barHeight) {
            toolbar.layoutParams = FrameLayout.LayoutParams(-1, fit.headerHeight)
            bottom.layoutParams = FrameLayout.LayoutParams(-1, fit.footerHeight, Gravity.BOTTOM)
            panel.layoutParams = FrameLayout.LayoutParams(-1, -1).apply { topMargin = fit.headerHeight }
            loading.layoutParams = FrameLayout.LayoutParams(-1, -1).apply { topMargin = fit.headerHeight }
        }
        if (fit.contentWidth != geometry?.contentWidth || fit.contentHeight != geometry?.contentHeight ||
            fit.footerHeight != geometry?.footerHeight) {
            val lp = (screen.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(0, 0)
            lp.width = fit.contentWidth
            lp.height = fit.contentHeight
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lp.bottomMargin = fit.footerHeight
            screen.layoutParams = lp
        }
        val sameBounds = geometry != null && params.width == fit.width && params.height == fit.height
        geometry = fit
        params.width = fit.width
        params.height = fit.height
        params.x = fit.x
        params.y = fit.y
        if (visible) {
            try {
                when {
                    embedded == null -> wm.updateViewLayout(root, params)
                    sameBounds && !root.isLayoutRequested && root.width == fit.width && root.height == fit.height -> {
                        // Preserve the new origin on subsequent parent layouts, without
                        // requesting a measure of the entire Flutter host on every MOVE.
                        val lp = root.layoutParams as FrameLayout.LayoutParams
                        lp.leftMargin = fit.x + offsetX
                        lp.topMargin = fit.y + offsetY
                        root.offsetLeftAndRight(lp.leftMargin - root.left)
                        root.offsetTopAndBottom(lp.topMargin - root.top)
                    }
                    else -> root.layoutParams = localLayout()
                }
            } catch (_: RuntimeException) {
                lost()
                return false
            }
            if (collapseChanged) onCollapsedChanged(next.collapsed)
        }
        return visible
    }

    private fun gestures(
        view: View, side: Int? = null, previewBody: Boolean = false,
        forward: ((MotionEvent) -> Unit)? = null
    ) {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        var start = placement
        var origin: VdFloatingLayout? = null
        var startX = 0f
        var startY = 0f
        var moved = false
        var routeToScreen = false
        var latestX = 0f
        var latestY = 0f
        var activeSide = side
        var track: VdFloatingLayout.ResizeTrack? = null

        fun applyMotion(from: VdFloatingLayout, dx: Float, dy: Float, released: Boolean) {
            val side = activeSide
            if (side != null) {
                val path = track ?: return
                val edge = min(bounds.x, bounds.y).coerceAtLeast(1)
                val width = path.widthAt(dx, dy)
                val next = start.resize(width - start.scale * edge, edge, density, released)
                val span = path.floor.contentWidth - path.mini.contentWidth
                val fit = if (!released && span > 0 && width < path.floor.contentWidth) {
                    path.mini.interpolate(path.floor, (width - path.mini.contentWidth) / span)
                } else fitted(next)
                val anchored = from.anchorResize(next, fit, side)
                if (released && next.previewOnly) {
                    if (!start.previewOnly) restoreScale = start.scale
                    animateTo(anchored.dock())
                } else layout(anchored, fit.at(anchored).aboveKeyboard(imeTop, scriptsOpen))
            } else {
                val movedTo = from.move(start, dx, dy)
                when {
                    start.tucked -> {
                        val inward = if (start.horizontal < .5f) dx else -dx
                        layout(if (inward > dp(20)) movedTo.expand() else start.copy(vertical = movedTo.vertical))
                    }
                    previewBody && released && from.pushedOut(dx, density) -> layout(movedTo.tuck())
                    else -> layout(movedTo)
                }
            }
        }

        val frame = Runnable {
            queuedMotion = null
            if (visible && touching) origin?.let { applyMotion(it, latestX, latestY, false) }
        }
        if (previewBody) view.setOnClickListener {
            if (placement.previewOnly && !placement.collapsed) animateTo(expandPreview(placement.copy(scale = restoreScale)))
        }
        view.setOnTouchListener { _, e ->
            if (e.pointerCount != 1 || e.actionMasked == MotionEvent.ACTION_CANCEL) discardMotion()
            if (previewBody) {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    routeToScreen = !placement.previewOnly
                    origin = null
                }
                if (routeToScreen) {
                    if (!placement.previewOnly) forward?.invoke(e)
                    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL ||
                        placement.previewOnly) routeToScreen = false
                    return@setOnTouchListener true
                }
                // Never forward the tail of a preview gesture to the guest after resizing.
                if (!placement.previewOnly && activeSide == null) {
                    origin = null
                    return@setOnTouchListener true
                }
            }
            if (e.pointerCount != 1) {
                if (activeSide != null && moved && origin != null) layout(start)
                origin = null
                view.isPressed = false
                return@setOnTouchListener true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // aboveKeyboard() only clamps the view. Measure the drag from the
                    // unshortened layout so a keyboard/list clamp cannot rewrite placement.
                    origin = geometry?.dragOrigin()
                    start = placement
                    val initial = origin
                    activeSide = if (previewBody && start.previewOnly && !start.collapsed) {
                        initial?.previewCorner(e.x, e.y, density)
                    } else side
                    track = activeSide?.let { edgeSide ->
                        initial?.let {
                            val edge = min(bounds.x, bounds.y).coerceAtLeast(1)
                            val floor = start.resize(-edge.toFloat(), edge, density, released = false)
                            VdFloatingLayout.ResizeTrack(fitted(start.select("small")), fitted(floor), it, edgeSide)
                        }
                    }
                    startX = e.rawX
                    startY = e.rawY
                    moved = false
                    if (!previewBody) view.isPressed = true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    val from = origin
                    val released = e.actionMasked == MotionEvent.ACTION_UP
                    // The final sample may cross the midpoint, the minimum size
                    // or the touch slop even when Android coalesces all moves.
                    val threshold = if (activeSide != null || view === handle) maxOf(1, slop / 2) else slop
                    if (from != null && (moved || abs(dx) > threshold || abs(dy) > threshold)) {
                        // Apply initial motion and already batched input before this traversal.
                        // Coalesce unbatched high-rate samples and always commit UP immediately.
                        val immediate = released || !moved || e.historySize > 0
                        moved = true
                        if (immediate) {
                            discardMotion()
                            applyMotion(from, dx, dy, released)
                        } else {
                            // Multiple MOVE samples before the same vsync cost one window transaction.
                            latestX = dx
                            latestY = dy
                            if (queuedMotion == null) {
                                queuedMotion = frame
                                root.postOnAnimation(frame)
                            }
                        }
                    }
                    if (released) {
                        origin = null
                        if (!previewBody) view.isPressed = false
                        if (from != null && !moved) view.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (activeSide != null && origin != null && moved) layout(start)
                    origin = null
                    if (!previewBody) view.isPressed = false
                }
            }
            true
        }
    }

    private enum class Tool(val label: String) {
        BACK("虚拟屏返回"), SCALE("切换大窗"), SMALL("缩为预览"), MINIMIZE("收起为悬浮图标"),
        SCRIPTS("停止虚拟屏脚本"), CROP("裁掉顶部状态栏高度"), CLOSE("隐藏小窗，保留虚拟屏")
    }

    /** Only the header and the bottom edge belong to the host in interactive mode. */
    private class Handle(context: Context, slot: Int, val lower: Boolean = false, val side: Int = 0) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        var scriptsOpen = false
            set(value) {
                field = value
                contentDescription = if (value) "返回虚拟屏画面" else title
                invalidate()
            }
        private val title = when {
            !lower -> "屏$slot，点按小窗菜单，拖动移动"
            side == 0 -> "下拉放大，上推缩小，轻点缩为预览"
            side < 0 -> "拖动左下角缩放"
            else -> "拖动右下角缩放"
        }
        init { contentDescription = title }
        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            paint.color = when {
                isPressed -> if (dark) 0xffafcaff.toInt() else 0xff4968c5.toInt()
                dark -> 0xffd4d8e0.toInt()
                else -> 0xff525762.toInt()
            }
            if (!lower) {
                if (scriptsOpen) {
                    paint.strokeWidth = 1.8f * d
                    canvas.drawLine(cx - 5*d, cy - 2*d, cx, cy + 3*d, paint)
                    canvas.drawLine(cx + 5*d, cy - 2*d, cx, cy + 3*d, paint)
                } else for (i in -1..1) canvas.drawCircle(cx + i * 8*d, cy, 1.9f*d, paint)
            } else if (side == 0) {
                val half = min(width * .16f, 34*d)
                paint.strokeWidth = 3.5f * d
                if (!isPressed) paint.alpha = 100
                canvas.drawLine(cx - half, cy, cx + half, cy, paint)
            } else if (isPressed) {
                paint.strokeWidth = 2.5f*d
                paint.style = Paint.Style.STROKE
                val x = if (side < 0) 3*d else width - 29*d
                canvas.drawArc(x, height - 29*d, x + 26*d, height - 3*d,
                    if (side < 0) 100f else 10f, 80f, false, paint)
            }
        }
    }

    /** The same slot label remains visible while the guest is collapsed. */
    private class Bubble(context: Context, slot: Int) : View(context) {
        private val label = "屏$slot"
        var tabSide = 0
            set(value) {
                field = value
                contentDescription = if (value == 0) "展开虚拟$label，按住可移动图标" else "拉出虚拟$label 预览"
                background = if (value == 0) cover else null
                invalidate()
            }
        private val cover = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(57, 71, 110), Color.rgb(26, 31, 55)))
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 2.3f
            strokeJoin = Paint.Join.ROUND
        }
        init { tabSide = 0 }
        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            if (tabSide != 0) {
                canvas.drawColor(0xff242631.toInt())
                val d = resources.displayMetrics.density
                pen.color = Color.WHITE
                pen.style = Paint.Style.FILL
                pen.textAlign = Paint.Align.CENTER
                pen.textSize = 10f * d
                canvas.drawText(label, width / 2f, height / 2f - 4*d, pen)
                pen.strokeWidth = 2*d
                pen.strokeCap = Paint.Cap.ROUND
                val x = width / 2f
                val y = height / 2f + 7*d
                canvas.drawLine(x - tabSide*2*d, y, x + tabSide*2*d, y - 5*d, pen)
                canvas.drawLine(x - tabSide*2*d, y, x + tabSide*2*d, y + 5*d, pen)
                return
            }
            val unit = min(width, height) / 52f
            canvas.scale(unit, unit)
            if (isPressed) canvas.drawColor(0x22ffffff)
            pen.style = Paint.Style.STROKE
            pen.color = Color.WHITE
            canvas.drawRoundRect(10f, 12f, 42f, 35f, 5f, 5f, pen)
            pen.style = Paint.Style.FILL
            pen.color = Color.rgb(133, 229, 247)
            canvas.drawRoundRect(19f, 38f, 33f, 40.5f, 1.25f, 1.25f, pen)
            pen.textAlign = Paint.Align.CENTER
            pen.textSize = 14f
            pen.isFakeBoldText = true
            canvas.drawText(label, 26f, 23.5f - (pen.ascent() + pen.descent()) / 2f, pen)
        }
    }

    private class Icon(context: Context, val tool: Tool) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        init {
            contentDescription = tool.label
            if (Build.VERSION.SDK_INT >= 26) tooltipText = tool.label
        }
        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            val unit = min(min(width, height) / 34f, resources.displayMetrics.density * 1.25f)
            canvas.translate(width * .5f, height * .5f)
            if (isPressed) canvas.drawCircle(0f, 0f, 14f * unit, hover)
            pen.strokeWidth = 1.7f * unit
            pen.style = Paint.Style.STROKE
            pen.color = 0xffebedf1.toInt()
            fun line(x: Int, y: Int, endX: Int, endY: Int) =
                canvas.drawLine(x * unit, y * unit, endX * unit, endY * unit, pen)
            when (tool) {
                Tool.BACK -> {
                    line(2, -6, -4, 0)
                    line(-4, 0, 2, 6)
                }
                Tool.SMALL -> {
                    pen.color = 0xff88baff.toInt()
                    canvas.drawRoundRect(-8*unit, -6*unit, 8*unit, 6*unit, 2*unit, 2*unit, pen)
                    pen.style = Paint.Style.FILL
                    canvas.drawRoundRect(0f, -1*unit, 6*unit, 4*unit, unit, unit, pen)
                }
                Tool.CLOSE -> {
                    line(-5, -5, 5, 5)
                    line(-5, 5, 5, -5)
                }
                Tool.SCRIPTS -> {
                    pen.color = Color.rgb(255, 126, 122)
                    canvas.drawRoundRect(-6f * unit, -6f * unit, 6f * unit, 6f * unit, 2f * unit, 2f * unit, pen)
                }
                Tool.CROP -> {
                    pen.color = if (isSelected) Color.rgb(133, 229, 247) else Color.WHITE
                    line(-7, -7, 7, -7)
                    line(-6, -2, -6, 7)
                    line(-6, 7, 6, 7)
                    line(6, 7, 6, -2)
                    val sign = if (isSelected) -1 else 1
                    line(-3, -sign, 0, 2 * sign)
                    line(0, 2 * sign, 3, -sign)
                }
                Tool.SCALE -> {
                    line(-6, 6, 6, -6)
                    line(-6, 6, -6, 1)
                    line(-6, 6, -1, 6)
                    line(6, -6, 6, -1)
                    line(6, -6, 1, -6)
                }
                Tool.MINIMIZE -> {
                    canvas.drawCircle(0f, 0f, 7f * unit, pen)
                    line(-3, 0, 3, 0)
                }
            }
        }
        companion object {
            private val hover = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x25ffffff }
        }
    }
}
