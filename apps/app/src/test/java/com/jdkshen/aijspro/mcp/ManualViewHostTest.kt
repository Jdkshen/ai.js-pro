package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManualViewHostTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun resolvesScriptAndDeclaredNestedEntryOnly() {
        val project = files.newFolder("project")
        val file = File(project, "src/start.mjs")
        file.parentFile!!.mkdirs()
        file.writeText("\"ui nodejs\";")
        File(project, "main.js").writeText("throw Error()")
        val config = File(project, "project.json")
        config.writeText("""{"main":"./src/start.mjs"}""")
        assertEquals(file.canonicalFile, ManualViewHost.resolve(project))
        assertEquals(file.canonicalFile, ManualViewHost.resolve(file))
        config.writeText("""{"main":"missing.js"}""")
        assertTrue(runCatching { ManualViewHost.resolve(project) }.isFailure)
        val other = files.newFile("external.js")
        config.writeText("""{"main":"../external.js"}""")
        assertTrue(runCatching { ManualViewHost.resolve(project) }.isFailure)
        assertEquals(other.canonicalFile, ManualViewHost.resolve(other))
        assertTrue(runCatching { ManualViewHost.resolve(files.newFile("page.xml")) }.isFailure)
    }

    private fun ready() = ToolkitIo.json("ok" to true, "data" to ToolkitIo.json(
        "sessionId" to "live", "generation" to "g7", "active" to true, "created" to false))

    @Test fun reuseAndPinGenerationWithoutOpeningAnotherSession() {
        val actions = mutableListOf<String>()
        val id = ManualViewHost.attach {
            val request = McpViewHostProtocol.parse(it)
            actions.add(request.action)
            if (actions.size == 1) ready() else {
                assertEquals("live", request.sessionId)
                assertEquals("g7", request.body.get("generation").asString)
                ToolkitIo.json("ok" to true, "data" to ToolkitIo.json("hosted" to true, "targetId" to "live-1"))
            }
        }
        assertEquals(listOf("start", "launch"), actions)
        assertEquals("live-1", id)
    }

    @Test fun staleOrUncertainStartNeverLaunches() {
        for (reply in listOf(ready().apply { getAsJsonObject("data").remove("generation") },
            ready().apply { addProperty("unknownOutcome", true) },
            ready().apply { getAsJsonObject("data").addProperty("active", false) },
            ToolkitIo.json("ok" to false, "error" to ToolkitIo.json("code" to "SERVICE_CLOSING")))) {
            var count = 0
            assertThrows(IllegalStateException::class.java) {
                ManualViewHost.attach { count++; reply }
            }
            assertEquals(1, count)
        }
    }

    @Test fun noDoubleDispatchOrOrdinaryFallbackWhenAttachFails() {
        for (reply in listOf(ToolkitIo.json("ok" to false),
            ToolkitIo.json("ok" to true, "data" to ToolkitIo.json("hosted" to false)),
            ToolkitIo.json("ok" to true, "data" to ToolkitIo.json("hosted" to true, "targetId" to "z",
                "unknownOutcome" to true)))) {
            val actions = mutableListOf<String>()
            assertThrows(IllegalStateException::class.java) {
                ManualViewHost.attach {
                    actions.add(it.get("action").asString)
                    if (actions.size == 1) ready() else reply
                }
            }
            assertEquals(listOf("start", "launch"), actions)
        }
    }
}
