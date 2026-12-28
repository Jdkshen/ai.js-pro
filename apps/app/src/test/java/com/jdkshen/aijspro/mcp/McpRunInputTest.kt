package com.jdkshen.aijspro.mcp

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class McpRunInputTest {
    private fun parse(json: String) = McpRunInput(JsonParser().parse(json).asJsonObject)

    @Test fun acceptsLegacyFilesAndProSourceWithConfig() {
        assertEquals("main.js", parse("""{"path":"main.js"}""").path)
        assertEquals("main.js", parse("""{"file":"main.js"}""").path)
        val input = parse("""{"source":"", "engine":"quickjs", "wait":true,
            "config":{"engine":"rhino","path":"nested","delay":10,"interval":20,"loopTimes":2,"arguments":{"n":1,"nil":null}}}""")
        assertEquals("", input.source)
        assertEquals("quickjs", input.engine)
        assertTrue(input.wait)
        assertEquals("nested", input.workingDirectory)
        assertEquals(10, input.delay); assertEquals(20, input.interval); assertEquals(2, input.loopTimes)
    }
    @Test fun testModeIsExplicitAndOnlyAcceptsInlineSourceWithServerOwnedCwd() {
        assertFalse(parse("""{"source":"1","workingDirectory":"work"}""").testMode)
        assertFalse(parse("""{"path":"main.js","testMode":false}""").testMode)
        listOf("rhino", "quickjs", "nodejs").forEach { engine ->
            for (key in listOf("source", "code")) {
                val input = parse("""{"$key":"1","name":"probe.js","engine":"$engine","testMode":true}""")
                assertTrue(input.testMode)
                assertNull(input.path)
                assertNull(input.workingDirectory)
                assertEquals("1", input.source)
            }
        }
        listOf("""{"path":"keep.js"}""", """{"file":"keep.js"}""",
            """{"source":"1","workingDirectory":"work"}""", """{"source":"1","config":{"workingDirectory":"work"}}""",
            """{"code":"1","config":{"path":"work"}}""", """{"code":"1","config":{"path":[]}}""",
            """{"source":"1","code":"2"}""").forEach { json ->
            val args = JsonParser().parse(json).asJsonObject.apply { addProperty("testMode", true) }
            assertTrue(json, runCatching { McpRunInput(args) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun testModeRejectsNonBooleanFlagsAndEmptyOrDotEntryNames() {
        listOf("1", "null", "\"true\"", "[]", "{}").forEach { flag ->
            val request = """{"source":"1","testMode":$flag}"""
            assertTrue(flag, runCatching { parse(request) }.exceptionOrNull() is IllegalArgumentException)
        }
        listOf("", ".", "..", "...", ".js", "..js", "...js", "../probe.js").forEach { name ->
            val request = """{"source":"1","name":"$name","testMode":true}"""
            assertTrue(name, runCatching { parse(request) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun runTestDefaultsToWaitAndCleanupWithoutMutatingRunScriptArguments() {
        for (key in listOf("source", "code")) {
            val args = JsonParser().parse("""{"$key":"1","config":{"arguments":{"path":"fixture"}}}""").asJsonObject
            val test = McpRunInput(McpRunInput.testArguments(args))
            assertEquals("1", test.source)
            assertTrue(test.testMode)
            assertTrue(test.wait)
            assertEquals("fixture", test.config.getAsJsonObject("arguments").get("path").asString)
            assertFalse(args.has("testMode"))
            assertFalse(args.has("wait"))
            assertFalse(McpRunInput(args).wait)
            assertFalse(McpRunInput(args).testMode)
        }
        val async = JsonParser().parse("""{"source":"1","wait":false,"testMode":true}""").asJsonObject
        assertFalse(McpRunInput(McpRunInput.testArguments(async)).wait)
    }

    @Test fun runTestRejectsAmbiguousInputsAndCannotDisableCleanupOrSetDirectories() {
        listOf("""{}""", """{"source":"1","code":"2"}""", """{"code":null}""",
            """{"path":"existing.js"}""", """{"source":"1","file":"existing.js"}""",
            """{"code":"1","path":"existing.js"}""", """{"source":"1","workingDirectory":"work"}""",
            """{"code":"1","config":{"path":"work"}}""", """{"code":"1","config":{"path":[]}}""",
            """{"source":"1","config":{"workingDirectory":"work"}}""", """{"source":"1","wait":"false"}""",
            """{"code":"1","testMode":false}""", """{"source":"1","testMode":"true"}""",
            """{"source":"1","testMode":1}""", """{"source":"1","testMode":null}""").forEach { json ->
            val args = JsonParser().parse(json).asJsonObject
            assertTrue(json, runCatching { McpRunInput.testArguments(args) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun sourceIsRequiredAndAmbiguousInputsAreRejected() {
        listOf("{}", """{"source":"1","path":"main.js"}""", """{"file":"main.js","path":"main.js"}""").forEach {
            assertTrue(runCatching { parse(it) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
    @Test fun rejectsDisplayTargetRatherThanRunningOnDefaultDisplay() {
        listOf("""{"path":"a.js","displayId":4}""", """{"source":"1","display":4}""", """{"path":"a.js","slot":2}""").forEach {
            val error = runCatching { parse(it) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("vdscript"))
        }
        val input = parse("""{"source":"1","config":{"arguments":{"displayId":4}}}""")
        assertEquals(4, input.config.getAsJsonObject("arguments").get("displayId").asInt)
    }
    @Test fun rejectsWrongTypesAndFractionalOrOutOfRangeConfig() {
        listOf("""{"source":true}""", """{"source":"","wait":"true"}""",
            """{"source":"","engine":"unsupported"}""", """{"source":"","config":{"loopTimes":1.5}}""",
            """{"source":"","config":{"delay":-1}}""", """{"source":"","config":{"path":[1]}}""",
            """{"source":"","config":{"unknown":1}}""").forEach {
            assertTrue(it, runCatching { parse(it) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
    @Test fun preservesJsonArgumentValues() {
        val json = JsonParser().parse("""{"a":[true,null,{"text":"测试"}],"n":42}""")
        val values = McpRunInput.argumentValue(json) as Map<*, *>
        val array = values["a"] as List<*>
        assertEquals(true, array[0]); assertNull(array[1])
        assertEquals("测试", (array[2] as Map<*, *>) ["text"])
        assertEquals(42, (values["n"] as Number).toInt())
        assertTrue(values["n"] is Double)
    }
    @Test fun supportsNodeAliasesAndConfigEngineOverride() {
        listOf("node", "node24", "nodejs", "NODEJS").forEach {
            assertEquals("nodejs", parse("""{"source":"", "engine":"$it"}""").engine)
        }
        assertEquals("nodejs", parse("""{"source":"", "config":{"engine":"node24"}}""").engine)
        assertEquals("rhino", parse("""{"source":"", "engine":"rhino", "config":{"engine":"nodejs"}}""").engine)
    }
    @Test fun rejectsArgumentsOutsideFiniteJsNumberRange() {
        val json = JsonParser().parse("""{"nested":[1e500]}""")
        assertTrue(runCatching { McpRunInput.argumentValue(json) }.exceptionOrNull() is IllegalArgumentException)
    }
    @Test fun mcpWaitTimeoutIsBoundedAndSeparateFromNodeScriptLifetime() {
        assertEquals(60, parse("""{"source":""}""").timeoutSeconds)
        assertEquals(600, parse("""{"source":"","timeoutSeconds":600}""").timeoutSeconds)
        listOf(0, 601, 3600).forEach { value ->
            val error = runCatching { parse("""{"source":"","timeoutSeconds":$value}""") }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            val message = error?.message.orEmpty()
            assertTrue(message, message.contains("MCP 等待上限"))
            assertTrue(message, message.contains("1 小时"))
        }
    }

    @Test fun supportsSearchPathArrayAndRejectsOversizedSource() {
        assertEquals(listOf("lib", "nested"), parse("""{"source":"","config":{"path":["lib","nested"]}}""").searchPaths())
        val json = com.google.gson.JsonObject().apply { addProperty("source", "x".repeat(256 * 1024 + 1)) }
        assertTrue(runCatching { McpRunInput(json) }.exceptionOrNull() is IllegalArgumentException)
    }
}
