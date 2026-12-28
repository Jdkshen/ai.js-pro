package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;

/** Mirrors ProjectPage.patch: arrays replace, category maps contain only edited keys. */
final class ProjectConfigPatch {
    private ProjectConfigPatch() {}

    static JSONObject merge(JSONObject previous, JSONObject patch) throws JSONException {
        JSONObject merged = previous == null ? new JSONObject() : new JSONObject(previous.toString());
        for (String key : new String[]{"name", "packageName", "versionName", "main", "icon", "type",
                "engine", "scriptStorage", "signatureFingerprint"}) {
            if (patch.has(key)) merged.put(key, patch.getString(key));
        }
        for (String key : new String[]{"versionCode", "encryptLevel"}) {
            if (patch.has(key)) merged.put(key, patch.getInt(key));
        }
        for (String key : new String[]{"assets", "useFeatures", "abis", "components"}) {
            if (!patch.has(key)) continue;
            // Missing components = infer, [] = explicitly opt out, null = restore inference.
            if ("components".equals(key) && patch.isNull(key)) merged.remove(key);
            else merged.put(key, patch.getJSONArray(key));
        }
        for (String key : new String[]{"features", "plugins", "optimization", "permissionConfig",
                "launchConfig", "signingConfig"}) {
            if (!patch.has(key)) continue;
            JSONObject changes = patch.getJSONObject(key);
            JSONObject group = merged.optJSONObject(key);
            if (group == null) group = new JSONObject();
            Iterator<String> fields = changes.keys();
            while (fields.hasNext()) {
                String field = fields.next();
                if ("signingConfig".equals(key) && !("keystore".equals(field) || "alias".equals(field)
                        || "uuid".equals(field))) continue;
                if (changes.isNull(field)) group.remove(field);
                else group.put(field, changes.get(field));
            }
            merged.put(key, group);
        }
        return merged;
    }

    static JSONArray startupPermissions(JSONObject config) {
        JSONObject permissions = config.optJSONObject("permissionConfig");
        JSONArray requested = permissions == null ? null : permissions.optJSONArray("requestListOnStartup");
        if (requested != null) return requested;
        JSONObject launch = config.optJSONObject("launchConfig");
        return launch == null ? null : launch.optJSONArray("requestListOnStartup");
    }
}
