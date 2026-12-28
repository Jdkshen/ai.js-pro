package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class ProjectConfigPatchTest {
    @Test public void nameOnlyRetainsAbiAssetsComponentsAndSigning() throws Exception {
        JSONObject old = new JSONObject("{\"assets\":[\"icons\"],\"abis\":[\"arm64-v8a\"],\"components\":[\"ocr\"],"
                + "\"signingConfig\":{\"keystore\":\"key.jks\",\"alias\":\"abc\"},\"launchConfig\":{\"logBridge\":true}}");
        JSONObject updated = ProjectConfigPatch.merge(old, new JSONObject("{\"name\":\"new\"}"));
        assertEquals("new", updated.remove("name"));
        assertEquals(old.toString(), updated.toString());
    }

    @Test public void categoryPatchKeepsSiblingsAndNeverPersistsPasswords() throws Exception {
        JSONObject old = new JSONObject("{\"plugins\":{\"x\":{},\"y\":{}},\"launchConfig\":{\"displaySplash\":true},"
                + "\"signingConfig\":{\"alias\":\"abc\"}}");
        JSONObject patch = new JSONObject("{\"plugins\":{\"x\":null,\"ffmpeg\":{}},\"launchConfig\":{\"logBridge\":true},"
                + "\"signingConfig\":{\"password\":\"temporary\",\"keystore\":\"key.jks\"}}");
        JSONObject next = ProjectConfigPatch.merge(old, patch);
        assertFalse(next.getJSONObject("plugins").has("x"));
        assertTrue(next.getJSONObject("plugins").has("y"));
        assertTrue(next.getJSONObject("plugins").has("ffmpeg"));
        assertTrue(next.getJSONObject("launchConfig").getBoolean("displaySplash"));
        assertTrue(next.getJSONObject("launchConfig").getBoolean("logBridge"));
        assertFalse(next.toString().contains("temporary"));
        assertEquals("abc", next.getJSONObject("signingConfig").getString("alias"));
    }

    @Test public void explicitEmptyAndBackToAutomaticDiffer() throws Exception {
        JSONObject empty = ProjectConfigPatch.merge(null, new JSONObject("{\"components\":[]}"));
        assertEquals(0, empty.getJSONArray("components").length());
        assertFalse(ProjectConfigPatch.merge(empty, new JSONObject("{\"components\":null}")).has("components"));
    }

    @Test public void explicitNoStartupPermissionsOverridesLegacyDefaults() throws Exception {
        JSONObject previous = new JSONObject("{\"launchConfig\":{\"requestListOnStartup\":[\"camera\"]}}");
        assertEquals(1, ProjectConfigPatch.startupPermissions(previous).length());
        JSONObject next = ProjectConfigPatch.merge(previous, new JSONObject("{\"permissionConfig\":{\"requestListOnStartup\":[]}}"));
        assertEquals(0, ProjectConfigPatch.startupPermissions(next).length());
        assertNull(ProjectConfigPatch.startupPermissions(new JSONObject()));
    }
}
