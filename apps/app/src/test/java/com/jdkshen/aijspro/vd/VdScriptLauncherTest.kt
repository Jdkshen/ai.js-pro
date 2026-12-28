package com.jdkshen.aijspro.vd

import com.jdkshen.runtime.contract.RunRequest
import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.execution.ScriptUiDisplay
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VdScriptLauncherTest {
    @Test fun virtualMetricsAndChildExecutionsAreLocalToTheRequest() {
        val metrics = com.stardust.util.ScreenMetrics(1440, 3182)
        metrics.setTargetSize(720, 1591)
        assertEquals(360, metrics.scaleX(720))
        assertEquals(1002, metrics.scaleY(2004))
        assertEquals(720, metrics.rescaleX(360))
        assertEquals(2004, metrics.rescaleY(1002))
        val untouched = ExecutionConfig()
        val parent = ScriptUiDisplay(47, java.util.UUID.randomUUID().toString())
        val first = untouched.forChildDisplay(parent).uiDisplay!!
        val second = untouched.forChildDisplay(parent).uiDisplay!!
        assertNull(untouched.uiDisplay)
        assertEquals(47, first.id)
        val a = JSONObject().also { ScriptUiDisplay.write(it, first) }
        val b = JSONObject().also { ScriptUiDisplay.write(it, second) }
        assertNotEquals(a.toString(), b.toString())
    }

    @get:Rule val files = TemporaryFolder()

    @Test fun acceptsPlainScriptsWithoutMistakingCommentsForUiOrAllowingMainDisplay() {
        val entry = files.newFile("main.js")
        entry.writeText("""// "ui";
            log('ui');""")
        val job = VdScriptLauncher.prepare(entry.path, 7)
        assertFalse(job.isUi)
        assertEquals(7, job.config.uiDisplay?.id)
        entry.writeText(""""ui";""")
        assertThrows(IllegalArgumentException::class.java) { VdScriptLauncher.prepare(entry.path, 0) }
        assertThrows(IllegalArgumentException::class.java) { VdScriptLauncher.prepare("main.js", 7) }
    }

    @Test fun routesAllThreeSampleEnginesWithoutChangingTheScriptOrItsArguments() {
        val root = files.newFolder("sample")
        val packet = JSONObject()
        for ((index, name) in listOf("rhino", "quickjs", "nodejs").withIndex()) {
            val file = File(root, "$name.js")
            val sample = "\"ui $name\";\n// Sample UI"
            file.writeText(sample)
            val job = VdScriptLauncher.prepare(file.path, 17 + index)
            file.writeText("throw Error('edited on disk')")
            assertTrue(job.isUi)
            assertEquals(sample, job.source.scriptReader!!.use { it.readText() })
            assertEquals(name, job.request.requestedEngine)
            assertEquals(RunRequest.Origin.FILE, job.request.origin)
            assertTrue(job.config.arguments.isEmpty())
            assertEquals(job.request.runId, job.config.claimRun(null, null).runId)
            ScriptUiDisplay.write(packet, job.config.uiDisplay)
            val roundTrip = ScriptUiDisplay.read(packet)
            val copy = JSONObject()
            ScriptUiDisplay.write(copy, roundTrip)
            assertEquals(job.request.runId, copy.getJSONObject("_aijsUiDisplay").getString("runId"))
            assertEquals(index + 17, copy.getJSONObject("_aijsUiDisplay").getInt("displayId"))
        }
        ScriptUiDisplay.write(packet, ExecutionConfig().uiDisplay)
        assertNull(ScriptUiDisplay.read(packet))
    }

    @Test fun backgroundScriptsKeepEngineAndSingleExecutionTargetAcrossTransport() {
        val root = files.newFolder("plain")
        for ((index, name) in listOf("rhino", "quickjs", "nodejs").withIndex()) {
            val sample = "\"" + name + "\";\nlog('ordinary')"
            val file = File(root, name + ".js").apply { writeText(sample) }
            val job = VdScriptLauncher.prepare(file.path, 121 + index, RunRequest.Origin.MCP)
            assertFalse(job.isUi)
            assertEquals(name, job.request.requestedEngine)
            assertEquals(RunRequest.Origin.MCP, job.request.origin)
            assertEquals(sample, job.source.scriptReader!!.use { it.readText() })
            val data = JSONObject()
            ScriptUiDisplay.write(data, job.config.uiDisplay)
            assertEquals(121 + index, ScriptUiDisplay.read(data)!!.id)
            assertTrue(job.config.arguments.isEmpty())
        }
    }

    @Test fun followsProjectMainAndRejectsEscapedEntry() {
        val project = files.newFolder("项目")
        val script = File(project, "src/start.mjs")
        script.parentFile!!.mkdirs()
        script.writeText(""""ui";""")
        val config = File(project, "project.json")
        config.writeText("""{"main":"src/start.mjs","engine":"quickjs"}""")
        val job = VdScriptLauncher.prepare(project.path, 5)
        assertEquals(script.canonicalPath, job.request.entry)
        assertEquals(RunRequest.Origin.PROJECT, job.request.origin)
        assertEquals("quickjs", job.request.requestedEngine)
        assertEquals(project.canonicalPath, job.config.workingDirectory)
        files.newFile("external.js").writeText(""""ui";""")
        config.writeText("""{"main":"../external.js"}""")
        assertTrue(runCatching { VdScriptLauncher.prepare(project.path, 5) }.isFailure)
    }
}
