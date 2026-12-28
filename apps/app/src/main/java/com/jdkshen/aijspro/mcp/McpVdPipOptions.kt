package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.jdkshen.aijspro.vd.VdSize

/** Validate before starting an Activity or requesting any virtual-display resources. */
internal data class McpVdPipOptions(
    val on: Boolean, val width: Int, val height: Int, val dpi: Int,
    val fullscreen: Boolean, val force: Boolean, val systemPip: Boolean = false,
) {
    val enterPip: Boolean get() = !fullscreen

    // Zero preserves an omitted field. VdHost supplies the phone geometry only
    // for a new display, and an existing screen inherits its own dimensions.
    companion object {
        const val MAX_SIDE = VdSize.MAX_EDGE
        const val MAX_DPI = VdSize.DPI_MAX
        const val MAX_PIXELS = VdSize.MAX_PIXELS

        fun parse(args:JsonObject):McpVdPipOptions {
            fun bool(name:String,fallback:Boolean):Boolean {
                val value=args.get(name)?:return fallback
                if(value.isJsonPrimitive) {
                    val p=value.asJsonPrimitive
                    if(p.isBoolean)return p.asBoolean
                    // Preserve raw legacy callers; the published schema uses JSON booleans.
                    if(p.isString)when(p.asString.trim().lowercase()){"true"->return true;"false"->return false}
                }
                throw McpToolArgException("参数 $name 必须是布尔值 true/false")
            }
            fun int(name:String,max:Int):Int {
                val value=args.get(name)?:return 0
                val result=if(value.isJsonPrimitive&&(value.asJsonPrimitive.isNumber||value.asJsonPrimitive.isString))
                    runCatching{value.asString.takeIf { it.length <= 64 }?.toBigDecimal()?.intValueExact()}.getOrNull()else null
                if(result==null||result !in 1..max)throw McpToolArgException("参数 $name 必须是1..${max}的整数")
                return result
            }
            val width = int("w", MAX_SIDE)
            val height = int("h", MAX_SIDE)
            if (width.toLong() * height > MAX_PIXELS) throw McpToolArgException("参数 w*h 不能超过 $MAX_PIXELS 像素")
            return McpVdPipOptions(bool("on", true), width, height, int("dpi", MAX_DPI),
                bool("fullscreen", false), bool("force", false), bool("systemPip", false))
        }
    }
}
