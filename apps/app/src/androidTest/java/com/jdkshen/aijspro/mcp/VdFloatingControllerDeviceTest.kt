package com.jdkshen.aijspro.mcp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Point
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.jdkshen.aijspro.Pref
import com.jdkshen.aijspro.theme.AppThemeRepository
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Opt in on an idle device in night mode with overlay permission and an authorized VD backend.
 * -e vdBar true [-e barDark true] [-e barScreens true]. No listener or main display input.
 */
class VdFloatingControllerDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val args = InstrumentationRegistry.getArguments()
    private val tools by lazy { McpTools(context) {} }
    private var seq = 0
    private var display = -1
    private lateinit var root: File
    private lateinit var scratch: File
    private var retained: File? = null
    private val staged = linkedMapOf<File, File>()
    private val owned = linkedMapOf<String, String>()

    @get:Rule val palette = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                if (args.getString("vdBar") != "true" || args.getString("barDark") != "true") {
                    base.evaluate()
                    return
                }
                val themes = AppThemeRepository.get(context)
                val previous = themes.themeMode
                try {
                    instrumentation.runOnMainSync { themes.setThemeMode(2) }
                    await("night theme applied") { themes.isDark }
                    base.evaluate()
                } finally {
                    instrumentation.runOnMainSync { themes.setThemeMode(previous) }
                }
            }
        }
    }

    private fun rpc(name: String, input: JsonObject): JsonObject {
        val request = ToolkitIo.json("jsonrpc" to "2.0", "id" to ++seq, "method" to "tools/call",
            "params" to ToolkitIo.json("name" to name, "arguments" to input))
        val response = checkNotNull(tools.handle(request, McpDiscoveryProfile.CORE))
        val result = response.getAsJsonObject("result")
        check(result != null && result["isError"]?.asBoolean != true) {
            "$name $input: ${response.toString().take(850)}"
        }
        return checkNotNull(result.getAsJsonObject("structuredContent"))
    }

    private fun vd(op: String, vararg params: Pair<String, Any>): JsonObject {
        check(display > 0)
        return rpc("vd_control", ToolkitIo.json("op" to op, "displayId" to display, *params))
    }

    private fun await(label: String, timeout: Long = 12_000L, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out: $label, display=$display" }
            SystemClock.sleep(100)
        }
    }

    private fun open() {
        // Read the selected backend, including on-demand ADB. Never switch providers or request a grant.
        await("authorized Shizuku or paired ADB") {
            val state = McpVdTool.call(ToolkitIo.json("op" to "vdlist"))
            state["backendAuthorized"]?.asBoolean == true || state["backendOnDemand"]?.asBoolean == true
        }
        // Instrumentation is built as debug but also runs against the signed release APK.
        // The internal Kotlin helper has a build-variant suffix. Lock the same monitor
        // across inventory and start. Both calls still run their own lifecycle cleanup.
        val lifecycle = McpVdTool::class.java.getDeclaredField("lifecycle").apply {
            isAccessible = true
        }.get(McpVdTool)
        synchronized(checkNotNull(lifecycle)) {
            val inventory = McpVdTool.call(ToolkitIo.json("op" to "vdlist"))
            val screens = inventory.getAsJsonArray("screens")
            check(inventory["ok"].asBoolean && screens.size() == 3 &&
                screens.all { it.asJsonObject["displayId"].asInt == -1 }) { "VDs must be idle: $inventory" }
            val screen = rpc("vd_control", ToolkitIo.json("op" to "vdstart", "slot" to 1,
                "w" to 720, "h" to 1591, "dpi" to 320))
            display = screen["displayId"].asInt
            check(display > 0 && screen["focusIsolated"].asBoolean &&
                screen["width"].asInt == 720 && screen["height"].asInt == 1591 &&
                screen["dpi"].asInt == 320) { screen }
            Log.i(TAG, "display=$display backend=${inventory["backend"]}")
        }
    }

    private fun start(file: File, engine: String, ui: Boolean = false): String {
        val launch = vd("vdscript", "path" to root.name + "/" + file.relativeTo(root).invariantSeparatorsPath,
            "showPreview" to false)
        val id = launch["runId"].asString
        owned[id] = launch["executionId"].asString
        check(launch["displayId"].asInt == display && launch["engine"].asString == engine &&
            launch["status"].asString == (if (ui) "ATTACHED" else "STARTED")) { launch }
        return id
    }

    private fun stop(id: String) {
        val execution = owned.getValue(id)
        check(vd("vdscriptstop", "runId" to id)["stopRequested"].asBoolean)
        val done = rpc("wait_execution", ToolkitIo.json("executionId" to execution, "timeoutSeconds" to 15))
        check(done["status"].asString == "STOPPED" && done["displayId"].asInt == display) { done }
        owned.remove(id)
    }

    private fun isolated() {
        val state = vd("vdstatus")
        check(state["displayId"].asInt == display && !state["floating"].asBoolean) { state }
        val runs = vd("vdscripts").getAsJsonArray("scripts").map { it.asJsonObject["runId"].asString }
        check(runs.containsAll(owned.keys)) { "lost script: $runs expected ${owned.keys}" }
        val showing = Class.forName("com.jdkshen.aijspro.flutterpoc.PocFloatingBar")
            .getDeclaredMethod("isShowing").apply { isAccessible = true }
        var onMain = false
        instrumentation.runOnMainSync { onMain = showing.invoke(null) as Boolean }
        check(!onMain) { "Unexpected main-display bar" }
    }

    private fun frame(label: String, accept: (Bitmap) -> Boolean) {
        var detail = ""
        try {
            await(label) {
                val reply = McpVdTool.call(ToolkitIo.json("op" to "vdshot", "displayId" to display,
                    "includeFrame" to true, "outPath" to scratch.absolutePath), root, root)
                detail = reply.toString().take(480)
                if (!reply["ok"].asBoolean) {
                    check(listOf("NO_FRAME", "NOT_READY", "SURFACE_LOST").any { it in detail }) { detail }
                    return@await false
                }
                check(reply.getAsJsonObject("frame")["displayId"].asInt == display &&
                    reply["path"].asString == scratch.path && scratch.length() == reply["bytes"].asLong)
                val bitmap = checkNotNull(BitmapFactory.decodeFile(scratch.path))
                try {
                    check(bitmap.width == 720 && bitmap.height == 1591)
                    accept(bitmap)
                } finally { bitmap.recycle() }
            }
        } catch (failure: Throwable) {
            Log.e(TAG, "$label $detail")
            if (scratch.isFile) retained?.let { scratch.copyTo(File(it, "$label-failed.jpg")) }
            throw failure
        }
        retained?.let { scratch.copyTo(File(it, "$label.jpg")) }
        Log.i(TAG, "$label $detail")
    }

    private fun tap(x: Int, y: Int) {
        check(x in 0..719 && y in 0..1590)
        val reply = vd("vdtap", "x" to x, "y" to y)
        check(reply["ok"].asBoolean && reply["displayId"].asInt == display) { reply }
    }

    private fun near(pixel: Int, color: Int, tolerance: Int): Boolean =
        abs(Color.red(pixel) - Color.red(color)) <= tolerance &&
            abs(Color.green(pixel) - Color.green(color)) <= tolerance &&
            abs(Color.blue(pixel) - Color.blue(color)) <= tolerance

    // RGB tolerances cover JPEG chroma subsampling. Require a patch, not one noisy pixel.
    private fun Bitmap.ink(x: Int, y: Int, color: Int): Boolean {
        var matches = 0
        for (j in y - 22..y + 22) for (i in x - 22..x + 22) {
            if (near(getPixel(i, j), color, 48) && ++matches >= 22) return true
        }
        return false
    }

    // An earlier drag can override the initial position. Locate the play glyph, then
    // require the chevron, close glyph and dark surface at the expected relative offsets.
    private fun locate(image: Bitmap): Point? {
        val data = IntArray(image.width * image.height)
        image.getPixels(data, 0, image.width, 0, 0, image.width, image.height)
        for (y in 156 until image.height - 56) for (x in 65 until image.width - 294) {
            if (!near(data[y * image.width + x], TEAL, 46)) continue
            if (!image.ink(x + 239, y - 100, TEAL)) continue
            var total = 0
            var sx = 0
            var sy = 0
            for (j in y - 32..y + 36) for (i in x - 36..x + 36) {
                if (near(data[j * image.width + i], TEAL, 48)) {
                    sx += i
                    sy += j
                    total++
                }
            }
            if (total < 30) continue
            val arrow = Point(sx / total + 239, sy / total - 100)
            if (image.ink(arrow.x - 10, arrow.y + 100, WHITE) &&
                near(image.getPixel(arrow.x - 124, arrow.y + 46), SURFACE, 30)) return arrow
        }
        return null
    }

    private fun project(engine: String): File {
        val folder = File(root, engine)
        check(folder.mkdir())
        val digest = MessageDigest.getInstance("SHA-1").digest(folder.path.toByteArray())
        val key = ToolkitIo.hex(digest).take(12).lowercase()
        val copy = File(context.filesDir.canonicalFile, "script-staging/$key")
        check(copy == copy.canonicalFile && !Files.exists(copy.toPath(), LinkOption.NOFOLLOW_LINKS))
        staged[copy] = folder
        File(folder, "project.json").writeText("""{"name":"VD-$engine","main":"main.js","engine":"$engine"}""")
        val dir = JSONObject.quote(folder.path + "/")
        val api = if (engine == "quickjs") "engines" else "\$engines"
        val matches = when (engine) {
            "rhino" -> "engines.myEngine() instanceof Packages.com.stardust.autojs.engine.RhinoJavaScriptEngine"
            "quickjs" -> "String(engines.myEngine().engineName).toLowerCase().indexOf('quickjs') >= 0"
            else -> "typeof process !== 'undefined' && !!process.versions.node"
        }
        File(folder, "main.js").writeText("""
            "$engine";
            var dir = $dir;
            var bar = $api.startFloatingController('./worker.js');
            var previous = '', until = Date.now() + 100000;
            var timer = setInterval(function () {
                var state = String(bar.isRunning()) + '/' + String(bar.isLogVisible());
                if (state !== previous) {
                    files.write(dir + 'state', state);
                    previous = state;
                }
                if (files.exists(dir + 'release') || Date.now() > until) {
                    clearInterval(timer);
                    bar.stop();
                    bar.close();
                }
            }, 120);
        """.trimIndent())
        File(folder, "worker.js").writeText("""
            "$engine";
            var dir = $dir;
            var info = (typeof ${'$'}plugins === 'undefined' ? require('plugins') : ${'$'}plugins).getDisplayInfo();
            files.write(dir + 'worker', String(info && info.displayId) + '/' + String($matches));
            console.log('vd-bar-$engine');
            var until = Date.now() + 50000;
            var timer = setInterval(function () {
                if (files.exists(dir + 'release') || Date.now() > until) {
                    clearInterval(timer);
                } else files.append(dir + 'beat', '.');
            }, 200);
        """.trimIndent())
        return folder
    }

    private fun exercise(engine: String) {
        val dir = project(engine)
        val state = File(dir, "state")
        val marker = File(dir, "worker")
        val beat = File(dir, "beat")
        fun stateIs(expected: String) = state.isFile && state.readText() == expected
        val id = start(dir, engine)
        await("$engine controller ready") { stateIs("false/false") }
        var anchor: Point? = null
        frame("$engine-expanded") {
            anchor = locate(it)
            anchor != null
        }
        val arrow = checkNotNull(anchor)
        Log.i(TAG, "$engine anchor=$arrow")
        val x = arrow.x - 239
        val y = arrow.y + 100
        check(!marker.exists())
        isolated()

        if (args.getString("rapidFold") == "true") {
            // The second tap must not be discarded while the first transition is running.
            tap(arrow.x, arrow.y)
            val first = SystemClock.elapsedRealtime()
            tap(arrow.x, arrow.y)
            Log.i(TAG, "$engine rapid tap intervalMs=" + (SystemClock.elapsedRealtime() - first))
            var visibleSince = 0L
            frame("$engine-rapid") {
                val visible = it.ink(x, y, TEAL) && it.ink(arrow.x - 10, y, WHITE)
                val now = SystemClock.elapsedRealtime()
                if (!visible) visibleSince = 0L else if (visibleSince == 0L) visibleSince = now
                visible && now - visibleSince > 380L
            }
            check(!marker.exists())
        }
        tap(arrow.x, arrow.y)
        // The outline clips the action row before WindowManager finishes shrinking.
        // Wait until the animation really ends before driving the next tap.
        var since = 0L
        fun settled(ready: Boolean): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (!ready) since = 0L else if (since == 0L) since = now
            return ready && now - since >= 290
        }
        frame("$engine-collapsed") {
            settled(it.ink(arrow.x, arrow.y, TEAL) && near(it.getPixel(x, y), BACKGROUND, 23) &&
                near(it.getPixel(arrow.x - 68, arrow.y), BACKGROUND, 23) &&
                near(it.getPixel(arrow.x - 10, y), BACKGROUND, 23))
        }
        since = 0
        tap(arrow.x, arrow.y)
        frame("$engine-restored") {
            settled(it.ink(arrow.x, arrow.y, TEAL) && it.ink(x, y, TEAL) && it.ink(arrow.x - 10, y, WHITE))
        }
        check(!marker.exists())
        tap(x, y)
        await("$engine worker started") { marker.isFile && beat.length() >= 2 && stateIs("true/false") }
        check(marker.readText() == "$display/true") { "$engine wrong worker display/engine: ${marker.readText()}" }
        frame("$engine-running") { it.ink(x, y, STOP) && it.ink(arrow.x, arrow.y, TEAL) }
        isolated()

        tap(arrow.x - 124, y)
        await("$engine log opened") { stateIs("true/true") }
        frame("$engine-log") {
            near(it.getPixel(590, 906), LOG_SURFACE, 20) &&
                near(it.getPixel(590, 1350), LOG_SURFACE, 20)
        }
        isolated()
        // Unoccupied point in the top quarter, on the VD's dismissible scrim.
        tap(598, 191)
        await("$engine log dismissed") { stateIs("true/false") }
        frame("$engine-dismissed") {
            it.ink(x, y, STOP) && it.ink(arrow.x - 10, y, WHITE) && near(it.getPixel(590, 906), BACKGROUND, 23)
        }
        val before = beat.length()
        await("$engine still running") { beat.length() > before }
        tap(arrow.x - 10, y)
        await("$engine worker stopped by close button") { stateIs("false/false") }
        val stopped = beat.length()
        frame("$engine-closed") {
            near(it.getPixel(arrow.x, arrow.y), BACKGROUND, 23) && near(it.getPixel(x, y), BACKGROUND, 23)
        }
        isolated()
        // Observe for several 200 ms heartbeats, without stopping the owner to hide an orphan.
        val end = SystemClock.elapsedRealtime() + 850
        while (SystemClock.elapsedRealtime() < end) {
            check(beat.length() == stopped) { "$engine worker survived close" }
            SystemClock.sleep(100)
        }
        stop(id)
        Log.i(TAG, "$engine $display worker=${marker.readText()} beats=$stopped PASSED")
    }

    @Test fun darkControllersStayOnVirtualDisplay() {
        assumeTrue("Requires -e vdBar true", args.getString("vdBar") == "true")
        check(Settings.canDrawOverlays(context)) { "Overlay permission required" }
        val operation = McpPathRules.resolve(File(Pref.getScriptDirPath()), McpSettings.operationPath(context))
        root = Files.createTempDirectory(operation.toPath(), "vd-controller-").toFile().canonicalFile
        Log.i(TAG, "Owned workspace $root")
        try {
            scratch = File(root, "frame.jpg")
            if (args.getString("barScreens") == "true") {
                val cache = checkNotNull(context.externalCacheDir).canonicalFile
                val dir = Files.createTempDirectory(cache.toPath(), "vd-panels-").toFile()
                retained = dir
                Log.i(TAG, "Retained screenshots $dir")
                instrumentation.sendStatus(0, Bundle().apply { putString("vd_bar_screens", dir.path) })
            }
            open()
            // This inert background keeps system applications and the phone's focused task out of the test.
            val backdrop = File(root, "backdrop.js")
            backdrop.writeText(""""ui rhino";
                ui.layout('<frame w="*" h="*" bg="#643362" />');
            """.trimIndent())
            val page = start(backdrop, "rhino", ui = true)
            frame("background") { near(it.getPixel(360, 800), BACKGROUND, 23) }
            isolated()
            for (engine in listOf("rhino", "quickjs", "nodejs")) exercise(engine)
            stop(page)
        } finally {
            try {
                if (owned.isNotEmpty()) {
                    for (dir in staged.values) File(dir, "release").createNewFile()
                    for (id in owned.keys.toList().asReversed()) runCatching { stop(id) }
                        .onFailure { Log.w(TAG, "Cleanup $id", it) }
                }
            } finally {
                try {
                    tools.stopRuns()
                    if (display > 0) {
                        val result = McpVdTool.call(ToolkitIo.json("op" to "vdstop", "displayId" to display))
                        check(result["ok"]?.asBoolean == true) { result }
                    }
                } finally {
                    cleanProjects()
                }
            }
        }
    }

    private fun cleanProjects() {
        for ((copy, folder) in staged) {
            if (!Files.exists(copy.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            val origin = File(copy, ".aijs-staging-origin.json")
            check(origin.canonicalFile == origin && !Files.isSymbolicLink(origin.toPath()))
            check(JSONObject(origin.readText()).getString("sourceDirectory") == folder.path) { "Foreign stage: $copy" }
            deleteOwned(copy)
        }
        deleteOwned(root)
    }

    private fun deleteOwned(dir: File) {
        check(dir.canonicalFile == dir)
        val paths = mutableListOf<java.nio.file.Path>()
        Files.walk(dir.toPath()).use { stream ->
            stream.forEach {
                check(it.startsWith(dir.toPath()) && !Files.isSymbolicLink(it))
                paths.add(it)
            }
        }
        for (entry in paths.asReversed()) Files.delete(entry)
        check(!Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    private companion object {
        const val TAG = "VdBarQA"
        const val TEAL = 0x78ddcf
        const val WHITE = 0xf4f4fc
        const val SURFACE = 0x191b24
        const val STOP = 0xffaeb3
        const val LOG_SURFACE = 0x202429
        const val BACKGROUND = 0x643362
    }
}
