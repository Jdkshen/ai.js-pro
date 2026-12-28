package com.jdkshen.aijspro.vd

import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.execution.ScriptUiDisplay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** SEC-03: VdScriptProvider is bound to the live host run that owns its display, not just the UID. */
class VdScriptRunBindingTest {
    @get:Rule val files = TemporaryFolder()

    private fun row(runId: String, display: Int = 41, token: String = "script:actor-$runId",
                    kind: String = "script", state: String = "running") = JSONObject()
        .put("runId", runId).put("displayId", display).put("token", token).put("kind", kind)
        .put("path", "/scripts/demo/main.js").put("name", "main").put("engine", "Rhino")
        .put("startedAt", 1L).put("state", state)

    private fun rows(vararg rows: JSONObject) = JSONArray().also { a -> rows.forEach { a.put(it) } }

    private fun denial(display: Int, runId: String?, source: JSONArray): String? =
        VdScriptTasks.denial(display, runId) { source }

    @Test fun onlyTheExactLiveRunForThisDisplayIsAuthorized() {
        val run = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val source = rows(row(run), row(other, display = 42), row("main-process", token = "101"))
        assertNull(denial(41, run, source))
        assertEquals("VD_SCRIPT_RUN_DENIED", denial(41, other, source)!!.substringBefore("："))
        assertNotNull(denial(42, run, source))
        assertNotNull(denial(41, "main-process", source))
        for (bad in listOf(null, "", "   ", run + "x", "a".repeat(129), "not-a-run")) {
            assertNotNull("should reject $bad", denial(41, bad, source))
        }
        assertNotNull(denial(0, run, source))
    }

    @Test fun directLookupIsAuthoritativeAndRecheckedWhenAFrameFinishes() {
        val run = UUID.randomUUID().toString()
        var live = true
        var checks = 0
        val lookup: (Int, String) -> Boolean? = { screen, id ->
            checks++
            live && screen == 41 && id == run
        }
        val stale = { error("must never use notification rows after a direct answer") }
        assertNull(VdScriptTasks.denial(41, " $run ", lookup, stale))
        assertNotNull(VdScriptTasks.denial(42, run, lookup, stale))
        assertNotNull(VdScriptTasks.denial(41, "other", lookup, stale))
        live = false
        assertNotNull(VdScriptTasks.denial(41, run, lookup, stale))
        assertNotNull(VdScriptTasks.denial(0, run, lookup, stale))
        assertNotNull(VdScriptTasks.denial(41, null, lookup, stale))
        assertNotNull(VdScriptTasks.denial(41, "x".repeat(129), lookup, stale))
        assertEquals(4, checks)
    }

    @Test fun olderHostsStillValidateTheExactLiveRow() {
        val run = UUID.randomUUID().toString()
        val noLookup: (Int, String) -> Boolean? = { _, _ -> null }
        assertNull(VdScriptTasks.denial(41, run, noLookup) { rows(row(run)) })
        assertNotNull(VdScriptTasks.denial(41, run, noLookup) { rows(row(run, display = 42)) })
        assertNotNull(VdScriptTasks.denial(41, run, noLookup) { rows() })
    }

    @Test fun missingRunStaysDistinctFromMismatchAndFinishedRunsAreNotEvidence() {
        val run = UUID.randomUUID().toString()
        assertEquals("VD_SCRIPT_RUN_REQUIRED", denial(41, null, rows())!!.substringBefore("："))
        assertEquals("VD_SCRIPT_RUN_REQUIRED", denial(41, "  ", rows())!!.substringBefore("："))
        // A stopping run is still the same live task until its terminal receipt removes it.
        assertNull(VdScriptTasks.denial(41, run) { rows(row(run, state = "stopping")) })
        assertNotNull(VdScriptTasks.denial(41, run) { rows(row(run, kind = "timed")) })
        assertNotNull(VdScriptTasks.denial(41, run) { rows(row(run).put("token", "timed:" + run)) })
        assertNotNull(VdScriptTasks.denial(41, run) { rows() })
        assertNotNull(VdScriptTasks.denial(41, run) { rows(row(run).apply { remove("displayId") }) })
    }

    @Test fun childExecutionKeepsOwningRunButGetsItsOwnAttachIdentity() {
        val root = ScriptUiDisplay(41, UUID.randomUUID().toString())
        assertEquals(root.runId, root.authRunId)
        val child = root.forChild()
        assertEquals(41, child.id)
        assertEquals(root.authRunId, child.authRunId)
        assertNotEquals(root.runId, child.runId)
        val config = ExecutionConfig().forChildDisplay(root).uiDisplay!!
        assertEquals(41, config.id)
        assertEquals(root.authRunId, config.authRunId)
        assertNotEquals(root.runId, config.runId)
        assertEquals(2, setOf(child.runId, config.runId).size)
    }

    @Test fun ownerRunSurvivesTransportAndLegacyEnvelopesFallBackToRunId() {
        val root = ScriptUiDisplay(41, UUID.randomUUID().toString())
        val child = root.forChild()
        val packet = JSONObject().also { ScriptUiDisplay.write(it, child) }
        val roundTrip = ScriptUiDisplay.read(packet)!!
        assertEquals(child.runId, roundTrip.runId)
        assertEquals(root.authRunId, roundTrip.authRunId)
        val legacy = JSONObject().put("_aijsUiDisplay",
            JSONObject().put("displayId", 41).put("runId", root.runId))
        assertEquals(root.runId, ScriptUiDisplay.read(legacy)!!.authRunId)
        assertThrows(IllegalArgumentException::class.java) {
            ScriptUiDisplay(41, UUID.randomUUID().toString(), "not-a-run-id")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScriptUiDisplay(41, "not-a-run-id", UUID.randomUUID().toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScriptUiDisplay(41, UUID.randomUUID().toString(), null)
        }
    }

    @Test fun launcherBindsPreparedDisplayToItsHostRun() {
        val entry = files.newFile("main.js").apply { writeText("log('ok')") }
        val job = VdScriptLauncher.prepare(entry.path, 41)
        val display = job.config.uiDisplay!!
        assertEquals(41, display.id)
        assertEquals(job.request.runId, display.runId)
        assertEquals(job.request.runId, display.authRunId)
    }

    private fun source(relative: String): String {
        val direct = File(relative)
        val file = if (direct.isFile) direct else File("../../$relative")
        assertTrue("missing source: $relative (cwd=${File("").absolutePath})", file.isFile)
        return file.readText()
    }

    @Test fun providerRequiresTheRunOnEveryCallAndOnFrameOpens() {
        val provider = source("apps/app/src/main/java/com/jdkshen/aijspro/vd/VdScriptProvider.kt")
        val call = provider.substringAfter("override fun call(").substringBefore("override fun openFile(")
        assertTrue(call.contains("requireRun(id, a.getString(\"runId\"))"))
        assertTrue("run check must precede dispatch",
            call.indexOf("requireRun(id, a.getString(\"runId\"))") < call.indexOf("val result = when (method)"))
        val streamRead = call.indexOf("VdStreamReads.read(id, a)")
        assertTrue("continuous reads must validate the run before and after acquisition",
            streamRead > call.indexOf("requireRun(id, a.getString(\"runId\"))") &&
                call.indexOf("requireRun(id, a.getString(\"runId\"))", streamRead) in
                (streamRead + 1) until call.indexOf("return result", streamRead))
        val open = provider.substringAfter("override fun openFile(").substringBefore("override fun query(")
        assertTrue(open.contains("requireRun(id, uri.getQueryParameter(\"runId\"))"))
        assertTrue("frame open must be checked before VdHost",
            open.indexOf("requireRun(id, uri.getQueryParameter(\"runId\"))") < open.indexOf("VdHost.scriptFrame(id)"))
    }

    @Test fun everyEngineCallSiteCarriesTheOwningRun() {
        val display = source("modules/engine/src/main/java/com/stardust/autojs/execution/ScriptUiDisplay.java")
        assertTrue(display.contains("args.putString(\"runId\", authRunId)"))
        assertTrue(display.contains(".appendQueryParameter(\"runId\", authRunId)"))
        assertTrue(source("modules/engine/src/main/java/com/stardust/autojs/execution/ExecutionConfig.kt")
            .contains("target.forChild()"))
        assertTrue(source("modules/engine/src/main/java/com/stardust/autojs/engine/node24/NodeEngineBridgeService.java")
            .contains("parent.forChild()"))
        assertTrue(source("modules/engine/src/main/java/com/stardust/autojs/runtime/ScriptRuntime.java")
            .contains("new RemoteUiSelector(scriptDisplay.getId(), scriptDisplay.getAuthRunId())"))
        val remote = source("modules/engine/src/main/java/com/stardust/autojs/runtime/api/remote/RemoteUiObject.java")
        assertTrue(remote.contains("ScriptUiDisplay.forDisplay(boundDisplayId(), mAuthRunId)"))
        assertFalse("clickCenter must not invent an unbound run", remote.contains("java.util.UUID.randomUUID().toString()).tap"))
    }

}
