package com.jdkshen.aijspro.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GuestDiagnosticsTest {
    private fun response(lines: String) =
        GuestAdb.ShellResult(0, lines.trimIndent() + "\nprobe-end\n", "", false)

    @Test fun shellUidAndSuVisibilityAreIndependent() {
        val values = GuestDiagnostics.parse(response("""
            uid=2000
            su=1
            manufacturer=Example
            model=Guest 15
            release=15
            sdk=35
            abi=arm64-v8a
            cpus=4
            MemTotal:        3145984 kB
            boot=1
            Physical size: 1080x2400
            Override size: 720x1600
            Physical density: 440
            Override density: 360
            cast=No activity found
            display=com.android.settings/.DisplaySettings
        """))
        assertEquals(true, values["adbReady"])
        assertEquals(2000, values["shellUid"])
        assertEquals(false, values["adbRoot"])
        assertEquals(true, values["suPresent"])
        assertEquals("Guest 15", values["model"])
        assertEquals("Example", values["manufacturer"])
        assertEquals(35, values["sdk"])
        assertEquals("15", values["release"])
        assertEquals(4, values["cpuCount"])
        assertEquals("arm64-v8a", values["abi"])
        assertEquals(3072L, values["memoryMiB"])
        assertEquals(true, values["bootCompleted"])
        assertEquals(1080, values["physicalWidth"])
        assertEquals(2400, values["physicalHeight"])
        assertEquals(440, values["physicalDensityDpi"])
        assertEquals(720, values["width"])
        assertEquals(1600, values["height"])
        assertEquals(360, values["densityDpi"])
        assertEquals(false, values["castSettingsAvailable"])
        assertEquals(true, values["displaySettingsAvailable"])
    }

    @Test fun rootShellMayNotHaveASuBinaryOrFinishedBooting() {
        val values = GuestDiagnostics.parse(response("""
            uid=0
            su=0
            boot=0
            Physical size: 800x600
            Physical density: 160
        """))
        assertEquals(true, values["adbRoot"])
        assertEquals(false, values["suPresent"])
        assertEquals(false, values["bootCompleted"])
        assertEquals(800, values["width"])
        assertEquals(600, values["height"])
        assertEquals(160, values["densityDpi"])
        assertNull(values["castSettingsAvailable"])
    }

    @Test fun missingOrAmbiguousValuesDoNotInventCapabilities() {
        val values = GuestDiagnostics.parse(response("""
            uid=2000
            uid=0
            sdk=-1
            su=unknown
            boot=
            cast=Unable to resolve intent
            Physical size: 0x-1
            MemTotal: 3072 bytes
        """))
        for (key in listOf("shellUid", "adbRoot", "suPresent", "sdk", "bootCompleted", "width", "height",
            "memoryMiB", "castSettingsAvailable", "model", "cpuCount")) assertNull(key, values[key])
    }

    @Test fun failedOrCutOffResponsesAreNeverReportedAsReady() {
        val complete = response("uid=0")
        for (result in listOf(complete.copy(truncated = true), complete.copy(exitCode = 1),
            complete.copy(stdout = "uid=0\n"))) {
            assertThrows(IOException::class.java) { GuestDiagnostics.parse(result) }
        }
    }

    @Test fun probeChecksOnlyWhetherSuIsVisible() {
        val command = GuestDiagnostics.command
        assertTrue(command.contains("command -v su"))
        assertFalse(Regex("""\bsu\b""").containsMatchIn(command.replace("command -v su", "").replace("echo su=", "")))
        assertFalse(command.contains("am start"))
    }

    @Test fun onlyTimeoutAfterAnEstablishedConnectionIsAProbeTimeout() {
        val timeout = java.net.SocketTimeoutException()
        val auth = GuestAdb.AuthorizationRequired(false)
        assertEquals(auth, GuestDiagnostics.probeFailure(auth, false))
        assertEquals(timeout, GuestDiagnostics.probeFailure(timeout, false))
        assertTrue(GuestDiagnostics.probeFailure(timeout, true) is GuestDiagnostics.ProbeTimeout)
        val disconnected = java.io.EOFException()
        assertEquals(disconnected, GuestDiagnostics.probeFailure(disconnected, true))
    }

    @Test fun propertiesUseOneGuestProcessAndOnlyAllowlistedKeysAreEmitted() {
        val command = GuestDiagnostics.command
        assertEquals(1, Regex("""\bgetprop\b""").findAll(command).count())
        assertTrue(command.contains("'[ro.product.model]:'"))
        assertTrue(command.contains("'[sys.boot_completed]:'"))
        assertTrue(command.contains("*) continue ;;"))
        assertTrue(command.indexOf("wm size") > command.indexOf("then boot="))
    }
}
