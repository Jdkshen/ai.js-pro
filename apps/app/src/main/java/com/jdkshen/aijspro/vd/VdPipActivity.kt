package com.jdkshen.aijspro.vd

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import com.google.gson.JsonObject
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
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
    @Volatile private var virtualWidth = VdSize.DEFAULT_W
    @Volatile private var virtualHeight = VdSize.DEFAULT_H
    @Volatile private var virtualDpi = VdSize.DEFAULT_DPI
    private lateinit var connecting: TextView
    @Volatile private var targetDisplayId = 0
    private var initialFrame = false
    // One automatic publication per surface lease; PiP never schedules a periodic capture.
    private var initialCopyIssued = false
    private var initialCopyError: String? = null
    private var externalStart = 0L
    @Volatile private var inBackground = false
    private val touchFrames = VdTouchFrames()
    @Volatile private var attached = false
    @Volatile private var closed = false
    @Volatile private var surfaceGeneration = 0L
    private var attachInFlight = false
    @Volatile private var resumed = false
    @Volatile private var streamFrames: VdSurfaceFrames? = null
    private val captureGate = VdCaptureGate()
    private val jpeg = VdJpegEncoder()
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
    private val inputQueue = VdTouchQueue(inputWorker) { lease, event ->
        VdHost.touchOwnedPointers(lease, event.action, event.display, event.actionIndex,
            event.pointerIds, event.xs, event.ys, event.time)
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
        // Only an outstanding host request (token delivered via Intent from open()) may
        // open a preview. A direct shell/third-party start carries no token and must not
        // create a display or attach to the running slot-1 surface.
        if (!matchesPending(intent)) {
            finish()
            return
        }
        current?.takeIf { it !== this }?.closeWindow()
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
                    failPreview("VD_PIP_SURFACE_FAILED", error)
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
                    failPreview("VD_PIP_SURFACE_FAILED", error)
                }
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                if (closed || st !== textureView.surfaceTexture || attachedSurface == null) return
                textureFrame++
                if (!initialFrame) initialFrame = true
                // TextureView can report an update before the producer has queued any buffer.
                // Keep the placeholder until PixelCopy actually observes the first buffer.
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
        rootLayout.setBackgroundColor(android.graphics.Color.BLACK)
        // A transparent launch frame keeps the existing task on screen. Keep the
        // TextureView attached (not GONE) so it can establish the display lease.
        if (intent.hasExtra(EXTRA_REQUEST) && intent.getBooleanExtra(EXTRA_ENTER_PIP, false) &&
            !isInPictureInPictureMode) {
            rootLayout.alpha = 0f
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }
        rootLayout.addView(textureView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        connecting = TextView(this).apply {
            gravity = Gravity.CENTER
            text = "连接中…"
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(android.graphics.Color.BLACK)
            isClickable = true // Never pass a tap through the placeholder to an unseen app.
        }
        rootLayout.addView(connecting, FrameLayout.LayoutParams(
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
        button.visibility = android.view.View.GONE
        setContentView(rootLayout)
        acceptIntent(intent)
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

    private fun acceptIntent(incoming: Intent) {
        if (closed || isFinishing) return
        // A pending request is the only way in: no EXTRA_REQUEST => no token => no preview.
        // There is deliberately no direct-launch path that could start a display without
        // the host's confirmation (it used to be reachable through exported=true).
        val request = pending ?: return
        if (!matchesPending(incoming)) return
        request.activity = this
        externalStart++
        applyTarget(request.displayId, request.size,
            incoming.getBooleanExtra(EXTRA_ENTER_PIP, false))
    }

    private fun applyTarget(displayId: Int, size: VdSize, enter: Boolean) {
        if (displayId <= 0) { failPreview("VD_DISPLAY_CHANGED"); return }
        pipArmed = enter && !isInPictureInPictureMode
        if (!pipArmed) showWindowContent()
        if (targetDisplayId != displayId || virtualWidth != size.width ||
            virtualHeight != size.height || virtualDpi != size.dpi) {
            if (targetDisplayId != 0) detach()
            targetDisplayId = displayId
            virtualWidth = size.width
            virtualHeight = size.height
            virtualDpi = size.dpi
            try {
                textureView.surfaceTexture?.setDefaultBufferSize(virtualWidth, virtualHeight)
                fitPreview()
            } catch (error: Exception) {
                failPreview("VD_PIP_SURFACE_FAILED", error)
                return
            }
        }
        attach()
        if (pipArmed) enterPipIfPossible()
        acknowledgePreview()
    }

    private fun failPreview(error: String, cause: Throwable? = null) {
        if (closed) return
        android.util.Log.e(TAG, error, cause)
        pending?.takeIf { it.activity === this }?.finish(failure(error))
        if (!attached) {
            android.widget.Toast.makeText(this, "虚拟屏连接失败：$error", android.widget.Toast.LENGTH_SHORT).show()
            closeWindow()
        }
    }

    private fun revealPreview() {
        connecting.visibility = android.view.View.GONE
        pipButton?.visibility = if (isInPictureInPictureMode) android.view.View.GONE else android.view.View.VISIBLE
        acknowledgePreview()
    }

    private fun acknowledgePreview() {
        val request = pending?.takeIf { it.activity === this } ?: return
        if (!attached || closed || attachedDisplayId != request.displayId) return
        // isInPictureInPictureMode can flip before the full-screen window has shrunk.
        // Wait for onPictureInPictureModeChanged before acknowledging the new window.
        if (rootLayout.alpha == 0f) return
        val pip = isInPictureInPictureMode
        if (pip != request.enterPip || (!pip && !resumed)) return
        if (capturedFrame < 0L && initialCopyError == null && !request.frameWaitExpired) {
            if (!request.waitingForFrame) {
                request.waitingForFrame = true
                ui.postDelayed({
                    if (pending === request) {
                        request.frameWaitExpired = true
                        acknowledgePreview()
                    }
                }, FIRST_FRAME_WAIT_MS)
            }
            return
        }
        request.finish(JsonObject().apply {
            addProperty("ok", true)
            addProperty("displayId", attachedDisplayId)
            addProperty("width", virtualWidth)
            addProperty("height", virtualHeight)
            addProperty("dpi", virtualDpi)
            addProperty("enteredPip", pip)
            addProperty("alreadyInPip", request.alreadyInPip)
            addProperty("reusedPreview", request.reused)
            addProperty("firstFramePending", connecting.visibility == android.view.View.VISIBLE)
            addProperty("firstFramePublished", capturedFrame >= 0L)
            initialCopyError?.let { addProperty("framePublishError", it) }
        })
    }

    /** One serial queue for owner handoffs, including late results after Activity destruction. */
    private fun attach() {
        if (closed || isFinishing || isDestroyed || attached || attachInFlight || inBackground ||
            targetDisplayId <= 0 || current !== this || !::textureView.isInitialized) return
        val st = textureView.surfaceTexture ?: return
        if (!textureView.isAvailable) return
        val generation = surfaceGeneration
        val lease = "$targetDisplayId:$owner:$generation"
        surfaceLease = lease
        val surface = try { Surface(st) } catch (error: Exception) {
            failPreview("VD_PIP_SURFACE_FAILED", error); return
        }
        val width = virtualWidth; val height = virtualHeight; val dpi = virtualDpi
        val expectedId = targetDisplayId
        attachedSurface = surface
        attachInFlight = true
        controlWorker.execute {
            if (closed || generation != surfaceGeneration) return@execute
            val result = runCatching {
                VdHost.attachOwnedSurfaceOnDisplay(surface, width, height, dpi, lease, expectedId)
            }.getOrElse { failure("VD_ATTACH_FAILED") }
            val text = result.get("result")?.takeIf { it.isJsonPrimitive }?.asString
            val success = result.get("ok")?.asBoolean == true && text?.startsWith("OK ") == true &&
                parseDisplayId(text) == expectedId
            if (success) {
                boundLease = lease
                lastDetachFailure = null
            }
            ui.post {
                // detach() queues a release even if the binder call hasn't returned yet.
                if (generation != surfaceGeneration || closed || attachedSurface !== surface) return@post
                attachInFlight = false
                if (success) {
                    streamFrames = VdSurfaceFrames(surface, width, height, "PIXEL_COPY_PIP", expectedId)
                    attached = true
                    attachedDisplayId = expectedId
                    if (capturedFrame >= 0L) revealPreview()
                    if (pipArmed) enterPipIfPossible()
                    acknowledgePreview()
                    scheduleGrab()
                } else {
                    failPreview(result.get("error")?.asString ?: "VD_ATTACH_FAILED")
                }
            }
        }
    }

    private fun parseDisplayId(text: String?): Int = text?.trim()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0

    private fun detach(texture: SurfaceTexture? = null) {
        streamFrames?.close()
        streamFrames = null
        cancelScheduledGrab()
        // FLT-03: loseSnapshots() also invalidates the in-flight PixelCopy token, so attach()
        // can grab again and a late callback from this generation cannot touch the next one.
        loseSnapshots()
        capturedFrame = -1L
        textureFrame = 0L
        initialFrame = false
        initialCopyIssued = false
        initialCopyError = null
        if (!closed && ::connecting.isInitialized) {
            connecting.visibility = android.view.View.VISIBLE
            pipButton?.visibility = android.view.View.GONE
        }
        val lease=surfaceLease
        surfaceGeneration++
        attachInFlight = false
        val surface = attachedSurface
        cancelTouch()
        attached = false; attachedDisplayId = 0; attachedSurface = null
        // Queue even while attach is in flight; never let late attach resurrect a destroyed Activity.
        if (surface != null || texture != null) controlWorker.execute {
            if (surface != null && boundLease == lease) {
                // Do not detach another Activity's lease after a configuration change.
                releaseLease(lease)
            }
            runCatching { surface?.release() }
            runCatching { texture?.release() }
        }
    }

    /** Copy primitives before MotionEvent is recycled; inject edges in one ordered stream. */
    private fun handleTouch(event: MotionEvent): Boolean {
        val displayId = attachedDisplayId
        if (!attached || !initialFrame || displayId <= 0 || closed || isInPictureInPictureMode) return true
        // FLT-04: forward every active pointer (ACTION_POINTER_DOWN/UP included), not only the
        // first one. Android includes the pointer being lifted, so each frame is a full snapshot.
        val count = event.pointerCount
        if (count < 1 || count > VdTouchQueue.MAX_POINTERS) {
            cancelTouch()
            return true
        }
        val ids = IntArray(count) { event.getPointerId(it) }
        val xs = IntArray(count) {
            (event.getX(it) / textureView.width.coerceAtLeast(1) * virtualWidth)
                .roundToInt().coerceIn(0, virtualWidth - 1)
        }
        val ys = IntArray(count) {
            (event.getY(it) / textureView.height.coerceAtLeast(1) * virtualHeight)
                .roundToInt().coerceIn(0, virtualHeight - 1)
        }
        val time = if (event.actionMasked == MotionEvent.ACTION_DOWN) event.downTime else event.eventTime
        for (frame in touchFrames.accept(event.actionMasked, event.actionIndex, ids, xs, ys, time)) {
            inputQueue.offer(surfaceLease, frame.action, displayId, frame.actionIndex,
                frame.pointerIds, frame.xs, frame.ys, frame.time)
        }
        return true
    }

    private fun cancelTouch() {
        val frame = touchFrames.cancel(SystemClock.uptimeMillis()) ?: return
        inputQueue.offer(surfaceLease, frame.action, attachedDisplayId, frame.actionIndex,
            frame.pointerIds, frame.xs, frame.ys, frame.time)
    }

    private fun cancelScheduledGrab() {
        ui.removeCallbacks(grabTick)
        grabScheduled = false
    }

    private fun scheduleGrab() {
        if (closed || !initialFrame || !attached || captureGate.inFlight || grabScheduled ||
            capturedFrame == textureFrame) return
        if (!initialCopyIssued && capturedFrame < 0L) {
            // Texture delivery, attach completion and the PiP transition can arrive in
            // any order. Share PixelCopy with explicit requests and start only once.
            if (resumed || isInPictureInPictureMode) grabOnce()
            return
        }
        if (!resumed || isInPictureInPictureMode) return
        grabScheduled = ui.postDelayed(grabTick, GRAB_INTERVAL_MS)
    }

    private fun completeSnapshots(error: String?) {
        snapshotRequests.forEach { it.finish(error) }
        snapshotRequests.clear()
    }

    private fun loseSnapshots() {
        completeSnapshots("VD_FRAME_SURFACE_LOST")
        inFlightSnapshots.forEach { it.finish("VD_FRAME_SURFACE_LOST") }
        inFlightSnapshots = emptyList()
        // FLT-03: detach() retires the PixelCopy too. Without this the next attach saw
        // captureInFlight/snapshot capacity from the old generation and could never grab.
        captureGate.invalidate()
    }

    private fun enqueueSnapshot(request: SnapshotRequest) {
        if (closed || !attached || (!isInPictureInPictureMode && !resumed)) {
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
        if (captureGate.inFlight) return
        val explicit = snapshotRequests.isNotEmpty()
        val inPip = isInPictureInPictureMode
        if (closed || !attached || (!resumed && !inPip) || !textureView.isAvailable) {
            completeSnapshots("VD_FRAME_PREVIEW_NOT_READY")
            return
        }
        val initialCopy = !initialCopyIssued && initialFrame && capturedFrame < 0L
        if (!explicit && !initialCopy && (inPip || capturedFrame == textureFrame)) return
        if (initialCopy) initialCopyIssued = true
        val surface = attachedSurface?.takeIf { it.isValid } ?: run {
            if (initialCopy) {
                initialCopyError = "VD_FRAME_SURFACE_LOST"
                acknowledgePreview()
            }
            completeSnapshots("VD_FRAME_SURFACE_LOST")
            return
        }
        val generation = surfaceGeneration
        val frame = textureFrame
        val lease=surfaceLease
        // Keep requests that arrive after the copy began for the next frame.
        val batch = snapshotRequests.toList()
        snapshotRequests.clear()
        val lane = streamFrames?.independent
        val idle = lane?.takeScratch()
        val bitmap = if(idle!=null && !idle.isRecycled && idle.width==virtualWidth && idle.height==virtualHeight) idle
            else {
                idle?.recycle()
                runCatching { Bitmap.createBitmap(virtualWidth,virtualHeight,Bitmap.Config.ARGB_8888) }.getOrNull()
            } ?: run {
                if (initialCopy) {
                    initialCopyError = "VD_FRAME_ALLOCATION_FAILED"
                    acknowledgePreview()
                }
                batch.forEach { it.finish("VD_FRAME_ALLOCATION_FAILED") }
                return
            }
        if (!captureGate.begin(generation)) {
            bitmap.recycle()
            batch.forEach { it.finish("VD_FRAME_SURFACE_LOST") }
            return
        }
        inFlightSnapshots = batch
        var completed = false
        fun complete(error: String?, published: VdHost.PublishedFrame? = null) {
            if (completed) return
            completed = true
            val stillCurrent = !closed && attached && generation == surfaceGeneration
            if (!captureGate.complete(generation)) {
                // FLT-03: detach() invalidated this copy. A late callback from the old
                // generation must not clear the new capture's in-flight state, idle bitmap
                // or scheduling; loseSnapshots() already finished this batch.
                batch.forEach { it.finish("VD_FRAME_SURFACE_LOST") }
                bitmap.recycle()
                return
            }
            inFlightSnapshots = emptyList()
            if (stillCurrent && error == null && (resumed || isInPictureInPictureMode) &&
                lane != null && lane === streamFrames?.independent && surfaceLease == lease) {
                lane.releaseScratch(bitmap, ui)
            } else bitmap.recycle()
            if (stillCurrent) {
                if (error == null) {
                    capturedFrame = frame
                    initialCopyError = null
                } else if (initialCopy && error == "VD_FRAME_NO_FRAME") {
                    // Empty displays have no producer. Re-arm only on a new texture update,
                    // including an update that arrived during this copy. No timer or polling.
                    initialCopyIssued = false
                    initialFrame = textureFrame != frame
                } else if (initialCopy) {
                    revealPreview() // Don't obscure a rendered preview if capture is unsupported.
                    initialCopyError = error
                    L("Initial preview frame publication failed: $error")
                }
                acknowledgePreview()
            }
            batch.forEach { request ->
                if (stillCurrent) request.finish(error, published)
                else request.finish("VD_FRAME_SURFACE_LOST")
            }
            if (stillCurrent) {
                if (snapshotRequests.isNotEmpty()) grabOnce() else scheduleGrab()
            }
        }
        try {
            val started = SystemClock.elapsedRealtimeNanos()
            PixelCopy.request(surface,bitmap,{ result ->
                if (closed || generation != surfaceGeneration) {
                    complete("VD_FRAME_SURFACE_LOST")
                } else if (result == PixelCopy.ERROR_SOURCE_NO_DATA) {
                    complete("VD_FRAME_NO_FRAME")
                } else if (result != PixelCopy.SUCCESS) {
                    complete("VD_FRAME_COPY_FAILED_$result")
                } else try {
                    initialFrame = true
                    if (connecting.visibility == android.view.View.VISIBLE) revealPreview()
                    // PixelCopy gives no producer timestamp. This observes its successful callback.
                    val observedUptimeMs = SystemClock.uptimeMillis()
                    val copied = SystemClock.elapsedRealtimeNanos()
                    frameWorker.execute {
                        var published: VdHost.PublishedFrame? = null
                        try {
                            if (!closed && generation == surfaceGeneration && attached) {
                                published = VdHost.encodeAndPublish(jpeg, bitmap, lease, "PIXEL_COPY_PIP",
                                    observedUptimeMs, started, copied) {
                                    !closed && generation == surfaceGeneration && attached && surfaceLease == lease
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
        if (closed || isInPictureInPictureMode || !resumed || targetDisplayId <= 0) return
        // On initial launch the texture is drawn only after Android has sized the PiP.
        // The request itself still waits for surface attachment and the first frame.
        if (!attached && rootLayout.alpha != 0f) return
        pipArmed = false
        try {
            val entered = enterPictureInPictureMode(pipParams(virtualWidth, virtualHeight))
            if (!entered) {
                pipRejected()
            }
            L("enterPip accepted=$entered")
        } catch (error: Throwable) {
            android.util.Log.e(TAG, "enterPip fail: " + error, error)
            pipRejected()
        }
    }

    private fun showWindowContent() {
        if (rootLayout.alpha == 0f) {
            rootLayout.alpha = 1f
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }
    }

    private fun pipRejected() {
        val request = pending?.takeIf { it.activity === this && it.enterPip }
        request?.finish(failure("VD_PIP_REJECTED"))
        if (request != null && !request.reused) closeWindow()
        else {
            showWindowContent()
            android.widget.Toast.makeText(this, "系统暂时无法进入画中画", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (closed || !matchesPending(intent)) return
        setIntent(intent)
        acceptIntent(intent)
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        if (closed || !::rootLayout.isInitialized) return
        streamFrames?.independent?.invalidate()
        // §4.18.2：用户从 PiP 点「全屏」时 isInPip=false ⇒ 关掉自动进小窗，否则会立刻弹回去。
        showWindowContent()
        if (!isInPip) pipArmed = false
        // §4.44.3：进/出 PiP 会改窗口尺寸 ⇒ 立刻重算按钮，并在下一次布局后再兜一次
        // （onPictureInPictureModeChanged 时新 bounds 常常还没套到 View 上）。
        pipButton?.visibility = if (isInPip || connecting.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE
        rootLayout.post { fitPreview(); if (!isInPip) applyAdaptiveButtonSize("pipChanged") }
        // The small window publishes its initial frame, then only explicit reads.
        if (isInPip) { cancelTouch(); cancelScheduledGrab() }
        scheduleGrab()
        acknowledgePreview()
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
        if (closed || !::textureView.isInitialized) return
        inBackground = false
        resumed=true
        L("onResume pip=" + isInPictureInPictureMode + " armed=" + pipArmed + " " + surfaceInfo())
        attach()
        if (pipArmed) enterPipIfPossible()
        acknowledgePreview()
        scheduleGrab()
    }

    override fun onPause() {
        resumed=false; cancelTouch(); cancelScheduledGrab()
        streamFrames?.independent?.invalidate()
        L("onPause pip=" + isInPictureInPictureMode); super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // A hidden/stopped preview has no reliable TextureView producer. Give
        // screenshots back to the reader even if Android keeps this Activity.
        inBackground = true
        if (!closed) detach()
    }

    override fun onStart() {
        super.onStart()
        inBackground = false
        if (!closed) attach()
    }

    private fun closeWindow() {
        retirePreview()
        if (!isFinishing && !isDestroyed) finish()
    }

    private fun retirePreview() {
        if (closed) return
        closed = true
        pipArmed = false
        externalStart++
        pending?.takeIf { it.activity === this }?.finish(failure("VD_PIP_CLOSED"))
        if (current === this) current = null
        detach()
    }

    override fun onDestroy() {
        retirePreview()
        inputQueue.close(); inputWorker.shutdown(); frameWorker.shutdown()
        super.onDestroy()
    }

    private class OpenRequest(val displayId: Int, val size: VdSize, val enterPip: Boolean) {
        val token = java.util.UUID.randomUUID().toString()
        val completion = VdPipResult<JsonObject>()
        var activity: VdPipActivity? = null
        var reused = false
        var alreadyInPip = false
        var waitingForFrame = false
        var frameWaitExpired = false

        fun finish(result: JsonObject) {
            // Timeout ownership stays with open() until its cleanup is run on the UI thread.
            if (completion.complete(result) && pending === this) pending = null
        }
    }

    companion object {
        private val surfaceWorker = Executors.newSingleThreadExecutor { r -> Thread(r,"vd-surface").apply { isDaemon=true } }
        private const val TAG = "VdPip"
        const val EXTRA_W = "w"
        const val EXTRA_H = "h"
        const val EXTRA_DPI = "dpi"
        const val EXTRA_ENTER_PIP = "enterPip"
        private const val GRAB_INTERVAL_MS = 700L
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
        private const val EXTRA_REQUEST = "vdPreviewRequest"
        private const val FIRST_FRAME_WAIT_MS = VdSize.HANDOFF_TIMEOUT_MS
        private const val PREVIEW_TIMEOUT_MS = 5000L
        private const val ROUND_RADIUS_DP = 12

        @Volatile private var current: VdPipActivity? = null

        // pending is UI-thread confined. Lease state is confined to surfaceWorker.
        @Volatile private var pending: OpenRequest? = null
        private var boundLease: String? = null
        private var lastDetachFailure: String? = null

        private fun matchesPending(intent: Intent): Boolean {
            val request = pending ?: return false
            if (request.completion.done) return false
            return VdPreviewLaunchPolicy.accepts(
                intent.hasExtra(EXTRA_REQUEST), intent.getStringExtra(EXTRA_REQUEST), request.token)
        }

        private fun failure(reason: String): JsonObject = JsonObject().apply {
            val code = reason.removePrefix("ERR ").substringBefore(' ').substringBefore(':')
            addProperty("ok", false)
            addProperty("code", code)
            addProperty("error", reason)
            addProperty("err", reason)
        }

        private fun releaseLease(lease: String) {
            val result = runCatching { VdHost.detachOwnedSurface(lease) }
                .getOrElse { failure("VD_DETACH_FAILED") }
            if (result.get("ok")?.asBoolean == true && result.get("result")?.asString == "OK") {
                boundLease = null
                lastDetachFailure = null
            } else {
                lastDetachFailure = result.get("error")?.asString ?: "VD_DETACH_FAILED"
                android.util.Log.w(TAG, "后台画面恢复失败: $lastDetachFailure")
            }
        }

        private fun VdPipActivity.canCapture(displayId: Int) =
            current === this && targetDisplayId == displayId && !closed && !inBackground &&
                attached && (resumed || isInPictureInPictureMode)

        internal fun independentEpoch(displayId: Int): String? =
            current?.takeIf { it.canCapture(displayId) }?.streamFrames?.independent?.epoch(displayId)

        internal fun independentOwner(displayId: Int): String? =
            current?.takeIf { it.canCapture(displayId) && it.streamFrames != null }?.surfaceLease

        internal fun captureIndependent(
            displayId: Int, requestId: String, deadlineNs: Long, trace: Boolean
        ): Bundle? {
            val activity = current?.takeIf { it.targetDisplayId == displayId } ?: return null
            val lease = activity.surfaceLease
            val generation = activity.surfaceGeneration
            val frames = activity.streamFrames ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
            return frames.independent.capture(displayId, requestId, deadlineNs, trace) {
                activity.canCapture(displayId) && activity.surfaceGeneration == generation &&
                    activity.surfaceLease == lease && activity.streamFrames === frames
            }
        }

        internal fun readStreamFrame(
            displayId: Int, region: Rect?, timeoutMs: Int, knownSequence: Long, compare: Boolean, knownEpoch: String
        ): Bundle? {
            val activity = current?.takeUnless { it.closed || it.inBackground } ?: return null
            if (activity.targetDisplayId != displayId) return null
            val lease = activity.surfaceLease
            val generation = activity.surfaceGeneration
            val frames = activity.streamFrames ?: return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
            if (!activity.attached || (!activity.resumed && !activity.isInPictureInPictureMode))
                return VdStreamResult.error("VD_FRAME_PREVIEW_NOT_READY")
            return frames.read(region, timeoutMs, knownSequence, compare, knownEpoch) {
                current === activity && !activity.closed && !activity.inBackground && activity.attached &&
                    activity.targetDisplayId == displayId && activity.surfaceGeneration == generation &&
                    activity.surfaceLease == lease && activity.streamFrames === frames
            }
        }

        /** Explicit captures also work in PiP, where periodic JPEG encoding stays paused. */
        internal fun refreshSnapshot(timeoutMs: Long = VdImageSnapshotter.Options.DEFAULT_READ_TIMEOUT_MILLIS,
            expectedId: Int? = null, trace: android.os.Bundle? = null): SnapshotRefresh? {
            val activity = current?.takeUnless { it.closed || it.inBackground } ?: return null
            if (expectedId != null && activity.targetDisplayId != expectedId) return null
            if (Looper.myLooper() == Looper.getMainLooper()) return SnapshotRefresh(error = "VD_FRAME_MAIN_THREAD_WAIT")
            val request = SnapshotRequest()
            val queued = if (trace != null) SystemClock.elapsedRealtimeNanos() else 0
            if (!activity.ui.post {
                    trace?.putLong("uiQueueNs", SystemClock.elapsedRealtimeNanos() - queued)
                    if (expectedId != null && activity.targetDisplayId != expectedId) request.finish("VD_DISPLAY_CHANGED")
                    else activity.enqueueSnapshot(request)
                }) {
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

        fun previewDisplayId(): Int? = pending?.displayId ?: current?.targetDisplayId?.takeIf { it > 0 }

        fun isRunningInPip(): Boolean = current?.isInPictureInPictureMode == true

        fun isPreviewActive(): Boolean = current?.let { !it.closed && !it.inBackground } == true

        fun isRunning(): Boolean = current != null

        private fun pipParams(width: Int, height: Int): PictureInPictureParams {
            val rational = when {
                width * 239 < height * 100 -> Rational(100, 239)
                width * 100 > height * 239 -> Rational(239, 100)
                else -> Rational(width, height)
            }
            val builder = PictureInPictureParams.Builder().setAspectRatio(rational)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setSeamlessResizeEnabled(false)
            return builder.build()
        }

        /** Call from a worker after startSized has returned actual geometry and ID. */
        fun open(context: Context, intent: Intent, displayId: Int): JsonObject {
            if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_PIP_MAIN_THREAD_WAIT")
            if (displayId <= 0) return failure("VD_DISPLAY_CHANGED")
            val size = try {
                VdSize.resolve(intent.getIntExtra(EXTRA_W, -1), intent.getIntExtra(EXTRA_H, -1),
                    intent.getIntExtra(EXTRA_DPI, -1), -1, -1, -1)
            } catch (_: IllegalArgumentException) { return failure("VD_INVALID_SIZE") }
            val request = OpenRequest(displayId, size, intent.getBooleanExtra(EXTRA_ENTER_PIP, false))
            val main = Handler(Looper.getMainLooper())
            if (!main.post {
                if (request.completion.done) return@post
                if (pending != null) {
                    request.finish(failure("VD_PIP_BUSY"))
                    return@post
                }
                pending = request
                val active = current?.takeUnless { it.closed || it.isFinishing || it.isDestroyed }
                request.reused = active != null && active.targetDisplayId == displayId
                request.alreadyInPip = request.reused && active?.isInPictureInPictureMode == true
                try {
                    if (active != null && !active.inBackground &&
                        (if (active.isInPictureInPictureMode) request.enterPip else active.resumed)) {
                        // singleTask startActivity would first maximize a live PiP.
                        request.activity = active
                        active.externalStart++
                        active.applyTarget(displayId, size, request.enterPip)
                    } else {
                        val launch = Intent(intent).putExtra(EXTRA_REQUEST, request.token)
                        if (request.enterPip) launch.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        context.startActivity(launch)
                    }
                } catch (error: Exception) {
                    android.util.Log.e(TAG, "PiP launch failed", error)
                    request.finish(failure("VD_PIP_LAUNCH_FAILED"))
                }
            }) return failure("VD_PIP_QUEUE_UNAVAILABLE")
            val result = request.completion.await(PREVIEW_TIMEOUT_MS, failure("VD_PIP_TIMEOUT"),
                failure("VD_PIP_INTERRUPTED"))
            if (result.get("ok")?.asBoolean != true) main.post {
                if (pending === request) {
                    pending = null
                    if (!request.reused) request.activity?.closeWindow()
                }
            }
            return result
        }

        /** An ordered barrier observes the detach result, including attach/close races. */
        fun closePreview(): JsonObject {
            if (Looper.myLooper() == Looper.getMainLooper()) return failure("VD_PIP_MAIN_THREAD_WAIT")
            val result = VdPipResult<JsonObject>()
            if (!Handler(Looper.getMainLooper()).post {
                if (result.done) return@post
                val activity = current
                val expectedId = activity?.targetDisplayId?.takeIf { it > 0 } ?: pending?.displayId
                val wasOpen = activity != null || pending != null
                pending?.finish(failure("VD_PIP_CLOSED"))
                activity?.closeWindow()
                surfaceWorker.execute {
                    if (!wasOpen) boundLease?.let { releaseLease(it) }
                    val error = lastDetachFailure
                    // A no-op close never binds or creates a virtual display.
                    val status = if (expectedId != null && error == null) VdHost.statusForDisplay(expectedId) else null
                    result.complete(VdPipCloseResult.build(wasOpen, expectedId, error, status))
                }
            }) return failure("VD_PIP_QUEUE_UNAVAILABLE")
            return result.await(PREVIEW_TIMEOUT_MS, failure("VD_PIP_CLOSE_TIMEOUT"), failure("VD_PIP_INTERRUPTED"))
        }

        fun closeAndQueueDisplayStop(stop: Runnable): Boolean = Handler(Looper.getMainLooper()).post {
            pending?.finish(failure("VD_PIP_CLOSED"))
            current?.closeWindow()
            surfaceWorker.execute {
                stop.run()
                boundLease = null
                lastDetachFailure = null
            }
        }

        fun requestFinish(): Boolean {
            val activity = current ?: return false
            activity.runOnUiThread { activity.closeWindow() }
            return true
        }
    }
}
