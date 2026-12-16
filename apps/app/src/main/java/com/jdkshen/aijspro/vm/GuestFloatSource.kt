package com.jdkshen.aijspro.vm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.jdkshen.aijspro.vm.GuestFloatLayout.Point
import com.jdkshen.aijspro.vm.GuestFloatLayout.Size
import java.io.IOException

/** A window belongs to the original connection, not just a backend name or port. */
internal class GuestFloatSource(private val context: Context, val backend: String) {
    data class Frame(val bitmap: Bitmap, val original: Size)

    private val vmos = when (backend) {
        "vmos" -> VmosGuestVm.instance()
        "internal" -> null
        else -> throw IllegalArgumentException("未知的虚拟机类型")
    }
    private val session = if (vmos == null) AndroidGuestVm.floatingSession(context) else null
    private val lite = session?.first
    val incremental = session?.second == true
    private var sinceSeq = -1L
    val token: Any = vmos ?: checkNotNull(lite)

    fun connected(): Boolean = try {
        if (vmos != null) VmosGuestVm.instance() === vmos else AndroidGuestVm.floatingSession(context).first == lite
    } catch (_: Exception) {
        false
    }

    fun capture(): Frame? {
        val previous = sinceSeq
        // On a failed read the panel discards its bitmap. Always request a full frame next.
        sinceSeq = -1L
        val preview = if (incremental) AndroidGuestVm.preview(context, checkNotNull(lite), previous, fast = true) else null
        val bytes = when {
            preview != null -> preview.jpeg ?: preview.png ?: run { sinceSeq = previous; return null }
            vmos == null -> AndroidGuestVm.screen(context, checkNotNull(lite))
            else -> VmosGuestVm.withAdb(context, vmos, 12, GuestAdb::screenshot)
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val original = Size(options.outWidth, options.outHeight)
        require(original.width > 0 && original.height > 0) { "画面尺寸无效" }
        // Keep the original pixel space for input, regardless of decoded preview resolution.
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(original.width, original.height) / options.inSampleSize > 1920) {
            options.inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IOException("无法解码虚拟机画面")
        sinceSeq = preview?.frameSeq ?: -1L
        return Frame(bitmap, original)
    }

    fun touch(start: Point, end: Point, valid: () -> Boolean) {
        if (vmos != null) {
            command(if (start == end) "input tap ${start.x} ${start.y}"
                else "input swipe ${start.x} ${start.y} ${end.x} ${end.y} 240", valid)
        } else if (start == end) {
            AndroidGuestVm.tap(context, start.x, start.y, checkNotNull(lite))
        } else {
            AndroidGuestVm.swipe(context, start.x, start.y, end.x, end.y, checkNotNull(lite))
        }
    }

    fun navigation(home: Boolean, valid: () -> Boolean) {
        if (vmos != null) command(if (home) "input keyevent KEYCODE_HOME" else "input keyevent KEYCODE_BACK", valid)
        else AndroidGuestVm.key(context, if (home) "home" else "back", checkNotNull(lite))
    }

    private fun command(text: String, valid: () -> Boolean) {
        val result = VmosGuestVm.withAdb(context, checkNotNull(vmos), 12) {
            // A transfer may have held this connection since the click was queued.
            if (valid()) it.shell(text) else null
        } ?: return
        if (result.exitCode != 0) throw IOException("虚拟机未接受输入")
    }
}
