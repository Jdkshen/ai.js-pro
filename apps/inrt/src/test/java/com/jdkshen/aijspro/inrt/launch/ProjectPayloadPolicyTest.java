package com.jdkshen.aijspro.inrt.launch;

import org.junit.Test;

import static org.junit.Assert.*;

public class ProjectPayloadPolicyTest {
    @Test public void explicitPlainEntryNeedsNoKey() {
        assertFalse(ProjectPayloadPolicy.requiresKey(0, false, false, null, null));
        assertFalse(ProjectPayloadPolicy.requiresKey(0, false, false, "", ""));
    }

    @Test public void protectedEntryStillRequiresVerificationAfterModulesHaveBeenUnpacked() {
        for (int level : new int[]{1, 2}) {
            assertTrue(ProjectPayloadPolicy.requiresKey(level, true, true, "salt", "cert"));
            assertTrue(ProjectPayloadPolicy.requiresKey(level, true, false, "salt", "cert"));
        }
    }

    @Test public void rejectsMismatchesRatherThanDowngradingToPlaintext() {
        reject(0, true, false, null, null);
        reject(0, false, true, null, null);
        reject(0, false, false, "salt", "cert");
        reject(1, false, false, "salt", "cert");
        reject(1, true, false, null, "cert");
        reject(2, true, true, "salt", null);
        reject(2, false, true, null, null);
    }

    private static void reject(int level, boolean header, boolean archive, String salt, String fingerprint) {
        try {
            ProjectPayloadPolicy.requiresKey(level, header, archive, salt, fingerprint);
            fail("inconsistent payload");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("重新打包"));
        }
    }
}
