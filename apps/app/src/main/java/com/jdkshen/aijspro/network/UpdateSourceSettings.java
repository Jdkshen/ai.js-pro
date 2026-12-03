package com.jdkshen.aijspro.network;

import android.content.Context;
import com.jdkshen.aijspro.R;
import com.stardust.autojs.core.pref.MultiProcessPrefs;
import com.stardust.autojs.core.pref.CrossProcessPrefs;
import java.net.URL;

/** Lightweight cross-process settings access; reading a source must not initialize Retrofit. */
public final class UpdateSourceSettings {
    // Not an XML preference key: old process-local XML reseeds must never overwrite it.
    static final String SHARED_SOURCE_KEY = "aijspro.update.custom_source.v2";
    private UpdateSourceSettings() { }

    public static String customUrl(Context context) {
        String value = null;
        if (MultiProcessPrefs.enabled(context)) {
            value = readShared(MultiProcessPrefs.prefs(context), null);
        }
        if (value == null) value = android.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getString(context.getString(R.string.key_update_source_url), "");
        return value == null ? "" : value.trim();
    }

    static String readShared(CrossProcessPrefs prefs, String fallback) {
        String value = prefs.string(SHARED_SOURCE_KEY);
        return value == null ? fallback : value.trim();
    }

    static void writeShared(CrossProcessPrefs prefs, String value) {
        String normalized = value == null ? "" : value.trim();
        // CrossProcessPrefs removes empty values. Keep an explicit cleared value so
        // another process cannot resurrect its cached legacy XML address.
        prefs.put(SHARED_SOURCE_KEY, normalized.isEmpty() ? " " : normalized);
    }

    public static void setCustomUrl(Context context, String value) {
        String normalized = value == null ? "" : value.trim();
        MultiProcessPrefs.putString(context, context.getString(R.string.key_update_source_url), normalized);
        writeShared(MultiProcessPrefs.prefs(context), normalized);
    }

    public static String fileCatalogUrl(Context context) {
        return fileCatalogUrlFrom(customUrl(context));
    }

    static String fileCatalogUrlFrom(String configured) {
        String value = configured == null ? "" : configured.trim();
        if (value.isEmpty() || GitHubUpdateProxy.isDefaultProxySource(value)) return "";
        try {
            URL source = new URL(value);
            if ("github.com".equalsIgnoreCase(source.getHost())
                    && source.getPath().startsWith("/Jdkshen/ai.js-pro/releases/latest/download/")) return "";
            if (source.getPath().endsWith("/components.json")) return source.toExternalForm();
            return new URL(source, "components/components.json").toExternalForm();
        } catch (Exception error) {
            // Keep invalid custom input diagnosable; the default public source still runs.
            return value;
        }
    }
}
