package com.jdkshen.aijspro.vd

import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.stardust.view.accessibility.AccessibilityService

/** "input text" targets the editable cursor on this screen. Never use the global IME or clipboard. */
internal object VdFocusedInput {
    const val METHOD = "vd.focusedInput"

    // Display ownership lives in the app process; accessibility lives in :script.
    fun dispatch(context: android.content.Context, id: Int, insertion: String) {
        require(id > 0 && insertion.isNotEmpty() && insertion.length <= 4096) { "VD_INVALID_TEXT" }
        val status = VdHost.statusForDisplay(id)
        check(status["ok"]?.asBoolean == true && status["displayId"]?.asInt == id) { "VD_DISPLAY_CHANGED" }
        val uri = android.net.Uri.parse("content://" + context.packageName + ".mcp.automation")
        val result = context.contentResolver.call(uri, METHOD, insertion, Bundle().apply {
            putInt("displayId", id)
        })
        check(result?.getInt("displayId", -1) == id) { "VD_TEXT_NOT_CONFIRMED" }
    }

    fun append(id: Int, insertion: String) {
        require(id > 0 && insertion.isNotEmpty() && insertion.length <= 4096) { "VD_INVALID_TEXT" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) error("VD_WINDOW_UNAVAILABLE")
        appendOnDisplay(id, insertion)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    @Suppress("DEPRECATION")
    private fun appendOnDisplay(id: Int, insertion: String) {
        val service = AccessibilityService.instance ?: error("VD_ACCESSIBILITY_UNAVAILABLE")
        val windows = service.windowsOnAllDisplays[id].orEmpty()
        try {
            val top = windows.firstOrNull {
                it.displayId == id && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
            } ?: error("VD_WINDOW_UNAVAILABLE")
            val root = top.root ?: error("VD_WINDOW_UNAVAILABLE")
            try {
                val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: error("VD_NO_INPUT_FOCUS")
                try {
                    check(node.refresh() && node.windowId == top.id && node.isFocused && node.isEditable &&
                        node.isVisibleToUser && node.isEnabled && !node.isPassword) { "VD_NO_EDITABLE_FOCUS" }
                    val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
                    val a = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
                    val b = node.textSelectionEnd.takeIf { it in 0..current.length } ?: a
                    val start = minOf(a, b)
                    val updated = current.replaceRange(start, maxOf(a, b), insertion)
                    check(updated.length <= 65536) { "VD_TEXT_TOO_LONG" }
                    check(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                    })) { "VD_TEXT_REJECTED" }
                    check(node.refresh() && node.text?.toString() == updated) { "VD_TEXT_NOT_CONFIRMED" }
                    if (b != current.length && node.isFocused) {
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + insertion.length)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + insertion.length)
                        })
                    }
                } finally { if (node !== root) node.recycle() }
            } finally { root.recycle() }
        } finally { windows.forEach { it.recycle() } }
    }
}
