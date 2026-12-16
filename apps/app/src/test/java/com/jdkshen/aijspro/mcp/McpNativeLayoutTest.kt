package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.jdkshen.aijspro.ui.editor.NativeLayoutFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class McpNativeLayoutTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "工程/app/src/main/res/layout-land/page.xml"
    private val xml = """<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android">
        <!-- 原稿 -->
        <TextView android:id="@+id/title" android:padding="4dp" android:onClick="history" android:text="📚历史"/>
    </FrameLayout>"""
    private val hash = NativeLayoutFiles.sha(xml)
    private val edits = listOf(ToolkitIo.json("id" to "title",
        "attrs" to ToolkitIo.json("android:text" to "标题&说明", "android:padding" to null)))

    private fun request(action: String, vararg args: Pair<String,Any?>) =
        ToolkitIo.json("action" to action, "path" to path, *args)
    private fun file(): File = File(temp.root,path).apply {
        parentFile!!.mkdirs()
        writeText(xml)
    }
    private fun read(args: JsonObject) = McpUiStudio.call(args,{ fail("unexpected write") }) {
        McpNativeLayout.execute(temp.root,it) { error("must not render or build") }
    }
    private fun rejected(args: JsonObject) {
        assertThrows(IllegalArgumentException::class.java) {
            McpUiStudio.call(args,{ fail("write") },{ fail("execute") }) { error("unexpected request") }
        }
    }

    @Test fun androidActionsAreDiscoverableInToolAndSchemaResponses() {
        val response=McpUiStudio.call(JsonObject(),{ fail() }) {
            JSONObject().put("actions",JSONArray().put("schema"))
        }
        val names=response.getAsJsonArray("actions").map { it.asString }
        assertEquals(listOf("schema")+McpNativeLayout.actions.keys+McpStudioProject.actions.keys+
            listOf("runtime_targets","runtime_import","runtime_match","runtime_begin","runtime_move","runtime_end"),names)
        assertTrue(response["runtimeRules"].asString.contains("runtime_end"))
        // 5 种 discoveryStatus 的说明必须与手机 StudioDialog.chooseWindow 共用 StudioLiveChannel.DiscoveryReason。
        val rules = response["runtimeRules"].asString
        for (status in listOf("READY", "NO_ENDPOINT", "NO_WINDOW", "WINDOW_NOT_READY", "UNAVAILABLE")) {
            assertTrue(status, rules.contains(status + "（"))
        }
        assertTrue(rules.contains(com.jdkshen.aijspro.ui.editor.StudioLiveChannel.DiscoveryReason.reason("NO_ENDPOINT")))
        assertTrue(response["androidRules"].asString.contains("android_apply"))
        val props=McpUiStudio.schema().getAsJsonObject("properties")
        for (key in McpNativeLayout.actions.values.flatten()) assertTrue(key,props.has(key))
        assertEquals(960,props.getAsJsonObject("widthDp")["maximum"].asInt)
    }

    @Test fun sourceAndNodesHaveIndependentCursorsAndVersionChecks() {
        file()
        val start=xml.indexOf("📚")
        val a=read(request("android_read","limit" to start+1,"nodeLimit" to 1))
        assertEquals(hash,a["sha256"].asString)
        assertEquals(start,a["nextOffset"].asInt)
        assertEquals(1,a["nextNodeOffset"].asInt)
        assertEquals(2,a["nodeCount"].asInt)
        val b=read(request("android_read","offset" to start,"expectedSha256" to hash,"nodeOffset" to 1))
        assertEquals(xml,a["source"].asString+b["source"].asString)
        assertTrue(b["nextOffset"].isJsonNull && b["nextNodeOffset"].isJsonNull)
        assertEquals("title",b.getAsJsonArray("nodes").single().asJsonObject["id"].asString)
        val tiny=read(request("android_read","offset" to start,"limit" to 1,"nodeLimit" to 0))
        assertEquals("📚",tiny["source"].asString)
        assertTrue(tiny.getAsJsonArray("nodes").size()==0)
        assertThrows(IllegalArgumentException::class.java){read(request("android_read","offset" to start+1))}
        val stale = assertThrows(ToolkitException::class.java) {
            read(request("android_read","expectedSha256" to "e".repeat(64)))
        }
        assertEquals("VERSION_CONFLICT", stale.code)
        assertTrue(stale.message.orEmpty().contains("android_read"))
        assertFalse(stale.retrySameArguments)
    }

    @Test fun dryRunKeepsFileAndListenerPreservesNullAndReportsBothVersions() {
        val original=file()
        val result=read(request("android_edit","edits" to edits,"expectedSha256" to hash))
        val changed=result["source"].asString
        assertEquals(xml,original.readText())
        assertTrue(changed.contains("标题&amp;说明") && changed.contains("<!-- 原稿 -->"))
        assertTrue(changed.contains("android:onClick=\"history\"") && !changed.contains("android:padding"))
        assertEquals(hash,result["sha256"].asString)
        assertEquals(NativeLayoutFiles.sha(changed),result["resultSha256"].asString)
        assertFalse(result["applied"].asBoolean)
        assertTrue(result["diff"].asString.isNotBlank())
        val unsafe=listOf(ToolkitIo.json("id" to "title","attrs" to ToolkitIo.json("android:onClick" to "other")))
        assertThrows(IllegalArgumentException::class.java){read(request("android_edit","edits" to unsafe))}
    }

    @Test fun absoluteLayoutOutsideRootWrongResourceFoldersAndParentTraversalAreRejected() {
        val real=file()
        assertEquals(real.canonicalFile, McpNativeLayout.resolve(temp.root,real.absolutePath))
        val outside=temp.newFolder("范围")
        assertThrows(IllegalArgumentException::class.java){McpNativeLayout.resolve(outside,real.absolutePath)}
        for (raw in listOf("res/values/main.xml","res/layout/test.java","res/layoutfake/page.xml","test.xml"))
            assertThrows(IllegalArgumentException::class.java){McpNativeLayout.resolve(temp.root,raw)}
        rejected(request("android_read","path" to "../res/layout/test.xml"))
        rejected(request("android_read","path" to "..\\res\\layout\\test.xml"))
        rejected(request("android_read","path" to "res/layout/\u0000test.xml"))
    }

    @Test fun onlyTypedEditsAndVersionedWritesAreAdmitted() {
        for (action in listOf("android_apply","android_rollback")) {
            val args=request(action)
            if (action=="android_apply") args.add("edits",ToolkitIo.json("edits" to edits)["edits"])
            rejected(args)
            args.addProperty("expectedSha256","invalid")
            rejected(args)
            args.addProperty("expectedSha256",hash)
            assertThrows(SecurityException::class.java) {
                McpUiStudio.call(args,{ throw SecurityException("blocked") }) { error("must not dispatch") }
            }
            var checked=false
            McpUiStudio.call(args,{checked=true}) { assertTrue(checked);it }
            args.addProperty("source","<TextView/>")
            rejected(args)
        }
        for (bad in listOf(true,1,listOf("abc"),ToolkitIo.json("nested" to true))) {
            val change=ToolkitIo.json("id" to "title","attrs" to ToolkitIo.json("android:text" to bad))
            rejected(request("android_edit","edits" to listOf(change)))
        }
        rejected(request("android_edit","edits" to emptyList<String>()))
        rejected(request("android_edit","edits" to List(129){ edits.first() }))
        rejected(request("android_read","nodeLimit" to 33))
        rejected(request("android_read","widthDp" to 480))
    }

    @Test fun previewDoesNotWriteOrExecuteAndLimitChangesAreScopedToAndroid() {
        val preview=request("android_preview","widthDp" to 960,"heightDp" to 240,"dark" to true,"source" to xml)
        val draft=McpUiStudio.call(preview,{fail()},{fail()}){it}
        assertEquals(xml,draft["source"].asString)
        assertTrue(draft["dark"].asBoolean)
        assertEquals(960,draft["widthDp"].asInt)
        rejected(request("android_preview","source" to xml,"edits" to edits))
        rejected(request("android_preview","dark" to "false"))
        rejected(request("android_preview","widthDp" to 961))
        rejected(request("android_preview","heightDp" to 1201))
        rejected(ToolkitIo.json("action" to "preview","widthDp" to 960,"document" to JsonObject()))
    }

    @Test fun buildRequiresBothExplicitConfirmationAndTheExecutionGate() {
        val build=request("android_build","expectedSha256" to hash)
        rejected(build)
        build.addProperty("confirmBuild","true")
        rejected(build)
        build.addProperty("confirmBuild",true)
        rejected(request("android_build","confirmBuild" to true))
        assertThrows(SecurityException::class.java) {
            McpUiStudio.call(build,{fail()},{throw SecurityException("execution disabled")}) { error("must not dispatch") }
        }
        var checked=false
        McpUiStudio.call(build,{fail()},{checked=true}) { assertTrue(checked);it }
        val status=ToolkitIo.json("action" to "android_build_status","jobId" to java.util.UUID.randomUUID().toString())
        McpUiStudio.call(status,{fail()},{fail()}){it}
        status.addProperty("jobId","bad")
        rejected(status)
    }

    @Test fun buildRejectsAParentGradleProjectOutsideTheOperationRoot() {
        val layout=file()
        val project=File(temp.root,"工程")
        File(project,"settings.gradle.kts").writeText("rootProject.name=\"sample\"")
        val scope=File(project,"app")
        File(scope,"build.gradle.kts").writeText("plugins { id(\"com.android.application\") }")
        val build=request("android_build","path" to layout.absolutePath,"expectedSha256" to hash,"confirmBuild" to true)
        val error=assertThrows(IllegalArgumentException::class.java) {
            McpUiStudio.call(build,{fail()},{}) {
                McpNativeLayout.execute(scope,it){error("must not start a build")}
            }
        }
        assertTrue(error.message,error.message.orEmpty().contains("构建工程超出"))
    }
}
