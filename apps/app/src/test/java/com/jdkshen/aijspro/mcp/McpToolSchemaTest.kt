package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolSchemaTest {
    @Test fun privilegeControlDoesNotExposePairingSecrets() {
        val schema = McpToolSchema.privilegeControlSchema()
        val fields = schema.getAsJsonObject("properties")
        assertFalse(fields.has("code"))
        assertFalse(fields.getAsJsonObject("action").getAsJsonArray("enum").any { it.asString == "pair" })
        assertEquals(65535, fields.getAsJsonObject("port").get("maximum").asInt)
        assertFalse(schema.get("additionalProperties").asBoolean)
    }
    @Test fun documentationSchemasPublishRequiredIdFiltersAndBoundedNativeIntegers() {
        val search = McpToolSchema.searchApiDocsSchema()
        assertFalse(search.has("required"))
        val fields = search.getAsJsonObject("properties")
        assertEquals("integer", fields.getAsJsonObject("limit").get("type").asString)
        assertEquals(20, fields.getAsJsonObject("limit").get("maximum").asInt)
        assertTrue(fields.getAsJsonObject("engine").getAsJsonArray("enum").map { it.asString }.contains("nodejs"))
        val read = McpToolSchema.readApiDocSchema()
        assertEquals(listOf("id"), read.getAsJsonArray("required").map { it.asString })
        assertEquals(32000, read.getAsJsonObject("properties").getAsJsonObject("maxChars").get("maximum").asInt)
        assertFalse(read.get("additionalProperties").asBoolean)
    }
    @Test fun terminalEnvironmentAndPollingHaveNativeJsonTypes() {
        val schema = McpToolSchema.terminalSchema()
        val env = schema.getAsJsonObject("properties").getAsJsonObject("env")
        assertEquals("object", env.get("type").asString)
        assertEquals("string", env.getAsJsonObject("additionalProperties").get("type").asString)
        val poll = McpToolSchema.objectSchema("waitMillis", "eof").getAsJsonObject("properties")
        assertEquals("integer", poll.getAsJsonObject("waitMillis").get("type").asString)
        assertEquals("boolean", poll.getAsJsonObject("eof").get("type").asString)
    }

    @Test fun terminalBackendIsStrictAndShellRishKeepsTheSameAsyncJobSchema() {
        val terminal = McpToolSchema.terminalSchema()
        val terminalFields = terminal.getAsJsonObject("properties")
        val backend = terminalFields.getAsJsonObject("backend")
        assertEquals("string", backend.get("type").asString)
        assertEquals("app", backend.get("default").asString)
        assertEquals(listOf("app", "shizuku", "adb"), backend.getAsJsonArray("enum").map { it.asString })
        assertEquals(300, terminalFields.getAsJsonObject("timeoutSeconds").get("default").asInt)
        assertEquals(3600, terminalFields.getAsJsonObject("timeoutSeconds").get("maximum").asInt)
        assertEquals(listOf("command"), terminal.getAsJsonArray("required").map { it.asString })
        assertFalse(terminal.get("additionalProperties").asBoolean)

        val rish = McpToolSchema.shellRishSchema()
        val rishFields = rish.getAsJsonObject("properties")
        assertFalse(rishFields.has("backend"))
        assertEquals("object", rishFields.getAsJsonObject("env").get("type").asString)
        assertEquals(300, rishFields.getAsJsonObject("timeoutSeconds").get("default").asInt)
        assertEquals(3600, rishFields.getAsJsonObject("timeoutSeconds").get("maximum").asInt)
        assertEquals(listOf("command"), rish.getAsJsonArray("required").map { it.asString })
        assertFalse(rish.get("additionalProperties").asBoolean)
    }

    @Test fun runScriptAdvertisesOptInTestCleanupForSourceOrCodeOnly() {
        val schema = McpToolSchema.runSchema()
        val properties = schema.getAsJsonObject("properties")
        val mode = properties.getAsJsonObject("testMode")
        assertEquals("boolean", mode.get("type").asString)
        assertFalse(mode.get("default").asBoolean)
        assertTrue(mode.get("description").asString.contains("testCleanup.state"))
        assertEquals("string", properties.getAsJsonObject("code").get("type").asString)
        assertEquals(setOf("path", "file", "source", "code"),
            schema.getAsJsonArray("oneOf").map { it.asJsonObject.getAsJsonArray("required").single().asString }.toSet())
        val condition = schema.getAsJsonObject("if")
        assertEquals("testMode", condition.getAsJsonArray("required").single().asString)
        assertTrue(condition.getAsJsonObject("properties").getAsJsonObject("testMode").get("const").asBoolean)
        val restricted = schema.getAsJsonObject("then").getAsJsonObject("properties")
        listOf("path", "file", "workingDirectory").forEach { assertFalse(restricted.get(it).asBoolean) }
        val config = restricted.getAsJsonObject("config").getAsJsonObject("properties")
        listOf("path", "workingDirectory").forEach { assertFalse(config.get(it).asBoolean) }
    }

    @Test fun runTestOnlyOffersInlineSourceWithAutomaticCleanupAndWait() {
        val schema = McpToolSchema.testRunSchema()
        assertFalse(schema.has("if"))
        assertFalse(schema.has("then"))
        assertEquals(setOf("source", "code"), schema.getAsJsonArray("oneOf")
            .map { it.asJsonObject.getAsJsonArray("required").single().asString }.toSet())
        val fields = schema.getAsJsonObject("properties")
        val config = fields.getAsJsonObject("config").getAsJsonObject("properties")
        listOf("path", "file", "workingDirectory").forEach {
            assertFalse(fields.has(it))
            assertFalse(config.has(it))
        }
        assertTrue(config.has("arguments"))
        assertTrue(fields.getAsJsonObject("testMode").get("const").asBoolean)
        assertTrue(fields.getAsJsonObject("testMode").get("default").asBoolean)
        assertTrue(fields.getAsJsonObject("wait").get("default").asBoolean)
        val regular = McpToolSchema.runSchema().getAsJsonObject("properties")
        listOf("source", "code").forEach {
            assertTrue(regular.getAsJsonObject(it).get("description").asString.contains("run_test"))
            assertTrue(regular.getAsJsonObject(it).get("description").asString.contains("testMode:true"))
        }
    }

    @Test fun runScriptPublishesMcpWaitBoundsSeparateFromNodeScriptLifetime() {
        val properties = McpToolSchema.runSchema().getAsJsonObject("properties")
        val timeout = properties.getAsJsonObject("timeoutSeconds")
        assertEquals(1, timeout.get("minimum").asInt)
        assertEquals(600, timeout.get("maximum").asInt)
        assertEquals(60, timeout.get("default").asInt)
        val description = timeout.get("description").asString
        assertTrue(description.contains("MCP 等待上限"))
        assertTrue(description.contains("1 小时"))
        assertTrue(description.contains("不是脚本生命周期"))
        // MCP 只运行 .js；path/file 的 schema 必须明说，避免 .mjs/.auto/.xml 静默进入错误路径。
        assertTrue(properties.getAsJsonObject("path").get("description").asString.contains(".js"))
        assertTrue(properties.getAsJsonObject("file").get("description").asString.contains(".js"))
    }

    @Test
    fun recursiveListingAndCleanupPublishTheTypesTheirHandlersAccept() {
        val properties = McpToolSchema.objectSchema(
            "recursive", "applied", "olderThanHours", "keepAppliedHours"
        ).getAsJsonObject("properties")

        assertEquals("boolean", properties.getAsJsonObject("recursive").get("type").asString)
        assertEquals("boolean", properties.getAsJsonObject("applied").get("type").asString)
        assertEquals("integer", properties.getAsJsonObject("olderThanHours").get("type").asString)
        assertEquals("integer", properties.getAsJsonObject("keepAppliedHours").get("type").asString)
    }

    @Test
    fun keepsExecutionAndFileParametersCompatible() {
        val schema = McpToolSchema.objectSchema("path", "engine", "wait", "timeoutSeconds",
            "offset", "maxBytes", "afterId", "limit", "create", required = arrayOf("path"))
        val properties = schema.getAsJsonObject("properties")

        listOf("path", "engine").forEach {
            assertEquals("string", properties.getAsJsonObject(it).get("type").asString)
        }
        listOf("wait", "create").forEach {
            assertEquals("boolean", properties.getAsJsonObject(it).get("type").asString)
        }
        listOf("timeoutSeconds", "offset", "maxBytes", "afterId", "limit").forEach {
            assertEquals("integer", properties.getAsJsonObject(it).get("type").asString)
        }
        assertEquals(listOf("path"), schema.getAsJsonArray("required").map { it.asString })
        assertFalse(schema.get("additionalProperties").asBoolean)
    }

    @Test
    fun parameterlessToolsPublishAnObjectSchema() {
        val schema = McpToolSchema.objectSchema()
        assertEquals("object", schema.get("type").asString)
        assertEquals(0, schema.getAsJsonObject("properties").size())
        assertFalse(schema.has("required"))
        assertTrue(schema.has("additionalProperties"))
    }
    @org.junit.Test fun uiSelectorsAdvertiseNestedTargetsAndBoundsShapes() {
        val input = McpToolSchema.uiInputSchema().getAsJsonObject("properties")
        org.junit.Assert.assertEquals("object", input.getAsJsonObject("selector").get("type").asString)
        org.junit.Assert.assertTrue(input.getAsJsonObject("selector").getAsJsonObject("properties").has("text"))
        org.junit.Assert.assertEquals(3, input.getAsJsonObject("bounds").getAsJsonArray("oneOf").size())
        org.junit.Assert.assertTrue(McpToolSchema.uiWaitSchema().getAsJsonObject("properties").has("index"))
    }

}
