package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test

class McpShellProbeTest {
    @Test fun missingNodeIsSeparateFromBundledEngineAndBackend() {
        val value = McpShellProbe.fromOutput("aijs-shell-v1\tnode\t\n" +
            "aijs-shell-v1\tgrep\t/system/bin/grep\n", "shizuku", 12, "/scripts", true)
        assertEquals("shizuku", value.get("backend").asString)
        val commands = value.getAsJsonObject("commands")
        assertFalse(commands.getAsJsonObject("node").get("available").asBoolean)
        assertTrue(commands.getAsJsonObject("grep").get("available").asBoolean)
        assertTrue(commands.getAsJsonObject("java").get("available").isJsonNull)
        assertTrue(value.getAsJsonObject("embeddedEngines").getAsJsonObject("nodejs").get("available").asBoolean)
    }

    @Test fun failedProbeNeverBecomesUnavailableOrAvailable() {
        val value = McpShellProbe.fromOutput(null, "app", 0, "/scripts", null)
        McpShellProbe.commands.forEach {
            assertTrue(value.getAsJsonObject("commands").getAsJsonObject(it).get("available").isJsonNull)
        }
    }

    @Test fun parserIgnoresWrapperNoiseAndOnlyAcceptsProbeRecords() {
        val value = McpShellProbe.fromOutput("node=/fake\nwarning\tjava\t/fake\n" +
            "aijs-shell-v1\tnode\t/private/node\naijs-shell-v1\tunknown\t/x\n", "app", 0, "/scripts", true)
        val commands = value.getAsJsonObject("commands")
        assertEquals("/private/node", commands.getAsJsonObject("node").get("path").asString)
        assertFalse(commands.has("unknown"))
        assertTrue(commands.getAsJsonObject("java").get("available").isJsonNull)
        assertFalse(commands.getAsJsonObject("node").get("verified").asBoolean)
    }
}
