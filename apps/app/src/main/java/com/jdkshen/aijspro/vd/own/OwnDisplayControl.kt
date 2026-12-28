package com.jdkshen.aijspro.vd.own

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Process
import android.util.Base64
import android.util.Log
import com.jdkshen.aijspro.mcp.McpVdTool
import com.jdkshen.aijspro.vd.VdHost
import com.stardust.autojs.components.ComponentRuntime
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Private channel for the Flutter virtual display page. Never published as a script or MCP tool. */
object OwnDisplayControl {
    private const val TAG = "OwnDisplayControl"
    private val sessions = OwnDisplaySessions()

    // Called on the same serial worker as the existing page. Component extraction, Dex
    // loading, display inventory and preview encoding all stay off the main thread.
    @JvmStatic fun handle(activity: Activity, args: JSONObject): JSONObject {
        val app = activity.applicationContext
        val pref = app.getSharedPreferences("virtual_display_page", Context.MODE_PRIVATE)
        val mode = if (pref.getString("mode", SHELL) == OWN) OWN else SHELL
        return try {
            val request = OwnRequest.read(args)
            val starting = request.op == "start" && mode == OWN
            if (starting || (request.op == "select" && mode == SHELL && request.mode == OWN)) {
                check(Build.VERSION.SDK_INT >= 26) { "自有屏需要 Android 8.0 或更高版本" }
                // The passive inventory never starts or requests an ADB or Shizuku service.
                McpVdTool.withDisplayLifecycle { checkShellIdle(VdHost.listScreens()) }
            }
            val component = if (starting) CardFactory.load(app) else null
            val pending = FutureTask {
                check(!activity.isFinishing && !activity.isDestroyed) { "页面已经关闭" }
                sessions.handle(activity, request, mode, app.applicationInfo.uid,
                    present = { id -> app.getSystemService(DisplayManager::class.java)
                        .getDisplay(id)?.isValid == true },
                    save = { pref.edit().putString("mode", it).apply() },
                    open = { checkNotNull(component).open(activity) })
            }
            activity.runOnUiThread(pending)
            val (reply, frame) = try {
                pending.get(8, TimeUnit.SECONDS)
            } catch (timeout: TimeoutException) {
                pending.cancel(false)
                if (starting) activity.runOnUiThread { detach(activity) }
                error("等待自有屏响应超时，请刷新")
            }
            if (request.op == "frame") {
                check(frame == null || frame.size <= 256 * 1024) { "自有屏预览超过传输上限" }
                reply.put("image", if (frame == null) "" else Base64.encodeToString(frame, Base64.NO_WRAP))
            }
            reply
        } catch (error: Exception) {
            var cause: Throwable = error
            while (cause is ExecutionException || cause is InvocationTargetException)
                cause = cause.cause ?: break
            Log.w(TAG, "自有屏操作失败", cause)
            JSONObject().put("ok", false).put("mode", mode)
                .put("error", cause.message ?: "自有屏操作失败，请刷新")
        }
    }

    /** Called by the owning Activity on the UI thread, even if the Flutter channel is gone. */
    @JvmStatic fun detach(activity: Activity) {
        runCatching { sessions.detach(activity) }.onFailure { Log.w(TAG, "释放自有屏失败", it) }
    }
}

// Resolve the complete interface before starting anything. The shared component cache
// stores only the factory class; it never retains a presentation, display or Activity.
private class CardFactory(type: Class<*>) {
    private val start = type.getMethod("start", Context::class.java)
    private val displayId = type.getMethod("displayId")
    private val ownerUid = type.getMethod("ownerUid")
    private val isAlive = type.getMethod("isAlive")
    private val stepNumber = type.getMethod("step")
    private val advanceCard = type.getMethod("advance")
    private val readFrame = type.getMethod("frame")
    private val closeCard = type.getMethod("close")

    fun open(context: Context): OwnScreen {
        check(Process.myUid() == context.applicationInfo.uid) { "自有屏只能在应用进程启动" }
        val card = checkNotNull(start.invoke(null, context))
        return object : OwnScreen {
            override val id get() = displayId.invoke(card) as Int
            override val uid get() = ownerUid.invoke(card) as Int
            override val alive get() = isAlive.invoke(card) as Boolean
            override val step get() = stepNumber.invoke(card) as Int
            override fun advance() { advanceCard.invoke(card) }
            override fun frame() = readFrame.invoke(card) as ByteArray?
            override fun close() { closeCard.invoke(card) }
        }
    }

    companion object {
        fun load(app: Context): CardFactory {
            val type = ComponentRuntime.loadDefault(app, "own-display", null, null)
            check(type is Class<*> && type.name == "com.jdkshen.aijspro.owndisplay.component.OwnDisplayComponent") {
                "自有界面显示组件版本不兼容"
            }
            return CardFactory(type)
        }
    }
}
