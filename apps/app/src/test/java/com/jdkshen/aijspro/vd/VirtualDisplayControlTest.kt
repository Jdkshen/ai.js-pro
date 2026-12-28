package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayControlTest {
    private val calls = mutableListOf<String>()
    private var display = 42
    private var visible = false
    private var trusted: Boolean? = null
    private var isolated: Boolean? = null
    private var launch: JsonObject? = null
    private var component: String? = "com.android.settings/.Settings"
    private var statusError: String? = null

    private var runner: ((Int) -> JSONObject)? = null
    private var floating: ((JsonObject) -> JsonObject)? = null
    private fun run(args: String): JSONObject = VirtualDisplayControl.runControl(
        JSONObject(args), component, 10,
        call = { command ->
            val op = command.get("op").asString
            calls.add(op)
            when (op) {
                "vdstatus" -> Unit
                "vdstart" -> display = 43
                "vdmulti" -> launch = command
                "pip" -> visible = command.get("on").asBoolean
                "vdstop" -> display = -1
                else -> error(op)
            }
            JsonObject().apply {
                addProperty("ok", op != "vdstatus" || display > 0 && statusError == null)
                if (op == "vdstatus" || op == "vdstart") {
                    if (statusError == null) {
                        addProperty("displayId", display)
                        trusted?.let { addProperty("trustedDisplay", it) }
                        isolated?.let { addProperty("focusIsolated", it) }
                        addProperty("width", 720)
                        addProperty("height", 1591)
                        addProperty("dpi", 320)
                    } else addProperty("error", statusError)
                }
            }
        }, preview = { visible }, launchScript = runner, openFloating = floating,
    )

    @Test fun manualGameProfileForwardsOnlyAnExplicitRequestAndEchoesReportedRefresh() {
        fun start(params: String, sent: MutableList<JsonObject>): JSONObject =
            VirtualDisplayControl.runControl(JSONObject(params), null, 0, call = { command ->
                val active = command.get("op").asString == "vdstart"
                if (active) sent.add(command)
                JsonObject().apply {
                    addProperty("ok", active)
                    addProperty("displayId", if (active) 37 else -1)
                    if (active) {
                        addProperty("requestedRefreshRate", command.get("refreshRate")?.asInt ?: 0)
                        addProperty("refreshRate", 29.98)
                    }
                }
            }, preview = { false })
        val sent = mutableListOf<JsonObject>()
        val reply = start("{op:start,slot:2,w:1280,h:720,dpi:320,refreshRate:30}", sent)
        assertTrue(reply.getBoolean("ok"))
        assertEquals(30, reply.getInt("requestedRefreshRate"))
        assertEquals(29.98, reply.getDouble("refreshRate"), 0.001)
        assertEquals(1280, sent.single()["w"].asInt)
        assertEquals(720, sent.single()["h"].asInt)
        assertEquals(2, sent.single()["slot"].asInt)
        assertTrue(start("{op:start,refreshRate:30}", sent).getBoolean("ok"))
        assertFalse(sent.last().has("w"))
        assertEquals(30, sent.last()["refreshRate"].asInt)
        assertTrue(start("{op:start}", sent).getBoolean("ok"))
        assertFalse(sent.last().has("refreshRate"))
        assertFalse(start("{op:start,refreshRate:120}", sent).getBoolean("ok"))
        assertEquals(3, sent.size)
    }

    @Test fun trustRequiresAnActiveDisplayAndExplicitConfirmation() {
        assertFalse(run("{op:status}").getBoolean("trustedDisplay"))
        trusted = false
        assertFalse(run("{op:status}").getBoolean("trustedDisplay"))
        trusted = true
        display = -1
        assertFalse(run("{op:status}").getBoolean("trustedDisplay"))
        assertTrue(run("{op:start}").getBoolean("trustedDisplay"))
        assertTrue(run("{op:preview,displayId:43,on:true}").getBoolean("trustedDisplay"))
        assertFalse(run("{op:stop,displayId:43}").getBoolean("trustedDisplay"))
    }

    @Test fun focusPolicyIsNotInferredFromTrustAndClearsOnStop() {
        trusted = true
        assertFalse(run("{op:status}").getBoolean("focusIsolated"))
        isolated = true
        assertTrue(run("{op:status}").getBoolean("focusIsolated"))
        assertFalse(run("{op:stop,displayId:42}").getBoolean("focusIsolated"))
    }

    @Test fun stoppedIsNormalButBinderFailureIsNot() {
        display = -1
        val idle = run("{op:status}")
        assertTrue(idle.getBoolean("ok"))
        assertFalse(idle.getBoolean("active"))
        assertEquals(-1, idle.getInt("width"))
        statusError = "VD_BIND_FAILED"
        val failed = run("{op:start}")
        assertFalse(failed.getBoolean("ok"))
        assertEquals(statusError, failed.getString("error"))
        assertEquals(listOf("vdstatus", "vdstatus"), calls)
    }

    @Test fun launchUsesOnlyResolvedComponentAndCurrentUser() {
        val result = run("{op:launch,displayId:42,user:999,component:fake,display:0,forceStop:true}")
        assertTrue(result.getBoolean("ok"))
        val sent = requireNotNull(launch)
        assertEquals(component, sent.get("component").asString)
        assertEquals(10, sent.get("user").asInt)
        assertEquals(42, sent.get("display").asInt)
        assertFalse(sent.has("forceStop"))
    }

    @Test fun multiScreenStartsMatchOnlyTheChosenSlot() {
        val sent = mutableListOf<JsonObject>()
        fun start(args: String) = VirtualDisplayControl.runControl(JSONObject(args), null, 0, { request ->
            sent.add(request)
            JsonObject().apply {
                addProperty("ok", request["op"].asString == "vdstart")
                addProperty("displayId", if (get("ok").asBoolean) 58 else -1)
            }
        }, { false })
        assertTrue(start("{op:start,slot:3}").getBoolean("ok"))
        assertTrue(sent.all { it["slot"].asInt == 3 })
        assertFalse(sent.last().has("w"))
        assertTrue(start("{op:start,slot:2,w:640,h:1140,dpi:300}").getBoolean("ok"))
        for ((key, expected) in mapOf("slot" to 2, "w" to 640, "h" to 1140, "dpi" to 300))
            assertEquals(expected, sent.last()[key].asInt)
        sent.clear()
        for (a in listOf("{op:start,slot:0}", "{op:start,slot:4}", "{op:start,slot:1.5}",
            "{op:start,slot:2,w:100}", "{op:start,slot:1,w:8192,h:8192,dpi:300}"))
            assertFalse(start(a).getBoolean("ok"))
        assertTrue(sent.none { it["op"].asString == "vdstart" })
    }

    @Test fun noStaleOrUnverifiedMutations() {
        component = null
        for (bad in listOf("{op:stop,displayId:41}", "{op:stop}", "{op:stop,displayId:42.1}",
            "{op:launch,displayId:42}", "{op:preview,displayId:41,on:true}", "{op:preview,displayId:42}",
            "{op:vdstop,displayId:42}")) {
            assertFalse(bad, run(bad).getBoolean("ok"))
        }
        assertTrue(calls.all { it == "vdstatus" })
    }

    @Test fun pendingRuntimeLabelsAreDeduplicatedAndGrantsAreNeverShown() {
        val names = arrayOf("android.permission.CAMERA", "android.permission.INTERNET",
            "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS",
            "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE")
        val lookedUp = mutableListOf<String>()
        val result = VirtualDisplayControl.pendingLabels(names, intArrayOf(2, 0, 0, 0, 0, 0), 35, 33) {
            lookedUp.add(it)
            if (it.endsWith("CONTACTS")) "通讯录" else ""
        }
        assertEquals(listOf("通讯录"), result)
        assertEquals(names.slice(1..3), lookedUp)
    }

    @Test fun storagePermissionIsFilteredForModernTargetsOnly() {
        val names = arrayOf("android.permission.READ_EXTERNAL_STORAGE")
        fun result(sdk: Int, target: Int) =
            VirtualDisplayControl.pendingLabels(names, intArrayOf(0), sdk, target) { "存储" }
        assertEquals(listOf("存储"), result(32, 33))
        assertEquals(listOf("存储"), result(35, 32))
        assertTrue(result(33, 33).isEmpty())
        assertTrue(result(35, 22).isEmpty())
    }

    @Test fun closingPreviewKeepsTheScreenUntilExplicitStop() {
        display = -1
        val started = run("{op:start}")
        assertTrue(started.getBoolean("active"))
        assertEquals(43, started.getInt("displayId"))
        assertTrue(run("{op:preview,displayId:43,on:true}").getBoolean("previewActive"))
        val closed = run("{op:preview,displayId:43,on:false}")
        assertFalse(closed.getBoolean("previewActive"))
        assertTrue(closed.getBoolean("active"))
        assertTrue(calls.none { it == "vdstop" })
        val stopped = run("{op:stop,displayId:43}")
        assertTrue(stopped.getBoolean("ok"))
        assertFalse(stopped.getBoolean("active"))
    }

    @Test fun scriptLaunchFailsClosedForMissingPathWrongScreenAndReplacedScreen() {
        var received = 0
        runner = { id ->
            received++
            assertEquals(42, id)
            display = 57
            JSONObject("{ok:true,displayId:42,status:ATTACHED}")
        }
        assertFalse(run("{op:script,path:'test.js'}").getBoolean("ok"))
        assertFalse(run("{op:script,displayId:0,path:'test.js'}").getBoolean("ok"))
        assertFalse(run("{op:script,displayId:43,path:'test.js'}").getBoolean("ok"))
        assertFalse(run("{op:script,displayId:42}").getBoolean("ok"))
        assertEquals(0, received)
        val outcome = run("{op:script,displayId:42,path:'test.js'}")
        assertFalse(outcome.getBoolean("ok"))
        assertEquals(57, outcome.getInt("displayId"))
        assertEquals(1, received)
        assertTrue(calls.all { it == "vdstatus" })
    }

    @Test fun scriptReturnsExecutionOnlyAfterMatchingDisplayAcknowledgement() {
        val request = "{op:script,displayId:42,path:'/scripts/project'}"
        runner = { JSONObject("{ok:false,error:'not ui'}") }
        assertEquals("not ui", run(request).getString("error"))
        runner = { JSONObject("{ok:true,displayId:0,status:ATTACHED}") }
        assertFalse(run(request).getBoolean("ok"))
        runner = { JSONObject("{ok:true,displayId:42,executionId:5,status:ATTACHED,engine:quickjs}") }
        val outcome = run(request)
        assertTrue(outcome.getBoolean("ok"))
        assertEquals("ATTACHED", outcome.getString("status"))
        assertEquals(5, outcome.getInt("executionId"))
        assertEquals("quickjs", outcome.getString("engine"))
    }

    @Test fun backgroundScriptsDoNotRequireOrClaimAnAttachedWindow() {
        val request = "{op:script,displayId:42,path:'/scripts/worker.js'}"
        for (status in listOf("STARTED", "COMPLETED")) {
            runner = { JSONObject("{ok:true,displayId:42,ui:false,executionId:8}").put("status", status) }
            val result = run(request)
            assertTrue(result.getBoolean("ok"))
            assertEquals(status, result.getString("status"))
            assertFalse(result.getBoolean("ui"))
            assertFalse(result.getBoolean("previewActive"))
        }
        for (invalid in listOf("ui:true,status:STARTED", "ui:false,status:ATTACHED", "status:SUBMITTED")) {
            runner = { JSONObject("{ok:true,displayId:42," + invalid + "}") }
            assertFalse(run(request).getBoolean("ok"))
        }
        assertTrue(calls.all { it == "vdstatus" })
    }

    @Test fun directTouchPreviewUsesLiveScreenNeverStartsPipOrRebuildsDisplay() {
        var opens = 0
        floating = { screen ->
            opens++
            assertEquals(42, screen.get("displayId").asInt)
            assertEquals(720, screen.get("width").asInt)
            visible = true
            JsonObject().apply { addProperty("ok", true) }
        }
        assertFalse(run("{op:preview,displayId:43,on:true}").getBoolean("ok"))
        assertTrue(run("{op:preview,displayId:42,on:true}").getBoolean("ok"))
        assertTrue(calls.all { it == "vdstatus" })
        assertTrue(run("{op:preview,displayId:42,on:false}").getBoolean("ok"))
        assertTrue(run("{op:preview,displayId:42,on:true,enterPip:false}").getBoolean("ok"))
        assertEquals(1, opens)
        assertEquals(2, calls.count { it == "pip" })
    }
}
