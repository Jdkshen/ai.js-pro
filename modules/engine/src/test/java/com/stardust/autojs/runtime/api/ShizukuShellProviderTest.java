package com.stardust.autojs.runtime.api;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

/** Pure diagnostic contract: pairing or selection alone is never shell authorization. */
public class ShizukuShellProviderTest {
    @Test public void internalProviderRequiresALiveVerifiedShellUid() throws Exception {
        for (Integer uid : new Integer[]{null, 10001, 0}) {
            JSONObject input = new JSONObject().put("selected", true).put("active", true)
                    .put("available", true).put("backendUid", uid == null ? JSONObject.NULL : uid)
                    .put("serverVersion", 13);
            JSONObject state = ShizukuShell.internalState(input);
            assertFalse(state.getBoolean("available"));
            assertFalse(state.getBoolean("permissionGranted"));
            assertFalse(state.getBoolean("binderAlive"));
            assertEquals("internal-adb", state.getString("provider"));
            assertTrue(state.isNull("serverVersion"));
        }
    }

    @Test public void shellServiceStatusIsReportedWithoutAnOfficialServerVersion() throws Exception {
        JSONObject state = ShizukuShell.internalState(new JSONObject().put("available", true)
                .put("backendUid", 2000).put("uid", 2000).put("selected", true));
        assertTrue(state.getBoolean("available"));
        assertTrue(state.getBoolean("permissionGranted"));
        assertTrue(state.getBoolean("binderReady"));
        assertEquals(2000, state.getInt("backendUid"));
        assertTrue(state.isNull("serverVersion"));
        state = ShizukuShell.internalState(new JSONObject().put("available", false).put("backendUid", 2000));
        assertFalse(state.getBoolean("granted"));
    }
}
