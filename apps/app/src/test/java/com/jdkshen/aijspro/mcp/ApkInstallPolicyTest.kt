package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Test
import com.jdkshen.aijspro.mcp.ApkInstallPolicy as Policy

class ApkInstallPolicyTest {
    @Test fun foregroundAndUserConfirmationHaveIndependentDeadlines() {
        assertEquals(Policy.EXPIRED, Policy.reconcile(Policy.QUEUED, 120_000L, null, false))
        assertEquals(Policy.CONFIRM, Policy.reconcile(Policy.CONFIRM, 120_000L, true, false))
        assertEquals(Policy.EXPIRED, Policy.reconcile(Policy.CONFIRM, 300_000L, true, false))
        assertEquals(Policy.EXPIRED, Policy.reconcile(Policy.PERMISSION, 300_000L, null, false))
    }
    @Test fun disappearedOrUnobservableSessionNeverAuthorizesSuccess() {
        for (stage in listOf(Policy.CONFIRM, Policy.INSTALLING)) {
            assertEquals(Policy.UNCERTAIN, Policy.reconcile(stage, 1L, false, false))
            assertEquals(stage, Policy.reconcile(stage, 1L, null, false))
        }
        assertEquals(Policy.UNCERTAIN, Policy.reconcile(Policy.INSTALLING, 600_000L, true, false))
        assertEquals(Policy.CANCELLED, Policy.reconcile(Policy.CANCELLED, 25L, null, false))
        assertFalse(Policy.pending(Policy.UNCERTAIN))
    }
    @Test fun restartDropsOrphanedCopiesAndKeepsActiveCopies() {
        assertEquals(Policy.STAGING, Policy.reconcile(Policy.STAGING, 100L, true, true))
        assertEquals(Policy.EXPIRED, Policy.reconcile(Policy.STAGING, 100L, true, false))
    }
    @Test fun mismatchedSessionAndLateFailuresNeverOverrideConfirmedResults() {
        assertFalse(Policy.acceptCallback(Policy.CONFIRM, 7, 8, true))
        assertFalse(Policy.acceptCallback(Policy.QUEUED, -1, -1, true))
        assertTrue(Policy.acceptCallback(Policy.UNCERTAIN, 7, 7, true))
        assertTrue(Policy.acceptCallback(Policy.CANCELLED, 7, 7, true))
        assertFalse(Policy.acceptCallback(Policy.CANCELLED, 7, 7, false))
        assertFalse(Policy.acceptCallback(Policy.INSTALLED, 7, 7, false))
    }
    @Test fun diagnosticsDistinguishConcreteReasons() {
        assertEquals("version_downgrade", Policy.failure("INSTALL_FAILED_VERSION_DOWNGRADE", false).first)
        assertEquals("signature_conflict", Policy.failure("INSTALL_FAILED_UPDATE_INCOMPATIBLE", false).first)
        assertEquals("install_blocked", Policy.failure("policy", true).first)
        assertEquals("install_failed", Policy.failure("unrelated conflict", false).first)
    }
}
