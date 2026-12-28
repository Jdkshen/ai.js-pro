package com.jdkshen.aijspro.mcp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jdkshen.aijspro.vd.VdHost
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt

/** Export sequential samples, never switch a window, attach a surface or synthesize input. */
internal object McpVdCompare {
    private const val COLUMN = 472
    private const val GUTTER = 16
    private const val TOP = 66
    private const val MAX_HEIGHT = 1024
    internal data class Screen(val slot: Int, val id: Int, val w: Int, val h: Int, val dpi: Int) {
        private val scale = minOf(COLUMN.toDouble() / w, MAX_HEIGHT.toDouble() / h)
        val width = (w * scale).roundToInt().coerceIn(1, COLUMN)
        val height = (h * scale).roundToInt().coerceIn(1, MAX_HEIGHT)
    }

    internal fun screens(status: JsonObject): List<Screen> =
        status.getAsJsonArray("screens").map { it.asJsonObject }.filter { it["ok"].asBoolean }.map {
            Screen(it["slot"].asInt, it["displayId"].asInt, it["width"].asInt, it["height"].asInt, it["dpi"].asInt)
        }.sortedBy { it.slot }

    private fun fail(code: String, message: String) =
        ToolkitIo.json("ok" to false, "code" to code, "error" to message)

    fun save(args: JsonObject, root: File?, store: File?, downloads: File?): JsonObject {
        if (root == null || store == null) throw McpToolArgException("对比截图需要操作目录")
        val path = args["outPath"]?.let {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) throw McpToolArgException("outPath 需要字符串")
            it.asString
        }.orEmpty()
        val status = McpVdTool.withDisplayLifecycle { VdHost.listScreens() }
        if (McpVdTool.isFailure(status)) return status
        val screens = screens(status)
        if (screens.size < 2) return fail("VD_COMPARE_NEEDS_SCREENS", "请先启动至少两块虚拟屏")
        return try {
            val output = McpVdOutput(root, store, downloads = downloads)
            val target = output.target(path)
            val width = (COLUMN + GUTTER) * screens.size + GUTTER
            val height = screens.maxOf { it.height } + TOP + GUTTER
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(image)
                canvas.drawColor(0xFF161821.toInt())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    color = 0xFFE7E6FC.toInt()
                    textSize = 23f
                    textAlign = Paint.Align.CENTER
                }
                val frames = JsonArray()
                val dir = target.file.parentFile ?: throw IOException("缺少输出目录")
                val part = File.createTempFile(".vd-compare-", ".part", dir)
                try {
                    for ((i, s) in screens.withIndex()) {
                        val reply = McpVdTool.withDisplayLifecycle {
                            VdHost.withTarget(s.slot, s.id) { VdHost.saveJpeg(part.absolutePath, true) }
                        }
                        val frame = reply.getAsJsonObject("frame")
                        if (reply["ok"]?.asBoolean != true || frame == null ||
                            frame["displayId"]?.asInt != s.id || reply["path"]?.asString != part.absolutePath ||
                            reply["bytes"]?.asLong != part.length()) {
                            return fail(reply["code"]?.asString ?: "VD_COMPARE_FRAME_FAILED",
                                reply["error"]?.asString ?: "未取得目标屏画面").apply {
                                    addProperty("slot", s.slot)
                                    addProperty("displayId", s.id)
                                }
                        }
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = Integer.highestOneBit(maxOf(1, minOf(s.w / s.width, s.h / s.height)))
                        }
                        val bitmap = BitmapFactory.decodeFile(part.path, options) ?: throw IOException("无法解码虚拟屏画面")
                        val center = GUTTER + i * (COLUMN + GUTTER) + COLUMN / 2
                        val left = center - s.width / 2
                        try {
                            canvas.drawText("屏 ${s.slot}    ${s.w} × ${s.h}   ·   ${s.dpi} dpi", center.toFloat(), 43f, paint)
                            canvas.drawBitmap(bitmap, null, Rect(left, TOP, left + s.width, TOP + s.height), paint)
                        } finally { bitmap.recycle() }
                        frames.add(ToolkitIo.json("slot" to s.slot, "displayId" to s.id,
                            "width" to s.w, "height" to s.h, "dpi" to s.dpi, "frame" to frame))
                        Files.delete(part.toPath())
                    }
                    part.outputStream().use {
                        if (!image.compress(Bitmap.CompressFormat.JPEG, 91, it)) throw IOException("无法编码对比图")
                    }
                    val bytes = part.length()
                    if (bytes <= 0) throw IOException("对比图为空")
                    McpVdTool.withDisplayLifecycle {
                        for (screen in screens) {
                            val current = VdHost.statusForDisplay(screen.id)
                            if (current["ok"]?.asBoolean != true || current["slot"]?.asInt != screen.slot)
                                return@withDisplayLifecycle fail("VD_DISPLAY_CHANGED", "生成对比图时虚拟屏发生变化")
                        }
                        Files.move(part.toPath(), target.file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING)
                        output.afterSave(target, bytes)
                        ToolkitIo.json("ok" to true, "op" to "vdcompare", "path" to target.file.absolutePath,
                            "bytes" to bytes, "width" to width, "height" to height, "screens" to frames)
                    }
                } finally { Files.deleteIfExists(part.toPath()) }
            } finally { image.recycle() }
        } catch (e: IOException) {
            fail("VD_FRAME_WRITE_FAILED", e.message.orEmpty())
        } catch (e: SecurityException) {
            fail("INVALID_PATH", e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            fail("INVALID_PATH", e.message.orEmpty())
        }
    }
}
