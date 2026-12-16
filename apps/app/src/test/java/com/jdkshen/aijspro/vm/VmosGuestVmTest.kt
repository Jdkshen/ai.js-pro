package com.jdkshen.aijspro.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VmosGuestVmTest {
    @Test fun acceptsAndroid15WithTheExpectedGuestMarkerAndAnInstanceId() {
        val identity = VmosGuestVm.verifiedIdentity(shellResult())

        assertEquals("Guest model", identity.model)
        assertEquals("15", identity.release)
        assertEquals("709daec23940003b", identity.androidId)
    }

    @Test fun rejectsSameSdkWithoutTheExpectedGuestMarker() {
        for (marker in listOf("", "different marker")) {
            assertThrows(IllegalStateException::class.java) {
                VmosGuestVm.verifiedIdentity(shellResult(marker = marker))
            }
        }
    }

    @Test fun rejectsWrongReleaseOrSdkEvenWithTheExpectedMarker() {
        for (response in listOf(shellResult(release = "16"), shellResult(sdk = "34"))) {
            assertThrows(IllegalStateException::class.java) {
                VmosGuestVm.verifiedIdentity(response)
            }
        }
    }

    @Test fun rejectsMalformedInstanceIdOrIncompleteCommandResult() {
        for (response in listOf(
            shellResult(androidId = "null"),
            shellResult(androidId = "0000000000000000"),
            shellResult(androidId = "100709daec23940003b"),
            shellResult().copy(exitCode = 1),
            shellResult().copy(truncated = true),
        )) {
            assertThrows(IllegalStateException::class.java) {
                VmosGuestVm.verifiedIdentity(response)
            }
        }
    }

    private val expectedMarker = "vmos-android15-ready"

    private fun shellResult(
        release: String = "15",
        sdk: String = "35",
        androidId: String = "709daec23940003b",
        marker: String = expectedMarker,
   ): GuestAdb.ShellResult =
        GuestAdb.ShellResult(0, listOf("Guest model", release, sdk, androidId, marker).joinToString("\n") + "\n", "", false)
}
