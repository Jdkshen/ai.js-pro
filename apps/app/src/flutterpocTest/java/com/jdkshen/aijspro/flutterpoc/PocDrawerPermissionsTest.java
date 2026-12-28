package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class PocDrawerPermissionsTest {
    @Test public void storageReflectsPermissionRatherThanReadabilityOfScriptDirectory() {
        assertEquals("denied", PocDrawerPermissions.storageState(26, false, false, false));
        assertEquals("partial", PocDrawerPermissions.storageState(29, false, true, false));
        assertEquals("granted", PocDrawerPermissions.storageState(30, true, false, false));
        assertEquals("granted", PocDrawerPermissions.storageState(32, false, true, true));
        assertEquals("granted", PocDrawerPermissions.storageState(33, false, true, false));
        assertEquals("denied", PocDrawerPermissions.storageState(37, false, false, true));
    }

    @Test public void coarseLocationIsDistinctFromPreciseAndDenied() {
        assertEquals("granted", PocDrawerPermissions.locationState(true, true));
        assertEquals("partial", PocDrawerPermissions.locationState(false, true));
        assertEquals("denied", PocDrawerPermissions.locationState(false, false));
    }

    @Test public void runtimeRequestsAreLimitedToDrawerOwnedPermissions() {
        assertArrayEquals(new String[]{"android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE"}, PocDrawerPermissions.requestable("storage", 32));
        assertArrayEquals(new String[]{"android.permission.READ_EXTERNAL_STORAGE"},
                PocDrawerPermissions.requestable("storage", 33));
        assertArrayEquals(new String[]{"com.android.permission.GET_INSTALLED_APPS"},
                PocDrawerPermissions.requestable("apps", 37));
        assertArrayEquals(new String[]{"android.permission.ACCESS_FINE_LOCATION"},
                PocDrawerPermissions.requestable("location", 30));
        assertArrayEquals(new String[]{"android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION"}, PocDrawerPermissions.requestable("location", 31));
        assertArrayEquals(new String[]{"android.permission.READ_PHONE_STATE"},
                PocDrawerPermissions.requestable("phone", 37));
        assertArrayEquals(new String[]{"android.permission.RECORD_AUDIO"},
                PocDrawerPermissions.requestable("microphone", 37));
        for (String key : new String[]{"secure", "details", "overlay", "battery", "capture",
                "notifications", "listener", "android.permission.WRITE_SECURE_SETTINGS", "anything"}) {
            assertEquals(key, 0, PocDrawerPermissions.requestable(key, 37).length);
        }
    }

    @Test public void protectedOrUnofficialEditorsAreNotLaunched() {
        assertTrue(PocDrawerPermissions.accessibleEditor(true, true, true, true));
        assertFalse(PocDrawerPermissions.accessibleEditor(true, true, true, false));
        assertFalse(PocDrawerPermissions.accessibleEditor(true, false, true, true));
        assertFalse(PocDrawerPermissions.accessibleEditor(true, true, false, true));
        assertFalse(PocDrawerPermissions.accessibleEditor(false, true, true, true));
    }

    @Test public void guidanceMatchesActualFallbackAndPermission() {
        assertNull(PocDrawerPermissions.hint("details", "details"));
        assertNull(PocDrawerPermissions.hint("phone", "request"));
        assertNull(PocDrawerPermissions.hint("phone", "settings"));
        assertEquals("请点「权限」，再选择「电话」", PocDrawerPermissions.hint("phone", "details"));
        assertEquals("请在 AI.js Pro 权限中选择「麦克风」", PocDrawerPermissions.hint("microphone", "permissions"));
        assertEquals("请在列表中选择 AI.js Pro", PocDrawerPermissions.hint("overlay", "list"));
    }

    @Test public void grantedAndNeverAskAgainLeadToAppSettings() {
        assertTrue(PocDrawerPermissions.shouldRequest(false, false, false));
        assertTrue(PocDrawerPermissions.shouldRequest(false, true, true));
        assertFalse(PocDrawerPermissions.shouldRequest(false, true, false));
        assertFalse(PocDrawerPermissions.shouldRequest(true, false, false));
    }

    @Test public void storagePromptsBeforeAnEditorEvenIfItCouldOpen() {
        for (boolean previouslyDenied : new boolean[]{false, true}) {
            assertEquals("request", PocDrawerPermissions.runtimeEntry("storage",
                    () -> PocDrawerPermissions.shouldRequest(false, previouslyDenied, previouslyDenied),
                    () -> { throw new AssertionError("The system editor would hide the prompt"); }));
        }
        assertNull(PocDrawerPermissions.hint("storage", "request"));
    }

    @Test public void storageFallsBackOnceAndDoesNotAssumeAFileSwitchExists() {
        for (boolean granted : new boolean[]{false, true}) {
            assertEquals("settings", PocDrawerPermissions.runtimeEntry("storage",
                    () -> PocDrawerPermissions.shouldRequest(granted, !granted, false),
                    () -> true));
        }
        StringBuilder attempts = new StringBuilder();
        assertNull(PocDrawerPermissions.runtimeEntry("storage",
                () -> { attempts.append("request "); return false; },
                () -> { attempts.append("editor"); return false; }));
        assertEquals("request editor", attempts.toString());
        for (String route : new String[]{"settings", "permissions", "details"}) {
            String hint = PocDrawerPermissions.hint("storage", route);
            assertTrue(hint.contains("应用专属目录"));
            assertFalse(hint.contains("文件和媒体"));
        }
    }

    @Test public void otherRuntimePermissionsStillPreferTheSystemEditor() {
        for (String key : new String[]{"location", "phone", "microphone", "apps"}) {
            assertEquals("settings", PocDrawerPermissions.runtimeEntry(key,
                    () -> { throw new AssertionError("Unexpected prompt for " + key); },
                    () -> true));
            assertEquals("request", PocDrawerPermissions.runtimeEntry(key, () -> true, () -> false));
        }
    }

    @Test public void optionalKeysAreOmittedAndProbeFailureIsIsolated() throws Exception {
        JSONObject snapshot = new JSONObject();
        PocDrawerPermissions.read(snapshot, "apps", () -> null);
        PocDrawerPermissions.read(snapshot, "usage", () -> { throw new SecurityException(); });
        PocDrawerPermissions.read(snapshot, "listener", () -> "granted");
        assertFalse(snapshot.has("apps"));
        assertEquals("unknown", snapshot.getString("usage"));
        assertEquals("granted", snapshot.getString("listener"));
    }
}
