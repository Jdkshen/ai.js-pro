package com.jdkshen.aijspro.mcp

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.jdkshen.aijspro.Pref
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Opt-in on an idle, authorized device. Direct engine RPC, no HTTP server or permission requests. */
class VdScriptDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val tools by lazy { McpTools(context) {} }
    private var seq = 0

    private fun rpc(name: String, args: JsonObject, fail: Boolean = false): JsonObject {
        val request = ToolkitIo.json("jsonrpc" to "2.0", "id" to ++seq, "method" to "tools/call",
            "params" to ToolkitIo.json("name" to name, "arguments" to args))
        val response = checkNotNull(tools.handle(request, McpDiscoveryProfile.CORE))
        val result = response.getAsJsonObject("result")
        check(result != null && (result["isError"]?.asBoolean == true) == fail) {
            "$name failed: " + response.toString().take(480)
        }
        return checkNotNull(result.getAsJsonObject("structuredContent"))
    }

    private fun vd(op: String, vararg pairs: Pair<String, Any>) =
        rpc("vd_control", ToolkitIo.json("op" to op, *pairs))

    @Test fun scriptsRunOnTheirDisplay() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vdScript") == "true")
        val until = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(80)
        check(rikka.shizuku.Shizuku.pingBinder())
        val root = McpPathRules.resolve(File(Pref.getScriptDirPath()), McpSettings.operationPath(context))
        val dir = File(root, "vd-script-qa-" + UUID.randomUUID())
        val written = linkedMapOf<File, String>()
        var owned = -1
        fun sample(name: String, text: String) {
            val file = File(dir, name)
            check(file.createNewFile())
            written[file] = text
            file.writeText(text)
        }
        try {
            McpVdTool.withDisplayLifecycle {
                val before = vd("vdstatus")
                check(!before["ok"].asBoolean && before["displayId"]?.asInt == -1) { "Requires an idle virtual display" }
                check(dir.mkdir())
                val start = vd("vdstart", "w" to 720, "h" to 1591, "dpi" to 320)
                check(start["ok"].asBoolean && start["displayId"].asInt > 0)
                owned = start["displayId"].asInt
            }
            val calc = InstrumentationRegistry.getArguments().getString("vdCalculator") == "true"
            val assets = InstrumentationRegistry.getArguments().getString("vdSamples") == "true"
            if (calc || assets) {
                val response = vd("vdmulti", "component" to "com.android.calculator2/.Calculator",
                    "display" to owned, "user" to 0, "action" to "android.intent.action.MAIN")
                check(response["ok"].asBoolean) { response.toString().take(420) }
                if (assets) {
                    val again = vd("vdmulti", "package" to "com.android.calculator2", "displayId" to owned, "showPreview" to true)
                    check(again["resumed"]?.asBoolean == true && again.getAsJsonObject("preview")["floating"].asBoolean &&
                        again["actualTaskId"] == response["actualTaskId"] && !again.has("command")) { again.toString().take(600) }
                    check(vd("vdfloat", "mode" to "hide", "displayId" to owned)["kept"].asBoolean)
                    Log.i("VdScriptQA", "Same calculator task on display=$owned PASSED")
                }
            }
            if (assets) {
                for (engine in listOf("Rhino", "QuickJS", "Node")) {
                    val path = "sample/$engine 引擎/三引擎统一示例/虚拟屏截图与尺寸.js"
                    val file = "screen-$engine.js"
                    sample(file, context.assets.open(path).bufferedReader().use { it.readText() })
                    val launch = vd("vdscript", "displayId" to owned, "path" to dir.name + "/" + file)
                    val done = rpc("wait_execution", ToolkitIo.json("executionId" to launch["executionId"], "timeoutSeconds" to 20))
                    check(done["status"].asString == "SUCCEEDED" && done["displayId"].asInt == owned) {
                        "$engine: " + done.toString().take(700)
                    }
                    Log.i("VdScriptQA", "$engine display=$owned screen capture sample PASSED")
                }
            }
            val ids = mutableSetOf<String>()
            sample("project.json", """{"main":"quickjs.js"}""")
            for (engine in listOf("rhino", "quickjs", "nodejs")) {
                val script = "$engine.js"
                val selector = if (engine == "nodejs") """require("accessibility").select()""" else "selector()"
                val probe = if (!calc) "" else """
                    var key = $selector.text("7").findOne(2500);
                    if (!key || String(key.packageName()) !== "com.android.calculator2") throw Error("VD_NODE_TARGET");
                    if (!key.click()) throw Error("VD_NODE_CLICK");
                """.trimIndent()
                sample(script, """
                    "$engine";
                    var dim = String(device.width) + "x" + String(device.height);
                    if (dim !== "720x1591") throw new Error("VD_DIM=" + dim);
                    console.log("VD_DIM=" + dim);
                    $probe
                """.trimIndent())
                val path = if (engine == "quickjs") dir.name else dir.name + "/" + script
                val args = ToolkitIo.json("op" to "vdscript", "displayId" to owned, "path" to path)
                if (engine == "rhino") {
                    rpc("run_script", ToolkitIo.json("path" to path, "displayId" to owned), fail = true)
                    rpc("vd_control", args.deepCopy().apply { addProperty("displayId", owned + 1) }, fail = true)
                    rpc("vd_control", args.deepCopy().apply { addProperty("displayId", 0) }, fail = true)
                }
                val launch = rpc("vd_control", args)
                val id = launch["executionId"].asString
                check(launch["ok"].asBoolean && launch["status"].asString in setOf("STARTED", "COMPLETED"))
                check(launch["engine"].asString == engine && launch["displayId"].asInt == owned && ids.add(id))
                check(!launch["ui"].asBoolean && launch["runId"].asString != id)
                val done = rpc("wait_execution", ToolkitIo.json("executionId" to id, "timeoutSeconds" to 20))
                check(done["status"].asString == "SUCCEEDED" && done["displayId"].asInt == owned &&
                    done["runId"] == launch["runId"]) { done.toString().take(700) }
                Log.i("VdScriptQA", "$engine display=$owned executionId=$id 720x1591 PASSED")
            }
            sample("held.js", """"quickjs"; setInterval(function () {}, 1000);""")
            val held = vd("vdscript", "displayId" to owned, "path" to dir.name + "/held.js")
            val target = ToolkitIo.json("executionId" to held["executionId"])
            check(rpc("stop_script", target)["stopRequested"].asBoolean)
            check(rpc("wait_execution", target.apply { addProperty("timeoutSeconds", 12) })["status"].asString == "STOPPED")
            Log.i("VdScriptQA", "targeted stop PASSED")
            if (InstrumentationRegistry.getArguments().getString("vdControls") == "true") {
                val window = vd("pip", "on" to true)
                check(window["floating"]?.asBoolean == true && window["displayId"].asInt == owned) { window.toString() }
                fun control(mode: String) = vd("vdfloat", "displayId" to owned, "mode" to mode)
                check(control("show")["reusedPreview"].asBoolean)
                check(!control("large")["previewOnly"].asBoolean)
                check(control("small")["previewOnly"].asBoolean)
                check(!vd("vdstatus")["collapsed"].asBoolean)
                check(control("collapse")["collapsed"].asBoolean)
                check(vd("pip", "on" to true)["collapsed"].asBoolean)
                check(!control("expand")["collapsed"].asBoolean)
                check(control("hide")["kept"].asBoolean)
                check(vd("vdstatus")["displayId"].asInt == owned)
                Log.i("VdScriptQA", "Shared preview, scale, collapse, expand and hide PASSED")
                val runs = listOf("rhino", "quickjs", "nodejs").map { engine ->
                    val name = "hold-$engine.js"
                    sample(name, """"$engine"; setInterval(function() {}, 1000);""")
                    vd("vdscript", "displayId" to owned, "path" to dir.name + "/" + name, "showPreview" to true).also {
                        val preview = it.getAsJsonObject("preview")
                        check(preview["displayId"].asInt == owned && preview["floating"].asBoolean)
                        check(preview["reusedPreview"].asBoolean == (engine != "rhino"))
                    }
                }
                fun idsOnScreen() = vd("vdscripts", "displayId" to owned)["scripts"].asJsonArray
                    .map { it.asJsonObject["runId"].asString }.toSet()
                val pending = runs.map { it["runId"].asString }.toMutableSet()
                check(pending.size == 3 && idsOnScreen() == pending)
                check(control("hide")["kept"].asBoolean && idsOnScreen() == pending)
                rpc("vd_control", ToolkitIo.json("op" to "vdscriptstop", "displayId" to owned + 1,
                    "runId" to runs[0]["runId"]), fail = true)
                for (item in runs.reversed()) {
                    val id = item["runId"].asString
                    val reply = vd("vdscriptstop", "displayId" to owned, "runId" to id)
                    check(reply["stopRequested"].asBoolean)
                    val done = rpc("wait_execution", ToolkitIo.json("executionId" to item["executionId"], "timeoutSeconds" to 15))
                    check(done["status"].asString == "STOPPED") { done.toString().take(540) }
                    pending.remove(id)
                    check(idsOnScreen() == pending)
                    Log.i("VdScriptQA", "vdscriptstop ${item["engine"]} remaining=${pending.size} PASSED")
                }
            }
        } finally {
            tools.stopRuns()
            try {
                if (owned > 0) McpVdTool.withDisplayLifecycle {
                    val status = McpVdTool.call(ToolkitIo.json("op" to "vdstatus"))
                    if (status["ok"]?.asBoolean == true && status["displayId"].asInt == owned) {
                        check(McpVdTool.call(ToolkitIo.json("op" to "vdstop"))["ok"].asBoolean)
                    }
                }
            } finally {
                for ((file, text) in written) {
                    if (file.canonicalFile.parentFile == dir && file.isFile && file.readText() == text) check(file.delete())
                }
                if (written.isNotEmpty()) check(dir.delete()) { "QA directory contains unexpected files" }
            }
        }
    }

    /** Also pass -e vdControls true with overlay permission for independent floating previews. */
    private fun verifyIndependentOverlays(screens: Map<Int, Int>) {
        fun control(slot: Int, mode: String) = vd("vdfloat", "slot" to slot,
            "displayId" to screens.getValue(slot), "mode" to mode)
        fun windows() = vd("vdlist").getAsJsonArray("screens").map { it.asJsonObject }
            .associateBy { it["slot"].asInt }.also { list ->
                check(list.mapValues { it.value["displayId"].asInt } == screens)
            }
        for ((slot, id) in screens) {
            val opened = if (slot == 2) vd("pip", "slot" to slot, "on" to true) else control(slot, "tile")
            check(opened["displayId"].asInt == id && opened["floating"].asBoolean)
            if (slot != 2) check(opened["tiled"].asBoolean)
        }
        check(control(1, "large")["previewOnly"].asBoolean.not())
        check(control(2, "collapse")["collapsed"].asBoolean)
        check(control(3, "small")["previewOnly"].asBoolean)
        val before = windows()
        check(before.values.all { it["floating"].asBoolean && it["previewMode"].asString == "floating" })
        check(before.filterValues { it["collapsed"].asBoolean }.keys == setOf(2))
        check(!before.getValue(1)["previewOnly"].asBoolean && before.getValue(3)["previewOnly"].asBoolean)
        val rearranged = control(2, "tile")
        check(rearranged["tiled"].asBoolean && rearranged["reusedPreview"].asBoolean && !rearranged["collapsed"].asBoolean)
        val blocked = rpc("vd_control", ToolkitIo.json("op" to "pip", "slot" to 1, "on" to true,
            "force" to true, "w" to 333, "systemPip" to true), fail = true)
        check(blocked["code"].asString == "VD_PREVIEW_IN_USE")
        check(windows().values.all { it["floating"].asBoolean })
        check(vd("pip", "displayId" to screens.getValue(2), "on" to false)["kept"].asBoolean)
        check(!vd("pip", "slot" to 2, "on" to false)["closed"].asBoolean)
        val after = windows()
        check(!after.getValue(2)["floating"].asBoolean)
        for (slot in listOf(1, 3)) {
            check(after.getValue(slot)["floating"].asBoolean)
            check(after.getValue(slot)["scale"] == before.getValue(slot)["scale"])
        }
        check(control(1, "hide")["kept"].asBoolean)
        check(windows().filterValues { it["floating"].asBoolean }.keys == setOf(3))
        check(control(3, "hide")["kept"].asBoolean)
        check(windows().values.none { it["floating"].asBoolean })
    }

    private fun verifySameScriptAcrossScreens(screens: Map<Int, Int>, path: String) {
        val args = ToolkitIo.json("op" to "vdtriple", "mode" to "run", "path" to path, "sizes" to listOf(
            ToolkitIo.json("slot" to 2, "w" to 1200, "h" to 720, "dpi" to 320),
            ToolkitIo.json("slot" to 3, "w" to 720, "h" to 1600, "dpi" to 320)))
        val response = rpc("vd_control", args)
        check(response["count"].asInt == 3)
        val rows = response.getAsJsonArray("screens").map { it.asJsonObject }
        check(rows.associate { it["slot"].asInt to it["displayId"].asInt } == screens)
        check(rows.all { it["tiled"].asBoolean && it["status"].asString == "ATTACHED" })
        check(rows.map { it["runId"].asString }.distinct().size == 3)
        val busy = rpc("vd_control", args, fail = true)
        check(busy["count"].asInt == 0)
        check(busy.getAsJsonArray("screens").all { it.asJsonObject["code"].asString == "VD_SCRIPT_BUSY" })
        for (row in rows) {
            val id = row["displayId"].asInt
            val run = vd("vdscripts", "displayId" to id).getAsJsonArray("scripts").single().asJsonObject
            check(run["runId"] == row["runId"])
            check(vd("vdscriptstop", "displayId" to id, "runId" to row["runId"])["stopRequested"].asBoolean)
            val terminal = rpc("wait_execution", ToolkitIo.json("executionId" to row["executionId"], "timeoutSeconds" to 15))
            check(terminal["status"].asString == "STOPPED")
        }
    }

    /** -e vdCompareQA true on an idle device. Each screen gets a different RGB marker.
     * Verify decoded pixels, no synthetic input. Add -e vdControls true for real floating previews. */
    @Test fun threeEnginesHaveIndependentComparisonFrames() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vdCompareQA") == "true")
        val until = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(80)
        check(rikka.shizuku.Shizuku.pingBinder())
        val root = McpPathRules.resolve(File(Pref.getScriptDirPath()), McpSettings.operationPath(context))
        val dir = File(root, "vd-compare-qa-" + UUID.randomUUID())
        val image = File(dir, "comparison.jpg")
        val screens = linkedMapOf<Int, Int>()
        val written = mutableMapOf<File, String>()
        val colors = listOf("#ed2020", "#20ed20", "#2020ed")
        val engines = listOf("Rhino", "QuickJS", "Node")
        val runs = mutableListOf<JsonObject>()
        try {
            McpVdTool.withDisplayLifecycle {
                val list = vd("vdlist").getAsJsonArray("screens")
                assumeTrue("All three displays must be idle", list.size() == 3 &&
                    list.all { it.asJsonObject["displayId"].asInt == -1 })
                check(dir.mkdir())
                for (slot in 1..3) {
                    val opened = when (slot) {
                        2 -> vd("vdstart", "slot" to 2, "w" to 1200, "h" to 720, "dpi" to 320)
                        3 -> vd("vdstart", "slot" to 3, "w" to 720, "h" to 1600, "dpi" to 320)
                        else -> vd("vdstart", "slot" to slot)
                    }
                    val id = opened["displayId"].asInt
                    check(id > 0 && id !in screens.values)
                    screens[slot] = id
                    check(opened["focusIsolated"].asBoolean) { "Test requires isolated focus" }
                }
            }
            val useWindows = InstrumentationRegistry.getArguments().getString("vdControls") == "true"
            if (useWindows) {
                vd("vdtriple", "mode" to "show")
                check(vd("vdlist").getAsJsonArray("screens").all { it.asJsonObject["floating"].asBoolean })
            }
            for ((i, engine) in engines.withIndex()) {
                val name = "sample/$engine 引擎/三引擎统一示例/界面工作室-$engine.js"
                val source = context.assets.open(name).bufferedReader().use { it.readText() }
                val fixture = source.replace("""<text id=\"studio_status\"""",
                    """<text bg=\"${colors[i]}\" padding=\"18\" id=\"studio_status\"""")
                check(fixture != source)
                val script = File(dir, "$engine.js")
                check(script.createNewFile())
                written[script] = fixture
                script.writeText(fixture)
                val run = vd("vdscript", "slot" to i + 1, "path" to dir.name + "/" + script.name,
                    "showPreview" to useWindows)
                if (useWindows) {
                    val preview = run.getAsJsonObject("preview")
                    check(preview["displayId"].asInt == screens[i + 1] && preview["slot"].asInt == i + 1)
                    check(preview["reusedPreview"].asBoolean)
                }
                check(run["displayId"].asInt == screens[i + 1] && run["status"].asString == "ATTACHED")
                check(run["engine"].asString == listOf("rhino", "quickjs", "nodejs")[i])
                runs.add(run)
            }
            val deadline = SystemClock.elapsedRealtime() + 6000
            var found: List<Boolean>
            while (true) {
                val snapshot = vd("vdcompare", "outPath" to image.absolutePath)
                val frames = snapshot.getAsJsonArray("screens").map { it.asJsonObject }
                check(frames.map { it["slot"].asInt } == screens.keys.toList())
                check(frames.map { it.getAsJsonObject("frame")["displayId"].asInt } == screens.values.toList())
                check(image.isFile && image.length() == snapshot["bytes"].asLong)
                val bitmap = checkNotNull(android.graphics.BitmapFactory.decodeFile(image.absolutePath))
                try {
                    check(bitmap.width == snapshot["width"].asInt && bitmap.height == snapshot["height"].asInt)
                    found = (0..2).map { i ->
                        val x = (2 * i + 1) * bitmap.width / 6
                        (0 until bitmap.height).count { y ->
                            val color = bitmap.getPixel(x, y)
                            val rgb = listOf(android.graphics.Color.red(color), android.graphics.Color.green(color),
                                android.graphics.Color.blue(color))
                            rgb[i] > 170 && rgb[(i + 1) % 3] < 95 && rgb[(i + 2) % 3] < 95
                        } >= 6
                    }
                } finally { bitmap.recycle() }
                if (found.all { it }) break
                check(SystemClock.elapsedRealtime() < deadline) { "Comparison markers $found" }
                SystemClock.sleep(120)
            }
            if (useWindows) verifyIndependentOverlays(screens)
            rpc("vd_control", ToolkitIo.json("op" to "vdscriptstop", "slot" to 1,
                "runId" to runs[1]["runId"]), fail = true)
            for ((i, run) in runs.withIndex()) {
                val item = vd("vdscripts", "slot" to i + 1).getAsJsonArray("scripts").single().asJsonObject
                check(item["runId"] == run["runId"])
                check(vd("vdscriptstop", "slot" to i + 1, "runId" to item["runId"])["stopRequested"].asBoolean)
                val terminal = rpc("wait_execution", ToolkitIo.json("executionId" to run["executionId"], "timeoutSeconds" to 15))
                check(terminal["status"].asString == "STOPPED")
            }
            if (useWindows) verifySameScriptAcrossScreens(screens, dir.name + "/Rhino.js")
        } finally {
            tools.stopRuns()
            for ((slot, displayId) in screens) {
                McpVdTool.call(ToolkitIo.json("op" to "vdstop", "slot" to slot, "displayId" to displayId))
            }
            for ((script, data) in written) {
                if (script.canonicalFile.parentFile == dir && script.isFile && script.readText() == data) check(script.delete())
            }
            if (image.isFile && image.canonicalFile.parentFile == dir) check(image.delete())
            if (screens.isNotEmpty()) check(dir.delete())
        }
    }
}
