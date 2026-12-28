package com.jdkshen.aijspro.mcp

import com.stardust.autojs.runtime.exception.ScriptInterruptedException

/** 脚本能任意构造异常消息。当前引擎和跨进程回执都传递真实中断类型。 */
internal object McpRunOutcome {
    fun isInterrupt(error: Throwable, legacyQuickJs: Boolean = false): Boolean {
        if (ScriptInterruptedException.causedByInterrupted(error)) return true
        // 旧 QuickJS 连接器仅在调用端明确指定旧协议时匹配完整原生哨兵。
        if (!legacyQuickJs || error.cause != null) return false
        return when (error.javaClass) {
            RuntimeException::class.java -> error.message == "Script execution interrupted"
            IllegalStateException::class.java -> error.message == "JS execution Interrupted by user"
            else -> false
        }
    }
}
