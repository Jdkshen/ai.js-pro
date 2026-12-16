// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.app.LocaleManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.TimeZone;

/** Call on the service worker after guest boot. Only the guest helper modifies settings. */
final class GuestLocale {
    private static final String KEY = ".region1";
    static final String MODE = ".localeMode";

    static String mode(SharedPreferences prefs, String id) {
        return prefs.getString(id + MODE, "phone");
    }

    static void validateMode(String value) throws IOException {
        if (!"phone".equals(value) && !"image".equals(value) && !"zh-CN".equals(value))
            throw new IOException("首次语言需要 phone、zh-CN 或 image");
    }
    private static final String MARK = "LITE_REGION=";

    private static String phoneLocales(Context context) {
        LocaleList locales = null;
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleManager manager = context.getSystemService(LocaleManager.class);
            if (manager != null) locales = manager.getSystemLocales();
        }
        if (locales == null || locales.isEmpty()) locales = Resources.getSystem().getConfiguration().getLocales();
        return locales.toLanguageTags();
    }

    static void clear(SharedPreferences prefs, String id) {
        prefs.edit().remove(id + KEY).remove(id + MODE).apply();
    }

    // v5 escapes backslashes on the helper wire. Decode the escaped solidus
    // in this specific field so stored zone IDs are valid for subsequent syncs.
    private static JSONObject region(String json) throws org.json.JSONException {
        JSONObject result = new JSONObject(json);
        if (result.has("timeZone"))
            result.put("timeZone", result.getString("timeZone").replace("\\/", "/"));
        return result;
    }

    private static String previous(JSONObject stored, String field) {
        String status = stored.optString(field + "Status");
        if ("preserved".equals(status)) return "-";
        if ("failed".equals(status)) return stored.optString("previous_" + field, "*");
        return stored.optString(field, "*");
    }

    static JSONObject sync(Context context, File instanceDir, Helper engine, SharedPreferences prefs) {
        JSONObject result = new JSONObject();
        try {
            String key = instanceDir.getName() + KEY;
            String choice = mode(prefs, instanceDir.getName());
            validateMode(choice);
            // Only a pristine en-US guest is initialized. Keep its factory language as a fallback.
            String tags = "zh-CN".equals(choice) ? "zh-Hans-CN,en-US"
                    : "image".equals(choice) ? "en-US" : phoneLocales(context);
            String zone = TimeZone.getDefault().getID();
            result.put("requestedLocale", tags).put("requestedTimeZone", zone);
            if (tags.isEmpty() || zone.isEmpty()) throw new IOException("手机语言或时区不可用");
            JSONObject old = region(prefs.getString(key, "{}"));
            // Read back once per boot, even when the phone settings did not change.
            // A manual change inside the guest must never be replaced by a cached answer.
            String oldTags = previous(old, "locale"), oldZone = previous(old, "timeZone");
            if ("image".equals(choice) || ("zh-CN".equals(choice) && old.has("localeStatus")
                    && !"failed".equals(old.optString("localeStatus")))) oldTags = "-";
            String output = new GuestFiles(instanceDir, engine, false).runRegion(context, tags, zone, oldTags, oldZone);
            for (String line : output.split("\n")) {
                if (!line.startsWith(MARK)) continue;
                JSONObject reply = region(line.substring(MARK.length()));
                for (String field : new String[]{"locale", "timeZone"}) {
                    String state = reply.getString(field + "Status");
                    if (!state.matches("applied|unchanged|preserved|failed"))
                        throw new IOException("客体返回的同步状态无效");
                    if ("failed".equals(state)) reply.put("previous_" + field, field.equals("locale") ? oldTags : oldZone);
                    else if (reply.getString(field).isEmpty()) throw new IOException("客体未返回当前设置");
                }
                reply.put("requestedLocale", tags).put("requestedTimeZone", zone).put("localeMode",choice);
                prefs.edit().putString(key, reply.toString()).apply();
                return reply.put("cached", false);
            }
            throw new IOException("客体没有返回语言设置");
        } catch (Exception e) {
            try {
                result.put("localeStatus", "failed").put("timeZoneStatus", "failed")
                        .put("error", e.toString()).put("cached", false);
            } catch (org.json.JSONException ignored) { /* primitive values */ }
            return result;
        }
    }
}
