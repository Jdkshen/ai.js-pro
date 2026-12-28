package com.jdkshen.aijspro.mcp

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.jdkshen.aijspro.Pref
import org.junit.Test
import java.io.File
import java.util.UUID

/** Run on an idle, unlocked device with overlay permission. No HTTP listener or network access. */
class ViewHostControlDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val tools = McpTools(context) {}
    private var seq = 0
    private val session = JsonObject()

    private fun call(name: String, args: JsonObject): JsonObject {
        val request = ToolkitIo.json("jsonrpc" to "2.0", "id" to ++seq, "method" to "tools/call",
            "params" to ToolkitIo.json("name" to name, "arguments" to args))
        val started = SystemClock.elapsedRealtime()
        val response = checkNotNull(tools.handle(request))
        val result = response.getAsJsonObject("result")
        val reply = checkNotNull(result?.getAsJsonObject("structuredContent")) { response.toString().take(350) }
        Log.i("ViewHostQA", "#$seq ${args.get("action") ?: name} ${SystemClock.elapsedRealtime() - started}ms " +
            "ok=${reply.get("ok")} status=${reply.get("status")}")
        return reply
    }

    private fun request(action: String, vararg params: Pair<String, Any?>): JsonObject {
        val args = ToolkitIo.json("action" to action, *params)
        session.entrySet().forEach { args.add(it.key, it.value) }
        return call("viewhost_control", args)
    }

    private fun send(action: String, vararg params: Pair<String, Any?>): JsonObject {
        val reply = request(action, *params)
        check(reply["ok"]?.asBoolean == true) { "$action failed: ${reply.toString().take(550)}" }
        return reply.getAsJsonObject("data")
    }

    private fun sample(engine: String): String {
        val rows = (1..315).joinToString("") { """<text h="24" text="row$it"/>""" }
        val xml = """<vertical w="*" h="*" bg="#ffffff"><text id="qaLabel" text="ready" h="36"/><input id="qaInput" hint="input" h="54"/><button id="qaFirst" text="保存"/><button id="qaSecond" text="保存"/><scroll id="qaList" w="*" h="*"><vertical>$rows<button id="qaLast" text="末尾"/></vertical></scroll></vertical>"""
        return if (engine == "nodejs") """
            "ui nodejs";
            require("rhino").install();
            const ui=require("ui");
            class Page extends ui.Activity {
                get layoutXml(){return '$xml';}
                onContentViewSet(root){
                    const b=root.binding;
                    ui.runOnUiThread(()=>{
                        for(const k of ["qaFirst","qaSecond","qaLast"])
                            b[k].setOnClickListener(()=>{ ui.runOnUiThread(()=>b.qaLabel.setText(k)); });
                    });
                }
            }
            ui.setMainActivity(Page,{hostResourcesOnly:true});
        """.trimIndent() else """
            "ui $engine";
            ui.layout('$xml');
            ["qaFirst","qaSecond","qaLast"].forEach(function(k) {
                ui.findView(k).on("click",function(){ui.findView("qaLabel").setText(k);});
            });
        """.trimIndent()
    }

    private fun visible(target: Pair<String, String>, text: String) {
        val end = SystemClock.elapsedRealtime() + 4000
        do {
            val nodes = send("query", target, "scope" to "visible").getAsJsonArray("nodes")
            if (nodes.any { it.asJsonObject.get("text")?.asString == text }) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < end)
        error("Missing visible text: $text")
    }

    private fun status(launch: JsonObject) = call("get_execution",
        ToolkitIo.json("executionId" to launch["executionId"], "includeLogs" to false))["status"].asString

    private fun closeOne(launch: JsonObject, last: Boolean) {
        val data = send("closeTarget", "targetId" to launch["targetId"])
        check(data["targetClosed"].asBoolean && data["closed"].asBoolean == last) { data.toString() }
        val end = SystemClock.elapsedRealtime() + 6000
        while (status(launch) != "STOPPED" && SystemClock.elapsedRealtime() < end) SystemClock.sleep(150)
        check(status(launch) == "STOPPED")
    }

    @Test fun slowWriteKeepsExactExecutionReachable() = withSession { dir, samples ->
        val file = File(dir, "slow.js")
        val source = """
            "ui rhino";
            ui.layout('<vertical><text id="qaLabel" text="ready"/><input id="qaInput" hint="input"/></vertical>');
            var writes=0;
            ui.findView("qaInput").addTextChangedListener(new android.text.TextWatcher({
                beforeTextChanged:function(){},
                onTextChanged:function(){},
                afterTextChanged:function(){
                    android.os.SystemClock.sleep(2200);
                    ui.findView("qaLabel").setText("writes-"+(++writes));
                }
            }));
        """.trimIndent()
        samples[file] = source
        file.writeText(source)
        val launch = send("launch", "path" to "${dir.name}/${file.name}")
        val target = "targetId" to launch["targetId"].asString
        visible(target, "ready")
        val reply = request("setText", target, "value" to "slow-probe", "timeoutSeconds" to 1)
        check(!reply["ok"].asBoolean && reply["unknownOutcome"]?.asBoolean == true &&
            reply["retrySameArguments"]?.asBoolean == false) { reply.toString().take(500) }
        check(!reply.toString().contains("slow-probe"))
        SystemClock.sleep(2400)
        val recovered = send("state")
        check(recovered["active"].asBoolean && recovered["applying"]?.asBoolean != true)
        check(recovered.getAsJsonArray("launchHistory").any {
            it.asJsonObject["executionId"] == launch["executionId"] &&
                it.asJsonObject["targetId"] == launch["targetId"] &&
                it.asJsonObject["status"].asString == "RUNNING"
        })
        visible(target, "writes-1")
        closeOne(launch, true)
    }

    private fun withSession(body: (File, MutableMap<File, String>) -> Unit) {
        val base = File(Pref.getScriptDirPath(), McpSettings.operationPath(context)).canonicalFile
        val dir = File(base, "vh-qa-${UUID.randomUUID()}")
        val samples = mutableMapOf<File, String>()
        try {
            check(send("state")["active"].asBoolean == false) { "Existing session, leave it alone" }
            check(dir.mkdirs())
            val start = send("start")
            check(start["created"].asBoolean)
            session.add("sessionId", start["sessionId"])
            session.add("generation", start["generation"])
            body(dir, samples)
            session.remove("sessionId")
            session.remove("generation")
            check(!send("state")["active"].asBoolean)
        } finally {
            if (session.has("sessionId")) runCatching { send("close") }
            tools.stopRuns()
            samples.forEach { (file, contents) ->
                if (file.isFile && file.readText() == contents) file.delete()
            }
            dir.delete()
        }
    }

    private fun spinnerSample(engine: String): String {
        val xml = """<vertical w="*" h="*" bg="#ffffff" padding="16"><text text="$engine-page"/><spinner id="qaDefault" h="52" w="*" entries="默认甲|默认乙|默认丙"/><spinner id="qaDropdown" h="52" w="*" entries="下拉甲|下拉乙|下拉丙" spinnerMode="dropdown"/><spinner id="qaDialog" h="52" w="*" entries="对话甲|对话乙|对话丙" spinnerMode="dialog"/></vertical>"""
        return if (engine == "nodejs") """
            "ui nodejs";
            require("rhino").install();
            const ui=require("ui");
            class Page extends ui.Activity {
                get layoutXml(){return '$xml';}
            }
            ui.setMainActivity(Page,{hostResourcesOnly:true});
        """.trimIndent() else """
            "ui $engine";
            ui.layout('$xml');
        """.trimIndent()
    }

    @Test fun proBottomNavigationAliases() = withSession { dir, samples ->
        for (engine in listOf("rhino", "quickjs", "nodejs")) {
            val file = File(dir, "$engine-nav.js")
            val layout = """<vertical w="*" h="*"><text id="status" text="$engine"/><bottomnaviagtion id="legacy" bg="#ffffff" w="*" h="auto"/><bottomnavigation id="normal" w="*" h="auto"/></vertical>"""
            val check = """
                for(var i=0; i<2; i++){
                    var nav = get(i===0 ? "legacy" : "normal");
                    var menu = nav.getMenu();
                    menu.add(0,101,0,"One");menu.add(0,102,1,"Two");
                    nav.setSelectedItemId(102);
                    if(menu.size()!==2 || Number(nav.getSelectedItemId())!==102)
                        throw new Error("bottom navigation item mismatch");
                }
                get("status").setText("$engine-nav-ok");
            """.trimIndent()
            samples[file] = when (engine) {
                "nodejs" -> """
                    "ui nodejs";
                    require("rhino").install();
                    const ui=require("ui");
                    class Page extends ui.Activity {
                        get layoutXml(){return '$layout';}
                        onContentViewSet(root){
                            ui.runOnUiThread(()=>{
                                const get=k=>root.binding[k];
                                $check
                            });
                        }
                    }
                    ui.setMainActivity(Page,{hostResourcesOnly:true});
                """.trimIndent()
                else -> """
                    "ui $engine";
                    ui.layout('$layout');
                    function probeNav() {
                        function get(k){return ui.findView(k);}
                        $check
                    }
                    ${if (engine == "quickjs") "runOnMainThread(probeNav);" else "probeNav();"}
                """.trimIndent()
            }
            file.writeText(samples.getValue(file))
            val tab = send("launch", "path" to "${dir.name}/${file.name}", "timeoutSeconds" to 30)
            val target = "targetId" to tab["targetId"].asString
            visible(target, "$engine-nav-ok")
            Log.i("ViewHostQA", "$engine both bottom navigation tags and menu selection passed")
        }
        send("close")
    }

    @Test fun nativeAlertsStayInTheirOwnTab() = withSession { dir, samples ->
        val tabs = listOf("rhino", "quickjs", "nodejs").map { engine ->
            val file = File(dir, "$engine-alert.js")
            val xml = """<vertical w="*" h="*" bg="#ffffff"><button id="qaAlert" text="$engine-open"/></vertical>"""
            samples[file] = if (engine == "nodejs") """
                "ui nodejs";
                require("rhino").install();
                const ui=require("ui");
                class Page extends ui.Activity {
                    get layoutXml(){return '$xml';}
                    onContentViewSet(root){
                        const view=root.binding.qaAlert;
                        ui.runOnUiThread(()=>view.setOnClickListener(()=>{
                            new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                                .setMessage("$engine-body").setPositiveButton("Confirm",null).show();
                        }));
                    }
                }
                ui.setMainActivity(Page,{hostResourcesOnly:true});
            """.trimIndent() else """
                "ui $engine";
                ui.layout('$xml');
                ui.findView("qaAlert").on("click",function(){
                    var b=new android.app.AlertDialog.Builder(activity);
                    b.setMessage("$engine-body").setPositiveButton("Confirm",null);
                    ${if (engine == "quickjs") "b.create().show();" else "b.show();"}
                });
            """.trimIndent()
            file.writeText(samples.getValue(file))
            val tab = send("launch", "path" to "${dir.name}/${file.name}", "timeoutSeconds" to 30)
            val target = "targetId" to tab["targetId"].asString
            visible(target, "$engine-open")
            send("tap", target, "id" to "qaAlert")
            visible(target, "$engine-body")
            check(send("query", target)["dialog"].asBoolean)
            tab to engine
        }
        for ((tab, engine) in tabs.asReversed()) {
            val target = "targetId" to tab["targetId"].asString
            send("host", target)
            visible(target, "$engine-body")
            send("tap", target, "text" to "Confirm")
            visible(target, "$engine-open")
            send("tap", target, "id" to "qaAlert")
            visible(target, "$engine-body")
            closeOne(tab, engine == "rhino")
        }
    }

    @Test fun hostedSpinnerModesAndSelection() = withSession { dir, samples ->
        val tabs = listOf("rhino", "quickjs", "nodejs").map { engine ->
            val file = File(dir, "$engine-spinner.js")
            samples[file] = spinnerSample(engine)
            file.writeText(samples.getValue(file))
            val launch = send("launch", "path" to "${dir.name}/${file.name}", "timeoutSeconds" to 30)
            val target = "targetId" to launch["targetId"].asString
            val title = "$engine-page"

            fun expectPicker(dialog: Boolean, vararg labels: String) {
                val deadline = SystemClock.elapsedRealtime() + 4000
                do {
                    val data = send("query", target, "scope" to "visible")
                    val seen = data.getAsJsonArray("nodes").mapNotNull { it.asJsonObject["text"]?.asString }
                    if (data["dialog"]?.asBoolean == dialog && (title in seen) == !dialog &&
                        labels.all { it in seen }) return
                    check(SystemClock.elapsedRealtime() < deadline) {
                        "$engine dialog=$dialog expected ${labels.toList()} but got ${data["dialog"]} $seen"
                    }
                    SystemClock.sleep(100)
                } while (true)
            }

            expectPicker(false, "默认甲", "下拉甲", "对话甲")
            for ((id, name) in listOf("qaDefault" to "默认", "qaDropdown" to "下拉", "qaDialog" to "对话")) {
                // Tap the Spinner itself, never a separate script button calling setSelection.
                send("tap", target, "id" to id)
                expectPicker(true, "${name}甲", "${name}乙", "${name}丙")
                send("tap", target, "text" to "${name}乙")
                expectPicker(false, "${name}乙")
                Log.i("ViewHostQA", "$engine $id selection passed")
            }
            send("tap", target, "id" to "qaDropdown")
            expectPicker(true, "下拉甲", "下拉乙")
            send("tap", target, "x" to 1, "y" to 1)
            expectPicker(false, "默认乙", "下拉乙", "对话乙")
            Log.i("ViewHostQA", "$engine dropdown outside cancellation passed")
            launch
        }
        for (index in tabs.indices.reversed()) {
            val tab = tabs[index]
            val target = "targetId" to tab["targetId"].asString
            send("host", target)
            visible(target, "默认乙")
            send("tap", target, "id" to "qaDefault")
            visible(target, "默认丙")
            closeOne(tab, index == 0)
        }
    }

    private fun launchSample(dir: File, samples: MutableMap<File, String>, name: String, source: String): JsonObject {
        val file = File(dir, "$name.js")
        samples[file] = source
        file.writeText(source)
        return send("launch", "path" to "${dir.name}/${file.name}", "timeoutSeconds" to 30)
    }

    @Test fun coveredButtonsAndRestoredExecutions() = withSession { dir, samples ->
        val tabs = listOf("rhino", "quickjs", "nodejs").map { engine ->
            val file = sample(engine)
                .replace(Regex("""<text h="24" text="row[0-9]+"/>"""), "")
                .replace("""<button id="qaFirst" text="保存"/><button id="qaSecond" text="保存"/>""",
                    """<frame w="*" h="70"><button id="qaFirst" w="*" h="*" text="below"/><button id="qaSecond" w="*" h="*" text="above"/></frame>""")
            val launch = launchSample(dir, samples, engine, file)
            val target = "targetId" to launch["targetId"].asString
            visible(target, "above")
            for (selector in listOf("id" to "qaFirst", "text" to "below")) {
                val reply = request("tap", target, selector)
                val error = reply.getAsJsonObject("error")
                check(error?.get("code")?.asString == "NODE_OCCLUDED" && error.has("topmost")) {
                    "$engine ${reply.toString().take(500)}"
                }
            }
            visible(target, "ready")
            val box = send("query", target).getAsJsonArray("nodes")
                .first { it.asJsonObject["text"]?.asString == "above" }.asJsonObject.getAsJsonObject("visibleBounds")
            send("tap", target, "x" to (box["left"].asInt + box["right"].asInt) / 2,
                "y" to (box["top"].asInt + box["bottom"].asInt) / 2)
            visible(target, "qaSecond")
            Log.i("ViewHostQA", "$engine covered buttons passed")
            launch
        }
        val (rhino, quick, node) = tabs
        check(send("restore", "targetId" to quick["targetId"])["applied"].asBoolean)
        closeOne(quick, false)
        check(status(rhino) == "RUNNING" && status(node) == "RUNNING")
        check(send("restore", "targetId" to node["targetId"])["applied"].asBoolean)
        val closed = send("close")
        check(closed["closed"].asBoolean && closed.has("stillRunningExecutionIds")) { closed.toString().take(600) }
        for (launch in listOf(node, rhino)) {
            val end = SystemClock.elapsedRealtime() + 6000
            while (status(launch) != "STOPPED" && SystemClock.elapsedRealtime() < end) SystemClock.sleep(150)
            check(status(launch) == "STOPPED")
        }
    }

    private fun verifySnapshot(target: Pair<String, String>, dir: File, name: String) {
        val png = File(dir, "$name.png")
        check(!png.exists())
        try {
            val meta = send("snap", target, "path" to "${dir.name}/${png.name}").getAsJsonObject("result")
            check(meta["bytes"].asLong == png.length() && png.length() > 32)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(png.absolutePath, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == "image/png")
        } finally {
            png.delete()
        }
    }

    @Test fun quickJsTransientWindows() = checkTransientWindows("quickjs")
    @Test fun nodeTransientWindows() = checkTransientWindows("nodejs")

    private fun checkTransientWindows(engine: String) = withSession { dir, samples ->
        val xml = """<vertical id="qaPage" w="*" h="*"><button id="anchor" text="popup-open"/><button id="plain" text="dialog-open"/></vertical>"""
        val script = if (engine == "nodejs") """
            "ui nodejs";
            require("rhino").install();
            const ui = require("ui");
            class Page extends ui.Activity {
                get layoutXml() { return '$xml'; }
                onContentViewSet(root) {
                    const a = root.binding.anchor, d = root.binding.plain;
                    ui.runOnUiThread(() => {
                        a.setOnClickListener(() => ui.runOnUiThread(() => {
                            const p = new android.widget.PopupWindow(this);
                            const btn = new android.widget.Button(this);
                            btn.setText("popup-dismiss");
                            btn.setOnClickListener(() => ui.runOnUiThread(() => p.dismiss()));
                            p.setContentView(btn); p.setWidth(660); p.setHeight(200);
                            p.setFocusable(true); p.showAsDropDown(a);
                        }));
                        d.setOnClickListener(() => ui.runOnUiThread(() => {
                            const dialog = new android.app.Dialog(this);
                            const btn = new android.widget.Button(this);
                            btn.setText("dialog-dismiss");
                            btn.setOnClickListener(() => ui.runOnUiThread(() => dialog.dismiss()));
                            dialog.setContentView(btn); dialog.show();
                        }));
                    });
                }
            }
            ui.setMainActivity(Page,{hostResourcesOnly:true});
        """.trimIndent() else """
            "ui quickjs";
            ui.layout('${xml.replace("</vertical>", """<button id="pd" text="popup-dismiss"/><button id="dd" text="dialog-dismiss"/></vertical>""")}');
            var p, dialog;
            var parent=ui.findView("qaPage");
            var anchor=parent.getChildAt(0), pd=parent.getChildAt(2), dd=parent.getChildAt(3);
            ui.findView("pd").on("click",function(){ p.dismiss(); });
            ui.findView("dd").on("click",function(){ dialog.dismiss(); });
            parent.removeViewAt(3); parent.removeViewAt(2);
            ui.findView("anchor").on("click",function(){
                p=new android.widget.PopupWindow(activity);
                p.setContentView(pd); p.setHeight(200); p.setWidth(660);
                p.setFocusable(true); p.showAsDropDown(anchor);
            });
            ui.findView("plain").on("click",function(){
                dialog=new android.app.Dialog(activity);
                dialog.setContentView(dd); dialog.show();
            });
        """.trimIndent()
        val tab = launchSample(dir, samples, engine, script)
        val target = "targetId" to tab["targetId"].asString
        for (name in listOf("dialog", "popup")) {
            visible(target, "$name-open")
            send("tap", target, "text" to "$name-open")
            visible(target, "$name-dismiss")
            check(send("query", target, "scope" to "visible")["dialog"].asBoolean)
            send("tap", target, "text" to "$name-dismiss")
            visible(target, "$name-open")
            Log.i("ViewHostQA", "$engine $name returned to page")
        }
        verifySnapshot(target, dir, engine)
        closeOne(tab, true)
    }

    @Test fun backDismissesOnlyTheHostedDialog() = withSession { dir, samples ->
        val script = """
            "ui rhino";
            ui.layout('<vertical><button id="opener" text="open-back"/></vertical>');
            var d;
            ui.opener.on("click",function(){
                d=new android.app.Dialog(activity);
                var b=new android.widget.Button(activity);
                b.setText("dispatch-back");
                b.setOnClickListener(new android.view.View.OnClickListener({onClick:function(){
                    // Send both events to the current modal only, never to the phone's foreground app.
                    var modal=activity.getHostedDialogRoot();
                    var K=android.view.KeyEvent;
                    modal.dispatchKeyEvent(new K(K.ACTION_DOWN,K.KEYCODE_BACK));
                    modal.dispatchKeyEvent(new K(K.ACTION_UP,K.KEYCODE_BACK));
                }}));
                d.setContentView(b);
                d.show();
            });
        """.trimIndent()
        val tab = launchSample(dir, samples, "dialog-back", script)
        val target = "targetId" to tab["targetId"].asString
        repeat(2) {
            visible(target, "open-back")
            send("tap", target, "id" to "opener")
            visible(target, "dispatch-back")
            check(send("query", target)["dialog"].asBoolean)
            send("tap", target, "text" to "dispatch-back")
            visible(target, "open-back")
            check(!send("query", target)["dialog"].asBoolean)
            check(status(tab) == "RUNNING")
        }
        closeOne(tab, true)
    }

    @Test fun popupDialogAndScroll() = withSession { dir, samples ->
        val xml = """<vertical w="*" h="*" bg="#ffffff"><button id="anchor" text="open-popup"/><button id="plain" text="open-dialog"/><scroll id="listQA" h="*" w="*"><vertical><text h="3200" text="begin"/><text h="100" text="end"/></vertical></scroll></vertical>"""
        val script = """
            "ui rhino";
            ui.layout('$xml');
            var popup,dialog;
            ui.anchor.on("click",function(){
                popup=new android.widget.PopupWindow(activity);
                var b=new android.widget.Button(activity);
                b.setText("dismiss-popup");
                b.setOnClickListener(new android.view.View.OnClickListener({onClick:function(){popup.dismiss();}}));
                popup.setContentView(b);
                popup.setHeight(200);popup.setWidth(650);
                popup.setFocusable(true);popup.showAsDropDown(ui.anchor);
            });
            ui.plain.on("click",function(){
                dialog=new android.app.Dialog(activity);
                var b=new android.widget.Button(activity);
                b.setText("dismiss-dialog");
                b.setOnClickListener(new android.view.View.OnClickListener({onClick:function(){dialog.dismiss();}}));
                dialog.setContentView(b);dialog.show();
            });
        """.trimIndent()
        val tab = launchSample(dir, samples, "popup", script)
        val target = "targetId" to tab["targetId"].asString
        for (name in listOf("popup","dialog")) {
            visible(target, "open-$name")
            send("tap", target, "text" to "open-$name")
            visible(target, "dismiss-$name")
            check(send("query", target)["dialog"].asBoolean)
            if (name == "popup") {
                val targets = send("targets").getAsJsonArray("targets")
                check(targets.any { it.asJsonObject.get("ownerTargetId")?.asString == target.second &&
                    it.asJsonObject.get("kind")?.asString == "window" }) { targets.toString().take(640) }
                verifySnapshot(target, dir, "popup")
            }
            send("tap", target, "text" to "dismiss-$name")
            visible(target, "open-$name")
            check(!send("query", target)["dialog"].asBoolean)
            Log.i("ViewHostQA", "$name returned to page")
        }
        repeat(20) {
            val receipt = send("scroll", target, "id" to "listQA", "dy" to if (it % 2 == 0) 60000 else -60000)
            check(receipt["applied"].asBoolean && !receipt["unknownOutcome"].asBoolean &&
                receipt["failedRevision"].asInt == 0 && receipt["unknownRevision"].asInt == 0) { receipt.toString().take(500) }
            if (it % 2 == 0) visible(target, "end")
        }
        closeOne(tab, true)
    }

    @Test fun mixedTabsControlsAndClose() = withSession { dir, samples ->
        val tabs = listOf("rhino", "quickjs", "nodejs").map { engine ->
            val file = File(dir, "$engine.js")
            samples[file] = sample(engine)
            file.writeText(samples.getValue(file))
            val launch = send("launch", "path" to "${dir.name}/${file.name}", "timeoutSeconds" to 30)
            val target = "targetId" to launch["targetId"].asString
            visible(target, "ready")
            send("setText", target, "index" to 0, "value" to "written-$engine")
            visible(target, "written-$engine")
            val dup = request("tap", target, "text" to "保存")
            check(dup.getAsJsonObject("error")?.get("code")?.asString == "NODE_AMBIGUOUS") { dup.toString().take(400) }
            check(dup.getAsJsonObject("error")["candidateCount"].asInt == 2)
            visible(target, "ready")
            send("tap", target, "text" to "保存", "occurrence" to 2)
            visible(target, "qaSecond")
            send("tap", target, "id" to "qaFirst")
            visible(target, "qaFirst")
            val page = send("query", target, "scope" to "all", "limit" to 25)
            check(page["nextOffset"].asInt == 25)
            val tail = send("query", target, "scope" to "all", "offset" to 300)
            check(tail.getAsJsonArray("nodes").any { it.asJsonObject.get("text")?.asString == "末尾" })
            check(request("tap", target, "text" to "末尾")["ok"].asBoolean == false)
            send("scroll", target, "id" to "qaList", "dy" to 60000)
            visible(target, "末尾")
            send("tap", target, "text" to "末尾")
            visible(target, "qaLast")
            Log.i("ViewHostQA", "$engine controls passed")
            launch
        }
        val (rhino, quick, node) = tabs
        check(request("close", "targetId" to quick["targetId"])["ok"].asBoolean == false)
        check(tabs.all { status(it) == "RUNNING" })
        closeOne(quick, false)
        check(status(rhino) == "RUNNING" && status(node) == "RUNNING")
        for (tab in listOf(rhino, node)) {
            val target = "targetId" to tab["targetId"].asString
            send("host", target)
            send("tap", target, "id" to "qaSecond")
            visible(target, "qaSecond")
        }
        closeOne(node, false)
        closeOne(rhino, true)
    }
}
