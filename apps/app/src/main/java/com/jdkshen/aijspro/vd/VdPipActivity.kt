package com.jdkshen.aijspro.vd

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 虚拟屏「画中画（路线 A）」宿主 Activity。
 *
 * 行为（依据接力文档 §4.16~§4.19 的实测结论）：
 *   · 默认**全屏**显示 —— PiP 小窗里 Activity 被系统 pause，触摸被系统 pip_input_consumer 吃掉
 *     （单击=菜单 / 双击=缩放 / 拖动=移动），所以想点/滑必须全屏；
 *   · 全屏右下角有「▣ 小窗」按钮，点了才进 PiP；
 *   · 从 PiP 点系统菜单「全屏」回来时**不再自动弹回小窗**（用 pipArmed 一次性开关控制）；
 *   · 全屏时按 home → onUserLeaveHint 自动进小窗；
 *   · TextureView 按虚拟屏比例居中，Surface buffer 保持虚拟屏原始像素尺寸。
 */
class VdPipActivity : Activity() {
    private lateinit var rootLayout: FrameLayout
    private lateinit var textureView: TextureView
    private var pipButton: TextView? = null
    /** §4.44.3：上一次真正应用过的按钮 宽/高/左右内边距/上下内边距/字号/文案。
     *  只用来判断「这次算出来跟上次一样就别再动 LayoutParams」——否则 onLayoutChange 里改参数
     *  会再触发一次 layout，容易被误读成抖动/死循环。 */
    private var buttonW = -1
    private var buttonH = -1
    private var buttonPadH = -1
    private var buttonPadV = -1
    private var buttonSp = 0f
    private var buttonLabel = ""
    @Volatile private var virtualWidth = 1200
    @Volatile private var virtualHeight = 2652
    @Volatile private var virtualDpi = 520
    private var downX = 0
    private var downY = 0
    private var touchPointer = -1
    @Volatile private var attached = false
    @Volatile private var closed = false
    @Volatile private var surfaceGeneration = 0L
    private var attachInFlight = false
    private var resumed = false
    private var captureInFlight = false
    private var idleCaptureBitmap: Bitmap? = null
    private var textureFrame = 0L
    private var capturedFrame = -1L
    private var grabScheduled = false
    internal data class SnapshotRefresh(val frame: VdHost.PublishedFrame? = null, val error: String? = null)

    private class SnapshotRequest {
        val done = CountDownLatch(1)
        var result = SnapshotRefresh(error = "VD_FRAME_INTERNAL")
        fun finish(error: String?, frame: VdHost.PublishedFrame? = null) {
            if (done.count == 0L) return
            result = SnapshotRefresh(frame, error)
            done.countDown()
        }
    }
    private val snapshotRequests = ArrayList<SnapshotRequest>()
    private var inFlightSnapshots = emptyList<SnapshotRequest>()
    private val owner = java.util.UUID.randomUUID().toString()
    @Volatile private var surfaceLease=owner+":0"
    private val controlWorker get() = surfaceWorker
    private val frameWorker = Executors.newSingleThreadExecutor { r -> Thread(r,"vd-encode").apply { isDaemon=true } }
    private val inputWorker = Executors.newSingleThreadExecutor { r -> Thread(r,"vd-input").apply { isDaemon=true } }
    private val inputQueue = VdTouchQueue(inputWorker) { lease, action, display, x, y, time ->
        VdHost.touchOwned(lease,action,display,x,y,time)
    }
    private var attachedSurface: Surface? = null
    private var attachedDisplayId = 0
    /** 是否允许「自动」进小窗。只被「回小窗按钮」和 onUserLeaveHint 置 true，进过一次就复位。 */
    private var pipArmed = false

    private val ui = Handler(Looper.getMainLooper())
    private val grabTick = object : Runnable {
        override fun run() {
            grabScheduled = false
            grabOnce()
        }
    }

    private fun L(message: String) { android.util.Log.i(TAG, message) }

    private fun surfaceInfo(): String {
        if (!::textureView.isInitialized) return "preview not initialized"
        val st = textureView.surfaceTexture
        return "available=" + textureView.isAvailable + " st=" + (st != null) +
            " view=" + textureView.width + "x" + textureView.height + " pip=" + isInPictureInPictureMode
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun fitPreview(width: Int = rootLayout.width, height: Int = rootLayout.height) {
        if (width <= 0 || height <= 0) return
        val fittedWidth = minOf(width.toLong(), height.toLong() * virtualWidth / virtualHeight).toInt().coerceAtLeast(1)
        val fittedHeight = minOf(height.toLong(), width.toLong() * virtualHeight / virtualWidth).toInt().coerceAtLeast(1)
        val params = textureView.layoutParams as FrameLayout.LayoutParams
        if (params.width == fittedWidth && params.height == fittedHeight && params.gravity == Gravity.CENTER) return
        params.width = fittedWidth
        params.height = fittedHeight
        params.gravity = Gravity.CENTER
        textureView.layoutParams = params
    }

    /** sp → px。用 TypedValue 换算（DisplayMetrics.scaledDensity 字段在 API 34 起已废弃）。 */
    private fun spToPx(sp: Float): Float {
        val px = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        return if (px > 0f) px else sp * resources.displayMetrics.density
    }

    /**
     * §4.44.3 / §4.45：回小窗按钮**尺寸自适应** —— 取「dp 上限」与「窗口百分比」的较小值。
     *
     * 旧实现写死 88x44dp：PiP 小窗 351x776（density 3.25 ⇒ 286px）时占窗口宽 81%，
     * 既遮挡画面内容，又因为贴着内容边缘而容易误触。现在：
     *   width  = min(dp(48), 窗口宽 × 15%)
     *   height = min(dp(32), 窗口高 × 6%)
     * 字号跟着走：宽裕时 13sp、窄窗 12sp；先用 Paint 量一遍文案宽度，量不下就把文案退成「▣」
     * （PiP 里触摸本来就被系统 pip_input_consumer 吃掉，按钮在那里点不到，见 §4.16~§4.19），
     * 宁可短也绝不截断文字。
     *
     * 调用点：首次布局后 + 任何窗口尺寸变化（进/出 PiP、分屏、旋转）+ onPictureInPictureModeChanged。
     */
    private fun applyAdaptiveButtonSize(stage: String) {
        val button = pipButton ?: return
        val rootW = rootLayout.width
        val rootH = rootLayout.height
        if (rootW <= 0 || rootH <= 0) return
        val targetW = minOf(dp(BUTTON_MAX_W_DP), (rootW * BUTTON_WIDTH_FRACTION).toInt())
            .coerceAtLeast(dp(BUTTON_MIN_W_DP))
        val targetH = minOf(dp(BUTTON_MAX_H_DP), (rootH * BUTTON_HEIGHT_FRACTION).toInt())
            .coerceAtLeast(dp(BUTTON_MIN_H_DP))
        val paint = android.graphics.Paint(button.paint)
        // 量文案宽度（px）：TextView 用 sp，Paint.setTextSize 用 px。
        fun measure(label: String, sp: Float): Int {
            paint.textSize = spToPx(sp)
            return ceil(paint.measureText(label).toDouble()).toInt()
        }
        // 首选「13sp 全称」→「12sp 全称」→「12sp 只留 ▣」，取第一个放得下的。
        val ladder = arrayListOf(
            BUTTON_TEXT_SP_FULL to BUTTON_LABEL_FULL,
            BUTTON_TEXT_SP_COMPACT to BUTTON_LABEL_FULL,
            BUTTON_TEXT_SP_COMPACT to BUTTON_LABEL_ICON)
        var chosenSp = BUTTON_TEXT_SP_COMPACT
        var chosenLabel = BUTTON_LABEL_ICON
        var textPx = measure(chosenLabel, chosenSp)
        var fitted = false
        for (candidate in ladder) {
            val px = measure(candidate.second, candidate.first)
            if (px <= targetW) {
                chosenSp = candidate.first
                chosenLabel = candidate.second
                textPx = px
                fitted = true
                break
            }
        }
        if (!fitted) {
            // 极端 fontScale 下连「▣」都放不下：只缩字号（最低 BUTTON_TEXT_SP_MIN），不再改文案。
            chosenLabel = BUTTON_LABEL_ICON
            chosenSp = BUTTON_TEXT_SP_COMPACT
            while (chosenSp > BUTTON_TEXT_SP_MIN && measure(chosenLabel, chosenSp) > targetW) {
                chosenSp -= 0.5f
            }
            textPx = measure(chosenLabel, chosenSp)
        }
        // 左右内边距：把剩余宽度均分，最多 dp(6)；文字优先，放不下就压到 0。
        val padH = ((targetW - textPx) / 2).coerceIn(0, dp(BUTTON_PAD_H_DP))
        val linePx = ceil(spToPx(chosenSp).toDouble()).toInt()
        val padV = ((targetH - linePx) / 2).coerceIn(0, dp(BUTTON_PAD_V_DP))
        if (targetW == buttonW && targetH == buttonH && padH == buttonPadH && padV == buttonPadV &&
            chosenSp == buttonSp && chosenLabel == buttonLabel) return
        buttonW = targetW
        buttonH = targetH
        buttonPadH = padH
        buttonPadV = padV
        buttonSp = chosenSp
        buttonLabel = chosenLabel
        button.text = chosenLabel
        button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, chosenSp)
        button.setPadding(padH, padV, padH, padV)
        val lp = (button.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(targetW, targetH)
        lp.width = targetW
        lp.height = targetH
        lp.gravity = Gravity.END or Gravity.BOTTOM
        // §4.21.4：边距保持 dp(16)/dp(64)（原来是「差 1px 就点到 TextureView 造成误注」的修法），
        // 本轮只缩按钮本体，不动边距。
        lp.setMargins(0, 0, dp(BUTTON_MARGIN_END_DP), dp(BUTTON_MARGIN_BOTTOM_DP))
        button.layoutParams = lp
        L("button adaptive [" + stage + "] root=" + rootW + "x" + rootH +
            " => " + targetW + "x" + targetH +
            " (" + (targetW * 100 / rootW) + "%w " + (targetH * 100 / rootH) + "%h)" +
            " label=\"" + chosenLabel + "\" sp=" + chosenSp +
            " textPx=" + textPx + " padH=" + padH + " padV=" + padV +
            (if (textPx > targetW || linePx > targetH) " OVERFLOW" else ""))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val width = intent.getIntExtra(EXTRA_W, virtualWidth)
        val height = intent.getIntExtra(EXTRA_H, virtualHeight)
        val dpi = intent.getIntExtra(EXTRA_DPI, virtualDpi)
        if (!validDimensions(width, height, dpi)) {
            L("Invalid initial display dimensions")
            finish()
            return
        }
        virtualWidth = width
        virtualHeight = height
        virtualDpi = dpi
        // 脚本/MCP 传 enterPip=true 表示「拉起后直接进小窗」；默认 false = 全屏（可点可滑）。
        pipArmed = intent.getBooleanExtra(EXTRA_ENTER_PIP, false)
        current = this
        textureView = TextureView(this)
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                // 每个回调都要自己 try/catch：TextureView 会静默吞掉回调异常（§4.13.3 的教训）。
                try {
                    // buffer 必须等于虚拟屏尺寸（§4.11.3）：比 display 小的话 SurfaceFlinger 会裁剪。
                    st.setDefaultBufferSize(virtualWidth, virtualHeight)
                    L("sTextureAvailable " + width + "x" + height + " " + surfaceInfo())
                    attach()
                } catch (error: Throwable) {
                    android.util.Log.e(TAG, "onSurfaceTextureAvailable failed: " + error, error)
                }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                L("sTextureDestroyed " + surfaceInfo())
                // Return false: release the texture only after the shell has detached its producer.
                detach(st)
                return false
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                L("sTextureSizeChanged " + width + "x" + height + " " + surfaceInfo())
                try {
                    // resize 只补 buffer 尺寸，**绝不重新 attach**（会重建 VirtualDisplay 丢屏）。
                    st.setDefaultBufferSize(virtualWidth, virtualHeight)
                    // 注意：这里**不调 setTransform**。TextureView 默认就把 buffer 拉满 view；
                    // 调了会变成「以左上角为基准再变换一次」，把画面缩成一小块（§4.14 黑屏根因）。
                } catch (error: Throwable) {
                    android.util.Log.e(TAG, "onSurfaceTextureSizeChanged failed: " + error, error)
                }
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                textureFrame++
                scheduleGrab()
            }
        }
        textureView.setOnTouchListener { _, event -> handleTouch(event) }
        // 圆角尝试（保留代码，但**已知无效**）：
        // §4.36.1 实测 —— clipToOutline 靠 RenderNode 的 outline 裁剪，只对 View 自身 draw 出来的内容有效；
        // TextureView 的画面是独立 SurfaceTexture layer，不走 outline 裁剪路径，所以四角照样是满的
        // （像素证据：PiP 左上角 (0,0)=209 亮，没有裁成背景黑）。
        // 真要圆角只有两条：① :vd 侧 SurfaceControl.Transaction#setCornerRadius（需 SurfaceControl 不是 SurfaceTexture）；
        // ② 自己画四个角遮罩（视觉近似）。阶段二 TaskOrganizer + leash 才是正路。
        textureView.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(ROUND_RADIUS_DP).toFloat())
            }
        }
        textureView.clipToOutline = true

        rootLayout = FrameLayout(this)
        rootLayout.addView(textureView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val button = TextView(this)
        button.text = BUTTON_LABEL_FULL
        button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, BUTTON_TEXT_SP_FULL)
        button.setTextColor(0xFFFFFFFF.toInt())
        button.setBackgroundColor(0x99000000.toInt())
        button.gravity = Gravity.CENTER
        button.isSingleLine = true
        // 兜底：真出现量不下（极端 fontScale）时也要看到省略号，不能硬裁半个字。
        button.ellipsize = android.text.TextUtils.TruncateAt.END
        button.contentDescription = "进入画中画"
        button.setPadding(dp(BUTTON_PAD_H_DP), dp(BUTTON_PAD_V_DP),
            dp(BUTTON_PAD_H_DP), dp(BUTTON_PAD_V_DP))
        button.setOnClickListener {
            L("pip button clicked")
            pipArmed = true
            enterPipIfPossible()
        }
        // §4.21.4：原来 76x38dp + bottom 24dp 太靠边，实测差 1px 就点到 TextureView 造成误注
        // ⇒ 上移到 bottom 64dp（这条保留）。尺寸不再写死：先按 dp 上限放上去，首次布局后由
        // applyAdaptiveButtonSize() 按窗口比例算（§4.44.3/§4.45，PiP 里 88dp 会占 81% 宽）。
        rootLayout.addView(button, FrameLayout.LayoutParams(dp(BUTTON_MAX_W_DP), dp(BUTTON_MAX_H_DP)).apply {
            gravity = Gravity.END or Gravity.BOTTOM
            setMargins(0, 0, dp(BUTTON_MARGIN_END_DP), dp(BUTTON_MARGIN_BOTTOM_DP))
        })
        pipButton = button
        setContentView(rootLayout)
        // 首次布局 + 任何根布局尺寸变化（进/出 PiP、分屏、旋转）都重算：PiP 会改窗口尺寸，
        // 只在 onCreate 里算一次就是这次的 bug 本身。
        rootLayout.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                fitPreview(right - left, bottom - top)
                if (!isInPictureInPictureMode) applyAdaptiveButtonSize("layout")
            }
        }
        // 再补一次「挂上去之后」的兜底（万一首次 layout 早于 listener 注册）。
        rootLayout.post { fitPreview(); if (!isInPictureInPictureMode) applyAdaptiveButtonSize("first-post") }
    }

    /** Bind/create off main; surface jobs remain ordered across destroy/recreate. */
    private fun attach() = attachWithRetry(ATTACH_ATTEMPTS)

    private fun attachWithRetry(attemptsLeft: Int) {
        if (closed || isFinishing || isDestroyed || attached || attachInFlight) return
        val st = textureView.surfaceTexture ?: return
        if (!textureView.isAvailable) return
        val generation = surfaceGeneration
        val lease=owner+":"+generation; surfaceLease=lease
        val surface = Surface(st)
        val width = virtualWidth; val height = virtualHeight; val dpi = virtualDpi
        attachedSurface = surface
        attachInFlight = true
        val startedAt = SystemClock.uptimeMillis()
        controlWorker.execute {
            val result = VdHost.attachOwnedSurface(surface,width,height,dpi,lease)
            val text = result.get("result")?.takeIf { it.isJsonPrimitive }?.asString
            val displayId = parseDisplayId(text)
            val success = result.get("ok")?.asBoolean == true && text?.startsWith("OK ") == true && displayId > 0
            if (!success) runCatching { surface.release() }
            ui.post {
                // detach() already queued cleanup for an obsolete surface, before any new attach.
                if (generation != surfaceGeneration || closed || attachedSurface !== surface) return@post
                attachInFlight = false
                L("attach done in ${SystemClock.uptimeMillis()-startedAt}ms => $result ${surfaceInfo()}")
                if (success) {
                    attached = true; attachedDisplayId = displayId
                    if (pipArmed) enterPipIfPossible()
                    scheduleGrab()
                } else {
                    attachedSurface = null
                    if (attemptsLeft > 1) ui.postDelayed({
                        if (generation == surfaceGeneration) attachWithRetry(attemptsLeft-1)
                    },ATTACH_RETRY_MS)
                }
            }
        }
    }

    private fun parseDisplayId(text: String?): Int = text?.trim()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0

    private fun detach(texture: SurfaceTexture? = null) {
        cancelScheduledGrab()
        loseSnapshots()
        capturedFrame = -1L
        val lease=surfaceLease
        surfaceGeneration++
        attachInFlight = false
        val surface = attachedSurface
        cancelTouch()
        attached = false; attachedDisplayId = 0; attachedSurface = null
        // Queue even while attach is in flight; never let late attach resurrect a destroyed Activity.
        if (surface != null || texture != null) controlWorker.execute {
            if (surface != null) VdHost.detachOwnedSurface(lease)
            runCatching { surface?.release() }
            runCatching { texture?.release() }
        }
    }

    /** Copy primitives before MotionEvent is recycled; inject edges in one ordered stream. */
    private fun handleTouch(event: MotionEvent): Boolean {
        val displayId = attachedDisplayId
        if (!attached || displayId <= 0 || closed || isInPictureInPictureMode) return true
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelTouch()
            return true
        }
        val index = if (event.actionMasked == MotionEvent.ACTION_DOWN) event.actionIndex
            else event.findPointerIndex(touchPointer)
        if (index < 0) {
            cancelTouch()
            return true
        }
        val x = (event.getX(index) / textureView.width.coerceAtLeast(1) * virtualWidth).roundToInt().coerceIn(0,virtualWidth-1)
        val y = (event.getY(index) / textureView.height.coerceAtLeast(1) * virtualHeight).roundToInt().coerceIn(0,virtualHeight-1)
        val time = event.eventTime
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTouch()
                downX = x; downY = y; touchPointer = event.getPointerId(index)
                inputQueue.offer(surfaceLease,VdTouchQueue.DOWN,displayId,x,y,event.downTime)
            }
            MotionEvent.ACTION_MOVE -> {
                downX=x; downY=y
                inputQueue.offer(surfaceLease,VdTouchQueue.MOVE,displayId,x,y,time)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == index) {
                touchPointer = -1
                inputQueue.offer(surfaceLease,VdTouchQueue.UP,displayId,x,y,time)
            }
        }
        return true
    }

    private fun cancelTouch() {
        if (touchPointer < 0) return
        touchPointer = -1
        inputQueue.offer(surfaceLease,VdTouchQueue.CANCEL,attachedDisplayId,downX,downY,SystemClock.uptimeMillis())
    }

    private fun cancelScheduledGrab() {
        ui.removeCallbacks(grabTick)
        grabScheduled = false
    }

    private fun scheduleGrab() {
        if (closed || !resumed || !attached || isInPictureInPictureMode ||
            captureInFlight || grabScheduled || capturedFrame == textureFrame) return
        grabScheduled = ui.postDelayed(grabTick, GRAB_INTERVAL_MS)
    }

    private fun completeSnapshots(error: String?) {
        snapshotRequests.forEach { it.finish(error) }
        snapshotRequests.clear()
    }

    private fun loseSnapshots() {
        completeSnapshots("VD_FRAME_SURFACE_LOST")
        inFlightSnapshots.forEach { it.finish("VD_FRAME_SURFACE_LOST") }
    }

    private fun enqueueSnapshot(request: SnapshotRequest) {
        if (!isInPictureInPictureMode && (!resumed || !attached)) {
            request.finish("VD_FRAME_PREVIEW_NOT_READY")
            return
        }
        if (snapshotRequests.size + inFlightSnapshots.size >=
            VdImageSnapshotter.Options.DEFAULT_MAX_CONCURRENT_READS) {
            request.finish("VD_FRAME_BUSY")
            return
        }
        snapshotRequests.add(request)
        cancelScheduledGrab()
        grabOnce()
    }

    /** Asynchronous GPU copy; JPEG compression and Binder push never execute on main. */
    private fun grabOnce() {
        if (captureInFlight) return
        val explicit = snapshotRequests.isNotEmpty()
        val inPip = isInPictureInPictureMode
        if (closed || !attached || (!resumed && !inPip) || !textureView.isAvailable) {
            completeSnapshots("VD_FRAME_PREVIEW_NOT_READY")
            return
        }
        if (!explicit && (inPip || capturedFrame == textureFrame)) return
        val surface = attachedSurface?.takeIf { it.isValid } ?: run {
            completeSnapshots("VD_FRAME_SURFACE_LOST")
            return
        }
        val generation = surfaceGeneration
        val frame = textureFrame
        val lease=surfaceLease
        // Keep requests that arrive after the copy began for the next frame.
        val batch = snapshotRequests.toList()
        snapshotRequests.clear()
        val idle = idleCaptureBitmap; idleCaptureBitmap=null
        val bitmap = if(idle!=null && !idle.isRecycled && idle.width==virtualWidth && idle.height==virtualHeight) idle
            else {
                idle?.recycle()
                runCatching { Bitmap.createBitmap(virtualWidth,virtualHeight,Bitmap.Config.ARGB_8888) }.getOrNull()
            } ?: run {
                batch.forEach { it.finish("VD_FRAME_ALLOCATION_FAILED") }
                return
            }
        captureInFlight=true
        inFlightSnapshots = batch
        fun complete(error: String?, published: VdHost.PublishedFrame? = null) {
            captureInFlight=false
            inFlightSnapshots = emptyList()
            val stillCurrent = !closed && attached && generation == surfaceGeneration
            if (stillCurrent && (resumed || isInPictureInPictureMode)) idleCaptureBitmap=bitmap
            else bitmap.recycle()
            if (stillCurrent && error == null) capturedFrame = frame
            batch.forEach { request ->
                if (stillCurrent) request.finish(error, published)
                else request.finish("VD_FRAME_SURFACE_LOST")
            }
            if (snapshotRequests.isNotEmpty()) grabOnce() else scheduleGrab()
        }
        try {
            PixelCopy.request(surface,bitmap,{ result ->
                if (closed || generation != surfaceGeneration || result != PixelCopy.SUCCESS) {
                    complete("VD_FRAME_COPY_FAILED_$result")
                } else try {
                    // PixelCopy gives no producer timestamp. This observes its successful callback.
                    val observedUptimeMs = SystemClock.uptimeMillis()
                    frameWorker.execute {
                        var published: VdHost.PublishedFrame? = null
                        try {
                            if (!closed && generation == surfaceGeneration && attached) {
                                val buffer = ByteArrayOutputStream()
                                if (bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, buffer) &&
                                    !closed && generation == surfaceGeneration && attached) {
                                    published = VdHost.pushOwnedJpegFrame(lease, buffer.toByteArray(), observedUptimeMs)
                                }
                            }
                        } catch (failure: Throwable) { L("frame encode/push failed: $failure") }
                        finally {
                            val receipt = published
                            ui.post { complete(if (receipt == null) "VD_FRAME_PUBLISH_FAILED" else null, receipt) }
                        }
                    }
                } catch (stopped:RejectedExecutionException) { complete("VD_FRAME_ENCODER_STOPPED") }
            },ui)
        } catch (error:Throwable) {
            complete("VD_FRAME_COPY_FAILED"); L("PixelCopy request failed: $error")
        }
    }

    /** 进小窗。已在 PiP 时不重复调用（会 toggle 退出）。 */
    private fun enterPipIfPossible() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (isInPictureInPictureMode || !attached || !resumed) return
        pipArmed = false
        try {
            val rational = when {
                virtualWidth * 239 < virtualHeight * 100 -> Rational(100, 239)
                virtualWidth * 100 > virtualHeight * 239 -> Rational(239, 100)
                else -> Rational(virtualWidth, virtualHeight)
            }
            // Android provides the expand and close actions. An app broadcast cannot expand PiP.
            val builder = PictureInPictureParams.Builder().setAspectRatio(rational)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setSeamlessResizeEnabled(false)
            val entered = enterPictureInPictureMode(builder.build())
            if (!entered) {
                android.widget.Toast.makeText(this, "系统暂时无法进入画中画", android.widget.Toast.LENGTH_SHORT).show()
            }
            L("enterPip accepted=$entered")
        } catch (error: Throwable) {
            android.util.Log.e(TAG, "enterPip fail: " + error, error)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        L("onNewIntent pip=" + isInPictureInPictureMode)
        val w=intent.getIntExtra(EXTRA_W,virtualWidth)
        val h=intent.getIntExtra(EXTRA_H,virtualHeight)
        val dpi=intent.getIntExtra(EXTRA_DPI,virtualDpi)
        if (!validDimensions(w, h, dpi)) {
            L("onNewIntent ignored invalid display dimensions"); return
        }
        pipArmed = intent.getBooleanExtra(EXTRA_ENTER_PIP, false)
        if(w!=virtualWidth || h!=virtualHeight || dpi!=virtualDpi) {
            cancelTouch(); surfaceGeneration++
            cancelScheduledGrab()
            loseSnapshots()
            capturedFrame = -1L
            attached=false; attachedDisplayId=0; attachInFlight=false
            val previous=attachedSurface; attachedSurface=null
            virtualWidth=w; virtualHeight=h; virtualDpi=dpi
            idleCaptureBitmap?.recycle(); idleCaptureBitmap=null
            // Only release the client wrapper; the service keeps its VD and resizes it on attach.
            if(previous!=null) controlWorker.execute { runCatching { previous.release() } }
            textureView.surfaceTexture?.setDefaultBufferSize(w,h)
            fitPreview()
            attach()
        } else if (!isInPictureInPictureMode && pipArmed && attached) enterPipIfPossible()
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        if (!::rootLayout.isInitialized) return
        // §4.18.2：用户从 PiP 点「全屏」时 isInPip=false ⇒ 关掉自动进小窗，否则会立刻弹回去。
        if (!isInPip) pipArmed = false
        // §4.44.3：进/出 PiP 会改窗口尺寸 ⇒ 立刻重算按钮，并在下一次布局后再兜一次
        // （onPictureInPictureModeChanged 时新 bounds 常常还没套到 View 上）。
        pipButton?.visibility = if (isInPip) android.view.View.GONE else android.view.View.VISIBLE
        rootLayout.post { fitPreview(); if (!isInPip) applyAdaptiveButtonSize("pipChanged") }
        // 小窗保留 Surface 直通，只有显式抓帧请求才编码 JPEG。
        if (isInPip) { cancelTouch(); cancelScheduledGrab() }
        else scheduleGrab()
        L("pipChanged => " + isInPip + " " + surfaceInfo())
    }

    /** 全屏时按 home / 切走 → 自动进小窗（§4.18.2）。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        L("onUserLeaveHint pip=" + isInPictureInPictureMode)
        if (!isInPictureInPictureMode && attached) {
            pipArmed = true
            enterPipIfPossible()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed=true
        L("onResume pip=" + isInPictureInPictureMode + " armed=" + pipArmed + " " + surfaceInfo())
        attach()
        if (pipArmed) enterPipIfPossible()
        scheduleGrab()
    }

    override fun onPause() {
        resumed=false; cancelTouch(); cancelScheduledGrab()
        idleCaptureBitmap?.recycle(); idleCaptureBitmap=null
        L("onPause pip=" + isInPictureInPictureMode); super.onPause()
    }

    override fun onStop() { L("onStop pip=" + isInPictureInPictureMode); super.onStop() }

    override fun onDestroy() {
        closed=true
        idleCaptureBitmap?.recycle(); idleCaptureBitmap=null
        detach()
        inputQueue.close(); inputWorker.shutdown(); frameWorker.shutdown()
        // The process-wide surface worker drains old releases without closing a newer Activity lease.
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        private val surfaceWorker = Executors.newSingleThreadExecutor { r -> Thread(r,"vd-surface").apply { isDaemon=true } }
        private const val TAG = "VdPip"
        const val EXTRA_W = "w"
        const val EXTRA_H = "h"
        const val EXTRA_DPI = "dpi"
        const val EXTRA_ENTER_PIP = "enterPip"
        private const val GRAB_INTERVAL_MS = 700L
        private const val JPEG_QUALITY = VdImageSnapshotter.Options.DEFAULT_JPEG_QUALITY
        // §4.44.3 / §4.45：▣ 回小窗按钮的自适应上限（取 dp 上限与窗口百分比的较小值）。
        private const val BUTTON_MAX_W_DP = 48
        private const val BUTTON_MAX_H_DP = 32
        private const val BUTTON_MIN_W_DP = 12
        private const val BUTTON_MIN_H_DP = 12
        private const val BUTTON_WIDTH_FRACTION = 0.15f
        private const val BUTTON_HEIGHT_FRACTION = 0.06f
        private const val BUTTON_TEXT_SP_FULL = 13f
        private const val BUTTON_TEXT_SP_COMPACT = 12f
        private const val BUTTON_TEXT_SP_MIN = 9f
        private const val BUTTON_PAD_H_DP = 6
        private const val BUTTON_PAD_V_DP = 4
        private const val BUTTON_MARGIN_END_DP = 16
        private const val BUTTON_MARGIN_BOTTOM_DP = 64
        private const val BUTTON_LABEL_FULL = "▣ 小窗"
        private const val BUTTON_LABEL_ICON = "▣"
        private const val ATTACH_ATTEMPTS = 3
        private const val ATTACH_RETRY_MS = 3000L
        private const val ROUND_RADIUS_DP = 12

        @Volatile private var current: VdPipActivity? = null

        private fun validDimensions(w: Int, h: Int, dpi: Int): Boolean =
            w in 1..8192 && h in 1..8192 && w.toLong() * h <= 16777216L && dpi in 1..1600

        /** Explicit captures also work in PiP, where periodic JPEG encoding stays paused. */
        internal fun refreshSnapshot(timeoutMs: Long = VdImageSnapshotter.Options.DEFAULT_READ_TIMEOUT_MILLIS): SnapshotRefresh? {
            val activity = current ?: return null
            if (Looper.myLooper() == Looper.getMainLooper()) return SnapshotRefresh(error = "VD_FRAME_MAIN_THREAD_WAIT")
            val request = SnapshotRequest()
            if (!activity.ui.post { activity.enqueueSnapshot(request) }) {
                return SnapshotRefresh(error = "VD_FRAME_PREVIEW_NOT_READY")
            }
            return try {
                if (request.done.await(timeoutMs, TimeUnit.MILLISECONDS)) request.result
                else {
                    activity.ui.post { activity.snapshotRequests.remove(request) }
                    SnapshotRefresh(error = "VD_FRAME_TIMEOUT")
                }
            } catch (_: InterruptedException) {
                activity.ui.post { activity.snapshotRequests.remove(request) }
                Thread.currentThread().interrupt()
                SnapshotRefresh(error = "VD_FRAME_INTERRUPTED")
            }
        }

        fun isRunningInPip(): Boolean = current?.isInPictureInPictureMode == true

        fun isRunning(): Boolean = current != null

        fun closeAndQueueDisplayStop(stop: Runnable): Boolean = Handler(Looper.getMainLooper()).post {
            current?.let { activity ->
                // Discard queued attach retries before serializing stop behind any in-flight attach.
                activity.closed = true
                activity.detach()
                activity.finish()
            }
            surfaceWorker.execute(stop)
        }

        fun requestFinish(): Boolean {
            val activity = current ?: return false
            activity.runOnUiThread { activity.finish() }
            return true
        }
    }
}
