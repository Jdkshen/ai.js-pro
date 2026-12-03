package com.jdkshen.aijspro.mcp

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class McpAppFreeformTest {
    private val portrait = McpFreeformBounds(0, 0, 1000, 2000)

    private fun parse(json: String): McpFreeformRequest =
        McpFreeformRequest.parse(JsonParser().parse(json).asJsonObject)

    private fun rejects(argument: String, action: () -> Unit) {
        try {
            action()
            fail("Expected validation error for $argument")
        } catch (failure: ToolkitException) {
            assertEquals("INVALID_ARGUMENT", failure.code)
            assertEquals(argument, failure.argument)
        }
    }

    @Test
    fun portraitPresetIsTheDefaultAndUsesCurrentDisplayGeometry() {
        val request = parse("""{"packageName":"com.example.app"}""")
        assertEquals("system", request.animation)
        assertEquals(listOf(200, 200, 820, 1440), request.resolveBounds(portrait).asList())
        assertEquals(listOf(400, 100, 1640, 720),
            request.resolveBounds(McpFreeformBounds(0, 0, 2000, 1000)).asList())
    }

    @Test
    fun pixelBoundsAndExplicitActivityArePreserved() {
        val request = parse("""{
            "packageName":"com.example.app","activity":"com.example.app/.MainActivity",
            "bounds":[0,10,1000,2000],"boundsUnit":"px","animation":"fade"
        }""")
        assertEquals("com.example.app.MainActivity", request.activityClass)
        assertEquals("fade", request.animation)
        assertEquals(listOf(0, 10, 1000, 2000), request.resolveBounds(portrait).asList())
    }

    @Test
    fun shorthandAndFullNameAreSupportedWithoutInferringTheComponentPackageFromItsClass() {
        val short = parse("""{"packageName":"com.example.app","activity":".MainActivity"}""")
        val full = parse("""{"packageName":"com.example.app","activity":"org.example.MainActivity"}""")
        assertEquals("com.example.app.MainActivity", short.activityClass)
        assertEquals("org.example.MainActivity", full.activityClass)
        rejects("activity") { parse("""{"packageName":"com.example.app","activity":"com.other.app/.MainActivity"}""") }
        rejects("activity") { parse("""{"packageName":"com.example.app","activity":"com.example.app/"}""") }
    }

    @Test
    fun rejectsMissingIncompatibleOrMalformedFields() {
        rejects("packageName") { parse("""{}""") }
        rejects("packageName") { parse("""{"packageName":42}""") }
        rejects("animation") { parse("""{"packageName":"com.example.app","animation":"zoom"}""") }
        rejects("animation") { parse("""{"packageName":"com.example.app","animation":null}""") }
        rejects("boundsUnit") { parse("""{"packageName":"com.example.app","boundsUnit":"dp"}""") }
        rejects("bounds") { parse("""{"packageName":"com.example.app","boundsUnit":"px"}""") }
        rejects("preset") { parse("""{"packageName":"com.example.app","preset":"wide"}""") }
        rejects("preset") { parse("""{"packageName":"com.example.app","preset":"mini","bounds":[0,0,1,1]}""") }
        rejects("displayId") { parse("""{"packageName":"com.example.app","displayId":10}""") }
    }

    @Test
    fun rejectsInvalidCoordinatesBeforeLaunch() {
        for (bounds in listOf("[0,0,1]", "[0,0,1,1,1]", """[0,0,"1",1]""", "[0,0,1.01,1]",
            "[1,0,0,1]", "[0,0,1,1e999]", "[0,0,0,1]")) {
            rejects("bounds") { parse("""{"packageName":"com.example.app","bounds":$bounds}""") }
        }
        rejects("bounds") { parse("""{"packageName":"com.example.app","boundsUnit":"px","bounds":[0,0,1.5,1]}""") }
        rejects("bounds") { parse("""{"packageName":"com.example.app","boundsUnit":"px","bounds":[-1,0,1,1]}""") }
        rejects("bounds") {
            parse("""{"packageName":"com.example.app","boundsUnit":"px","bounds":[0,0,2000,2000]}""").resolveBounds(portrait)
        }
        rejects("bounds") {
            parse("""{"packageName":"com.example.app","bounds":[0,0,0.00001,1]}""").resolveBounds(portrait)
        }
    }

    @Test
    fun toolSchemaAdvertisesActualDefaultsAndChoiceValues() {
        val schema = McpToolSchema.appFreeformSchema()
        val fields = schema.getAsJsonObject("properties")
        val bounds = fields.getAsJsonObject("bounds")
        assertEquals(listOf("packageName"), schema.getAsJsonArray("required").map { it.asString })
        assertFalse(schema.get("additionalProperties").asBoolean)
        assertEquals(4, bounds.get("minItems").asInt)
        assertEquals(4, bounds.get("maxItems").asInt)
        assertEquals("ratio", fields.getAsJsonObject("boundsUnit").get("default").asString)
        assertEquals("system", fields.getAsJsonObject("animation").get("default").asString)
        assertEquals(McpFreeformRequest.animationNames,
            fields.getAsJsonObject("animation").getAsJsonArray("enum").map { it.asString }.toSet())
        assertEquals(McpFreeformRequest.presetNames,
            fields.getAsJsonObject("preset").getAsJsonArray("enum").map { it.asString }.toSet())
    }
}
