package com.jdkshen.aijspro.vd

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Reading a comparison frame never attaches a Surface or focuses a task. */
internal object VdThumbnail {
    private const val LONG_EDGE = 540

    fun read(slot: Int, id: Int): JSONObject {
        val result = JSONObject().put("ok", false).put("slot", slot).put("displayId", id)
        val status = VdHost.statusForDisplay(id)
        if (status["ok"]?.asBoolean != true || status["slot"]?.asInt != slot)
            return result.put("error", "虚拟屏已变化，请刷新")
        return try {
            val edge = maxOf(status["width"].asInt, status["height"].asInt)
            val options = BitmapFactory.Options().apply {
                inSampleSize = Integer.highestOneBit(maxOf(1, edge / LONG_EDGE))
            }
            val original = ParcelFileDescriptor.AutoCloseInputStream(VdHost.scriptFrame(id)).use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return result.put("error", "尚未收到画面")
            val bytes = ByteArrayOutputStream()
            try {
                val ratio = minOf(1.0, LONG_EDGE.toDouble() / maxOf(original.width, original.height))
                val resized = Bitmap.createScaledBitmap(original,
                    (original.width * ratio).roundToInt().coerceAtLeast(1),
                    (original.height * ratio).roundToInt().coerceAtLeast(1), true)
                try {
                    check(resized.compress(Bitmap.CompressFormat.JPEG, 84, bytes))
                } finally { if (resized !== original) resized.recycle() }
            } finally { original.recycle() }
            if (VdHost.statusForDisplay(id)["slot"]?.asInt != slot)
                return result.put("error", "虚拟屏已变化，请刷新")
            result.put("jpeg", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)).put("ok", true)
        } catch (e: Exception) {
            result.put("error", if (e.message.orEmpty().contains("NO_FRAME")) "尚未收到画面" else "画面暂不可用，请刷新")
        }
    }
}
