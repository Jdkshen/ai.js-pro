package com.jdkshen.aijspro.vd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SEC-01: the 17802 loopback token must travel only through the dedicated AIDL call.
 * status()/vdstatus/vdlist JSON is echoed to MCP/UI outputs, so it must never carry it.
 */
class VdLoopbackTokenWiringTest {
    private fun locate(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fallback = File("apps/app/$relative")
        if (fallback.isFile) return fallback
        error("missing test input: $relative (cwd=${File("").absolutePath})")
    }

    @Test fun tokenHasDedicatedAidlCallAndIsNotInStatusJson() {
        val aidl = locate("src/main/aidl/com/jdkshen/aijspro/vd/IVdVirtualDisplay.aidl").readText()
        assertTrue(aidl.contains("String httpToken() = 34;"))
        val service = locate("src/main/java/com/jdkshen/aijspro/vd/VdVirtualDisplayService.java").readText()
        assertFalse("the token must never be put into the status JSON",
            service.contains("json.put(\"httpToken\""))
        assertTrue(service.contains("@Override public String httpToken()"))
        val host = locate("src/main/java/com/jdkshen/aijspro/vd/VdHost.kt").readText()
        assertTrue(host.contains("fun httpToken(): String?"))
        val tool = locate("src/main/java/com/jdkshen/aijspro/mcp/McpVdTool.kt").readText()
        assertTrue(tool.contains("VdHost.httpToken()"))
        assertFalse(tool.contains("statusBinder().vdStr(\"httpToken\")"))
    }
}
