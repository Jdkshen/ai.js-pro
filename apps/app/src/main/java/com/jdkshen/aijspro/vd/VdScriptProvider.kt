package com.jdkshen.aijspro.vd

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import com.google.gson.JsonObject
import com.jdkshen.aijspro.mcp.McpVdTool

/**
 * Same-UID route from :script / :node24_* to the display owner. No MCP server required.
 *
 * SEC-03: the UID is not the whole boundary. Every request must carry the live host `runId`
 * (ScriptUiDisplay.authRunId) whose display is the only one this run may capture or drive.
 */
class VdScriptProvider : ContentProvider() {
    override fun onCreate() = true

    private fun requireOwner() {
        check(Binder.getCallingUid() == Process.myUid()) { "Same UID required" }
    }

    private fun requireRun(displayId: Int, runId: String?) {
        VdScriptTasks.denial(displayId, runId)?.let { throw SecurityException(it) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireOwner()
        val a = requireNotNull(extras)
        val id = a.getInt("displayId", -1)
        require(id > 0) { "VD_INVALID_DISPLAY" }
        requireRun(id, a.getString("runId"))
        if (method == "captureIndependent") {
            return VdIndependentRead.read(id, a) { requireRun(id, a.getString("runId")) }
        }
        if (method == "traceScriptFrame") {
            val requestId = requireNotNull(a.getString("requestId"))
            require(requestId.length in 1..96)
            val reply = Bundle().apply {
                putInt("displayId", id)
                putString("requestId", requestId)
            }
            val sink = com.stardust.autojs.execution.IScriptFrameSink.Stub.asInterface(a.getBinder("sink"))
            require(sink != null && Binder.getCallingPid() != Process.myPid())
            VdHost.scriptFrame(id, reply).use { pipe ->
                requireRun(id, a.getString("runId"))
                sink.deliverJpeg(requestId, pipe)
            }
            return reply
        }
        if (method == "frameStream") {
            val result = VdStreamReads.read(id, a)
            requireRun(id, a.getString("runId"))
            return result.apply { putInt("displayId", id) }
        }
        fun number(key: String): Int = a.getInt(key, -1).also { require(a.containsKey(key)) { "VD_INVALID_ARGUMENT" } }
        if (method == "foreground") return Bundle().apply {
            putInt("displayId", id)
            putString("component", VdHost.scriptForeground(id))
        }
        val result = when (method) {
            "tap" -> VdHost.tap(number("x"), number("y"), id)
            "swipe" -> VdHost.scriptSwipe(id, number("x"), number("y"), number("toX"), number("toY"), number("ms"))
            "key" -> VdHost.scriptKey(id, arg.orEmpty())
            "gesture" -> VdHost.scriptGesture(id, a)
            "cancelGesture" -> VdHost.cancelScriptGesture(id, requireNotNull(a.getBinder("token")))
            "text" -> {
                VdFocusedInput.dispatch(requireNotNull(context), id, requireNotNull(arg))
                JsonObject().apply { addProperty("ok", true) }
            }
            "launch", "launchComponent", "launchPlugin" -> {
                val plugin = method == "launchPlugin"
                val requested = when {
                    method == "launchComponent" -> android.content.ComponentName.unflattenFromString(arg.orEmpty())
                        ?: error("VD_INVALID_SELECTION")
                    plugin && a.containsKey("pluginEntry") ->
                        android.content.ComponentName.unflattenFromString(a.getString("pluginEntry").orEmpty())
                            ?.takeIf { it.packageName == arg } ?: error("VD_PLUGIN_UI_UNSUPPORTED")
                    else -> null
                }
                val component = VirtualDisplayControl.launcher(requireNotNull(context),
                    requested?.packageName ?: arg.orEmpty(), if (plugin) requested else null)
                    ?: error(if (requested != null && plugin) "VD_PLUGIN_UI_UNSUPPORTED" else "VD_APP_NOT_FOUND")
                check(requested == null || requested == android.content.ComponentName.unflattenFromString(component)) {
                    "VD_NOT_LAUNCHER_COMPONENT"
                }
                McpVdTool.withDisplayLifecycle {
                    VdHost.withTarget(null, id) {
                        McpVdTool.resumeOrLaunch(JsonObject().apply {
                            addProperty("component", component)
                            addProperty("user", Process.myUid() / 100000)
                            addProperty("display", id)
                            addProperty("action", Intent.ACTION_MAIN)
                        }, plugin = plugin)
                    }
                }
            }
            else -> throw IllegalArgumentException("VD_UNSUPPORTED_OPERATION")
        }
        check(result.get("ok")?.asBoolean == true) {
            if (method == "launchPlugin") result.get("code")?.asString ?: "VD_PLUGIN_LAUNCH_FAILED"
            else result.get("error")?.asString ?: "VD_ACTION_FAILED"
        }
        return Bundle().apply { putInt("displayId", id) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        requireOwner()
        val id = uri.lastPathSegment?.toIntOrNull() ?: -1
        require(mode == "r" && id > 0) { "VD_INVALID_DISPLAY" }
        requireRun(id, uri.getQueryParameter("runId"))
        return VdHost.scriptFrame(id)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
