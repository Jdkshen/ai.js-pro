package com.jdkshen.aijspro.vd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SEC-02: only the outstanding VdPipActivity.open() request token may launch a preview. */
class VdPreviewLaunchPolicyTest {
    @Test fun launchWithoutRequestExtraOrTokenIsRejected() {
        assertFalse(VdPreviewLaunchPolicy.accepts(false, null, "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(false, "t", "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, null, "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "", "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "t", null))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "t", ""))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "x", "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "T", "t"))
        assertFalse(VdPreviewLaunchPolicy.accepts(true, "t", "t" + " "))
        assertTrue(VdPreviewLaunchPolicy.accepts(true, "t", "t"))
    }
}
