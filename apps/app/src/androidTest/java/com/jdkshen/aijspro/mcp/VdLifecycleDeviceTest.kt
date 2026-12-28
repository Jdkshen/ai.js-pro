package com.jdkshen.aijspro.mcp

import android.graphics.BitmapFactory
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Explicit opt-in on an idle device. Requires Shizuku. Does not start an MCP listener. */
class VdLifecycleDeviceTest {
    private val key = "vd-qa-" + UUID.randomUUID()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Suppress("DEPRECATION")
    private val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AIjsPro/$key")
    private val store = File(context.cacheDir, key)
    private var id = -1
    private val tools by lazy { McpTools(context) {} }
    private var requestId = 0

    private fun rpc(args: JsonObject): JsonObject {
        val request = ToolkitIo.json("jsonrpc" to "2.0", "id" to ++requestId, "method" to "tools/call",
            "params" to ToolkitIo.json("name" to "vd_control", "arguments" to args))
        val response = checkNotNull(tools.handle(request, McpDiscoveryProfile.CORE))
        val result = response.getAsJsonObject("result")
        return checkNotNull(result?.getAsJsonObject("structuredContent")) { response.toString().take(420) }
    }

    private fun call(op: String, vararg args: Pair<String, Any>): JsonObject {
        val input = ToolkitIo.json("op" to op, *args)
        // Keep automatic screenshots and project selection inside the throwaway QA directory.
        val reply = if (op == "vdshot" || input.has("outPath")) McpVdTool.call(input, root, store) else rpc(input)
        Log.i("VdLifecycleQA", "$op " + reply.toString().take(820))
        return reply
    }
    private fun ok(op: String, vararg args: Pair<String, Any>): JsonObject = call(op, *args).also {
        check(it.get("ok")?.asBoolean == true) { "$op $it" }
    }

    private fun checkOff() {
        val state = call("vdstatus")
        check(!state.get("ok").asBoolean && listOf("displayId", "width", "height", "dpi").all {
            state.get(it)?.asInt == -1
        } && listOf("frames", "frameBytes", "lastFrameAgoMs").all { state.get(it)?.isJsonNull == true }) { state }
    }

    private fun size(w: Int, h: Int, dpi: Int): JsonObject {
        val state = ok("vdstatus")
        check(state.get("displayId").asInt == id && state.get("width").asInt == w &&
            state.get("height").asInt == h && state.get("dpi").asInt == dpi) { state }
        return state
    }

    private fun snapshot(path: String? = null): File {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (true) {
            val snap = if (path == null) call("vdshot", "includeFrame" to true)
                else call("vdshot", "includeFrame" to true, "outPath" to path)
            if (snap.get("ok").asBoolean) {
                check(snap.getAsJsonObject("frame").get("displayId").asInt == id)
                val file = File(snap.get("path").asString)
                check(file.startsWith(root) && file.length() > 0 && file.length() == snap.get("bytes").asLong)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                check(bounds.outWidth == 720 && bounds.outHeight == 1591)
                return file
            }
            check(SystemClock.elapsedRealtime() < deadline &&
                listOf("NO_FRAME", "NOT_READY", "SURFACE_LOST").any { snap.toString().contains(it) }) { snap }
            SystemClock.sleep(120)
        }
    }

    private fun pixels(file: File): IntArray {
        val b = checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 }))
        return try {
            IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        } finally { b.recycle() }
    }

    private fun compare(before: IntArray, file: File) {
        val after = pixels(file)
        check(before.size == after.size)
        val changed = before.indices.count { i ->
            listOf(0, 8, 16).any { bit ->
                kotlin.math.abs(((before[i] shr bit) and 255) - ((after[i] shr bit) and 255)) > 30
            }
        }
        Log.i("VdLifecycleQA", "changedPixels=$changed total=" + before.size)
        check(changed < before.size / 10) { "Display contents changed after switching surfaces" }
    }

    /** Run with an unrelated foreground app and a Settings task on display 0.
     * The device-side harness captures the display/task map at each checkpoint.
     */
    @Test fun pipAndRecents() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pipQA") == "true")
        val readyBy = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < readyBy) SystemClock.sleep(80)
        check(rikka.shizuku.Shizuku.pingBinder())
        checkOff()
        val info = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, com.jdkshen.aijspro.vd.VdPipActivity::class.java), 0)
        check(info.taskAffinity == context.packageName + ".vdpip")
        check(info.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        check(info.flags and android.content.pm.ActivityInfo.FLAG_AUTO_REMOVE_FROM_RECENTS != 0)
        fun checkpoint(name: String) {
            Log.i("VdLifecycleQA", "checkpoint=$name id=$id")
            // Leave time for an external Recents UI read before opening the next preview.
            SystemClock.sleep(if (name == "repeated") 5500L else 1900L)
        }
        try {
            checkpoint("before")
            val started = ok("vdstart")
            id = started["displayId"].asInt
            check(id > 0)
            val trusted = started["trustedDisplay"].asBoolean
            check(ok("vdstatus")["trustedDisplay"].asBoolean == trusted)
            checkpoint("started")
            repeat(2) { n ->
                val preview = ok("pip", "on" to true, "systemPip" to true)
                check(preview["displayId"].asInt == id && preview["enteredPip"].asBoolean)
                checkpoint("pinned$n")
                val again = ok("pip", "on" to true, "systemPip" to true)
                check(again["displayId"].asInt == id && again["alreadyInPip"].asBoolean)
                check(again["reusedPreview"].asBoolean)
                check(ok("pip", "on" to false)["kept"].asBoolean)
                checkpoint("closed$n")
            }
            val launch = ok("vdmulti", "package" to "com.android.settings", "display" to id)
            check(launch["command"].asString.contains(" --display $id --activity-exclude-from-recents "))
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                check(launch["command"].asString.contains(" --windowingMode 1 ")) { launch }
                check(launch["actualDisplayId"].asInt == id) { launch }
            }
            checkpoint("settings")
            val repeated = ok("vdmulti", "component" to "com.android.settings/.Settings", "display" to id)
            check(repeated.has("requestedTaskId")) { repeated }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                check(repeated["resumed"].asBoolean && !repeated.has("command")) { repeated }
                check(repeated["actualDisplayId"].asInt == id) { repeated }
            }
            checkpoint("repeated")
            check(ok("pip", "on" to true)["displayId"].asInt == id)
            checkpoint("settingsPip")
            check(ok("pip", "on" to false)["kept"].asBoolean)
            checkpoint("settingsClosed")
            ok("vdstop")
            id = -1
            checkOff()
            checkpoint("stopped")
        } finally {
            if (id > 0 && call("vdstatus")["displayId"]?.asInt == id) call("vdstop")
        }
    }

    /** Run on an idle device with -e vdTripleQA true. No input events or app launches. */
    @Test fun threeIndependentScreens() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vdTripleQA") == "true")
        val readyBy = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < readyBy) SystemClock.sleep(80)
        check(rikka.shizuku.Shizuku.pingBinder())
        fun slots() = ok("vdlist").getAsJsonArray("screens").map { it.asJsonObject }
        val initial = slots()
        check(initial.map { it["slot"].asInt }.sorted() == listOf(1, 2, 3))
        assumeTrue("Existing screens are in use", initial.all { it["displayId"].asInt == -1 })
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        context.getSystemService(android.hardware.display.DisplayManager::class.java)!!
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)!!.getRealMetrics(metrics)
        val live = mutableMapOf<Int, Int>()
        fun start(slot: Int, vararg attrs: Pair<String, Any>) {
            val started = ok("vdstart", "slot" to slot, *attrs)
            val displayId = started["displayId"].asInt
            check(displayId > 0 && displayId !in live.values) { started }
            live[slot] = displayId
            check(started["slot"].asInt == slot)
            check(ok("vdstart", "slot" to slot)["displayId"].asInt == displayId)
        }
        fun verify(slot: Int, width: Int, height: Int, dpi: Int) {
            val displayId = live.getValue(slot)
            val state = ok("vdstatus", "displayId" to displayId)
            check(state["slot"].asInt == slot && state["displayId"].asInt == displayId &&
                state["width"].asInt == width && state["height"].asInt == height &&
                state["dpi"].asInt == dpi) { state }
        }
        fun stop(slot: Int) {
            ok("vdstop", "slot" to slot, "displayId" to live.getValue(slot))
            live.remove(slot)
            check(slots().single { it["slot"].asInt == slot }["displayId"].asInt == -1)
        }
        try {
            // A child can run before, during and after the original default screen.
            start(2, "w" to 720, "h" to 1591, "dpi" to 320)
            start(1)
            start(3, "w" to 540, "h" to 1080, "dpi" to 240)
            check(slots().associate { it["slot"].asInt to it["displayId"].asInt } == live)
            verify(1, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            verify(2, 720, 1591, 320)
            verify(3, 540, 1080, 240)
            check(!call("vdstop", "slot" to 2, "displayId" to live.getValue(3))["ok"].asBoolean)
            verify(2, 720, 1591, 320)
            verify(3, 540, 1080, 240)
            stop(1)
            verify(2, 720, 1591, 320)
            verify(3, 540, 1080, 240)
            val retired = live.getValue(2)
            stop(2)
            start(2)
            check(live[2] != retired)
            check(!call("vdstop", "slot" to 2, "displayId" to retired)["ok"].asBoolean)
            verify(2, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            verify(3, 540, 1080, 240)
            stop(2)
            stop(3)
        } finally {
            for ((slot, displayId) in live) call("vdstop", "slot" to slot, "displayId" to displayId)
        }
    }

    @Test fun lifecycle() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vdQA") == "true")
        val readyBy = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < readyBy) SystemClock.sleep(80)
        assumeTrue("Shizuku did not supply a binder to this instrumentation process", rikka.shizuku.Shizuku.pingBinder())
        checkOff()
        check(root.mkdirs() && store.mkdirs())
        try {
            id = ok("vdstart", "w" to 1080, "h" to 2400, "dpi" to 440).get("displayId").asInt
            size(1080, 2400, 440)
            check(ok("vdstart").get("displayId").asInt == id)
            check(ok("vdstart", "dpi" to 440).get("displayId").asInt == id)
            check(call("vdstart", "w" to 540).get("code").asString == "VD_EXISTS_SIZE_MISMATCH")
            size(1080, 2400, 440)
            ok("vdstop")
            checkOff()
            // Keep the screenshot fixture deterministic regardless of the device's display.
            id = ok("vdstart", "w" to 720, "h" to 1591, "dpi" to 320)["displayId"].asInt
            size(720, 1591, 320)
            val launched = ok("vdmulti", "package" to "com.android.settings", "display" to id)
            check(launched.get("user").asInt == 0 && !launched.get("note").asString.contains("user 0 与 user 0"))
            // Allow Settings to finish its entry animation before the pixel comparison.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(1250)
            val initial = ok("vdtree", "display" to id)
            if (initial.getAsJsonArray("nodes").any {
                it.asJsonObject.get("id").asString == "com.android.settings:id/collapsing_toolbar" &&
                    it.asJsonObject.get("desc").asString == "网络和互联网"
            }) {
                ok("vdkey", "key" to "back")
                SystemClock.sleep(900)
            }
            val first = snapshot("子目录/x y.jpg")
            check(first.parentFile!!.parentFile!!.parentFile == root)
            val before = pixels(first)
            check(before.distinct().size > 20)
            val raw = ok("vdgrab", "includeFrame" to true)
            check(raw.get("bytes").asLong > 0 && raw.has("frame") && !raw.has("path"))
            val abs = File(root, "deep/check/settings.png")
            val exported = rpc(ToolkitIo.json("op" to "vdgrab", "outPath" to abs.path, "includeFrame" to true))
            Log.i("VdLifecycleQA", "absoluteExport=" + exported)
            if (exported.get("ok").asBoolean) {
                check(abs.isFile && exported.get("bytes").asLong == abs.length())
            } else check(exported.get("code").asString == "INVALID_PATH" && !abs.exists())
            val relative = ok("vdgrab", "outPath" to "vd-check2/file.jpg", "includeFrame" to true)
            check(File(relative.get("path").asString).length() == relative.get("bytes").asLong)
            check(!call("vdgrab", "outPath" to "/不存在/a.jpg").get("ok").asBoolean)
            check(!call("vdgrab", "outPath" to "../escape.jpg").get("ok").asBoolean)
            check(!call("vdgrab", "outPath" to "子目录/x y.jpg/no.jpg").get("ok").asBoolean)
            val auto = snapshot()
            check(auto.parentFile!!.name == "_vd" && auto.parentFile!!.parentFile!!.parentFile == root)
            call("vdtree", "display" to id, "maxNodes" to 8)
            check(!call("vdclick", "display" to id + 1, "text" to "设置").get("ok").asBoolean)
            check(call("pip", "on" to true, "w" to 540, "h" to 1200).get("code").asString == "VD_SIZE_MISMATCH")
            repeat(2) {
                check(ok("pip", "on" to true).get("displayId").asInt == id)
                val deadline = SystemClock.elapsedRealtime() + 2000
                while (call("vdstatus").get("frameBytes")?.isJsonNull == true &&
                    SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(160)
                val published = size(720,1591,320)
                Log.i("VdLifecycleQA", "firstPublish=" + published.get("frameBytes"))
                check(published.get("frameBytes").asInt > 0)
                compare(before, snapshot())
                val live = size(720, 1591, 320)
                check(live.get("frameBytes").asInt > 0 && live.get("lastFrameAgoMs").asLong >= 0)
                check(ok("pip", "w" to 720, "dpi" to 320, "force" to true).get("displayId").asInt == id)
                check(call("pip", "h" to 1200).get("code").asString == "VD_SIZE_MISMATCH")
                val closed = ok("pip", "on" to false)
                check(closed.get("kept").asBoolean && !closed.get("firstFramePending").asBoolean)
                val immediate = ok("vdshot", "includeFrame" to true)
                check(immediate.getAsJsonObject("frame").get("source").asString == "IMAGE_READER")
                compare(before, File(immediate.get("path").asString))
                size(720, 1591, 320)
            }
            ok("pip", "on" to true)
            ok("pip", "on" to false)
            val page = ok("vdtree", "display" to id, "maxNodes" to 180)
            val names = page.getAsJsonArray("nodes").map { it.asJsonObject.get("text").asString }
            val title = listOf("显示","显示和亮度","电池","网络和互联网","连接的设备","声音和振动","Display","Battery").firstOrNull { names.count { n -> n == it } == 1 }
            Log.i("VdLifecycleQA","Settings count=" + names.size + " target=" + title)
            checkNotNull(title) { "No Settings navigation row on this phone" }
            run {
                val click = ok("vdclick", "display" to id, "text" to title)
                check(click.get("performed").asBoolean)
                val until = SystemClock.elapsedRealtime() + 3500
                var changed: Boolean
                do {
                    SystemClock.sleep(170)
                    val afterPage = call("vdtree", "display" to id, "maxNodes" to 30)
                    changed = afterPage.get("ok").asBoolean && afterPage.get("windowId")?.asInt != null &&
                        afterPage.getAsJsonArray("nodes").size() > 0 &&
                        (afterPage.get("windowId")?.asInt != page.get("windowId").asInt ||
                        afterPage.getAsJsonArray("nodes").map { it.asJsonObject.get("text").asString } != names.take(30))
                    if (changed) Log.i("VdLifecycleQA","afterClickWindow=" + afterPage.get("windowId") + " nodes=" + afterPage.get("count"))
                } while (!changed && SystemClock.elapsedRealtime() < until)
                check(changed) { "Settings page did not change" }
                size(720,1591,320)
                ok("vdkey","key" to "back")
            }
            ok("pip", "on" to true)
            val newId = ok("pip", "w" to 540, "h" to 1200, "force" to true).get("displayId").asInt
            check(newId != id)
            id = newId
            size(540, 1200, 320)
            ok("vdstop")
            id = -1
            checkOff()
            val standAlone = ok("pip", "on" to true, "w" to 720, "h" to 1591, "dpi" to 320)
            id = standAlone.get("displayId").asInt
            size(720,1591,320)
            ok("vdmulti", "package" to "com.android.settings", "display" to id)
            val firstDeadline = SystemClock.elapsedRealtime() + 6000
            while (call("vdstatus").get("frameBytes")?.isJsonNull == true &&
                SystemClock.elapsedRealtime() < firstDeadline) SystemClock.sleep(150)
            val firstBytes = size(720,1591,320).get("frameBytes").asInt
            check(firstBytes > 0)
            Log.i("VdLifecycleQA", "lateFirstPublish=$firstBytes")
            ok("pip", "on" to false)
            size(720,1591,320)
            ok("vdstop")
            id = -1
            checkOff()
        } finally {
            if (id > 0 && call("vdstatus").get("displayId")?.asInt == id) call("vdstop")
            check(root.deleteRecursively() && store.deleteRecursively())
        }
    }
}
