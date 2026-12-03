package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** Validate before starting an Activity or requesting any virtual-display resources. */
internal data class McpVdPipOptions(val on:Boolean,val width:Int,val height:Int,val dpi:Int,val fullscreen:Boolean) {
    val enterPip:Boolean get()=!fullscreen
    companion object {
        const val DEFAULT_WIDTH=1200
        const val DEFAULT_HEIGHT=2652
        const val DEFAULT_DPI=520
        const val MAX_SIDE=8192
        const val MAX_DPI=1600
        const val MAX_PIXELS=16777216L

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
            fun int(name:String,fallback:Int,max:Int):Int {
                val value=args.get(name)?:return fallback
                val result=if(value.isJsonPrimitive&&(value.asJsonPrimitive.isNumber||value.asJsonPrimitive.isString))
                    runCatching{value.asString.toBigDecimal().intValueExact()}.getOrNull()else null
                if(result==null||result !in 1..max)throw McpToolArgException("参数 $name 必须是1..${max}的整数")
                return result
            }
            val width=int("w",DEFAULT_WIDTH,MAX_SIDE);val height=int("h",DEFAULT_HEIGHT,MAX_SIDE)
            if(width.toLong()*height>MAX_PIXELS)throw McpToolArgException("参数 w*h 不能超过${MAX_PIXELS}像素")
            return McpVdPipOptions(bool("on",true),width,height,int("dpi",DEFAULT_DPI,MAX_DPI),bool("fullscreen",false))
        }
    }
}
