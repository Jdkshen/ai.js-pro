package com.jdkshen.aijspro.vd

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.jdkshen.aijspro.R

/**
 * User-opened, opaque activity for existing sessions when a system page hides
 * overlays. The header stays outside the movable windows, even at maximum zoom.
 */
class VdPreviewActivity : Activity() {
    private lateinit var viewport: FrameLayout
    private lateinit var switches: LinearLayout
    private lateinit var empty: View
    private val slotsChanged: () -> Unit = { refreshSlots() }

    @Suppress("DEPRECATION") // Keep pre-edge-to-edge system bars consistent with the preview.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ink = getColor(R.color.host_on_surface)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.host_surface))
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        val lightBars = resources.getBoolean(R.bool.host_light_system_bars)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
        ViewCompat.setOnApplyWindowInsetsListener(page) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(4))
        }
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_back_black_48dp)
            imageTintList = ColorStateList.valueOf(ink)
            background = pill(0)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "返回"
            setOnClickListener { finish() }
        }, dp(48), dp(48))
        header.addView(TextView(this).apply {
            text = "应用内预览"
            textSize = 17f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        switches = LinearLayout(this)
        header.addView(switches)
        page.addView(header, -1, -2)

        viewport = FrameLayout(this)
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
            addView(TextView(context).apply {
                text = "当前没有已打开的小窗"
                setTextColor(ink)
                textSize = 18f
            })
            addView(TextView(context).apply {
                text = "请到 AI.js Pro 侧栏的「虚拟屏」页面打开小窗。"
                setTextColor(ink)
                gravity = Gravity.CENTER
                textSize = 14f
                setPadding(0, dp(8), 0, dp(24))
            })
            addView(action("打开 AI.js Pro") {
                val entry = packageManager.getLaunchIntentForPackage(packageName) ?: return@action
                startActivity(entry.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                finish()
            })
        }
        viewport.addView(empty, -1, -1)
        page.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
    }

    override fun onResume() {
        super.onResume()
        VdFloatingPreview.onSlotsChanged = slotsChanged
        VdFloatingPreview.hostVisible(viewport)
        refreshSlots()
    }

    override fun onStop() {
        if (VdFloatingPreview.onSlotsChanged === slotsChanged) VdFloatingPreview.onSlotsChanged = null
        VdFloatingPreview.hostStopped(viewport)
        super.onStop()
    }

    private fun refreshSlots() {
        val slots = VdFloatingPreview.previewSlots()
        empty.visibility = if (slots.isEmpty()) View.VISIBLE else View.GONE
        switches.removeAllViews()
        for (slot in slots) {
            val button = action("屏 $slot") {
                if (!VdFloatingPreview.focusSlot(slot)) refreshSlots()
            }
            button.contentDescription = "显示屏 $slot"
            switches.addView(button, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(4) })
        }
    }

    private fun action(label: String, click: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(getColor(R.color.host_on_surface))
        textSize = 14f
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(9), 0, dp(9), 0)
        background = pill(0x22858dba)
        setOnClickListener { click() }
    }

    private fun pill(color: Int) = RippleDrawable(ColorStateList.valueOf(0x336f79bd),
        GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(color)
        }, null)

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
