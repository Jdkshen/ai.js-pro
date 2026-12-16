// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.guest;

import android.content.res.Configuration;
import android.os.Build;
import android.os.IBinder;
import android.os.LocaleList;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.util.TimeZone;

/** Separate guest DEX. Never linked into the host's class path. */
public final class GuestRegionalSettings {
    private static Object service(String name, Class<?> type) throws Exception {
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        if (binder == null) throw new IllegalStateException(name + " unavailable");
        return Class.forName(type.getName() + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
    }

    // Only adopt an untouched factory value. Once managed, a user change opts that
    // field out, independently of the other field. Never drop secondary locales.
    static boolean follows(String previous, String current, boolean factory) {
        return previous.equals("*") ? factory : !previous.equals("-") && previous.equals(current);
    }

    private static void locale(JSONObject out, String request, String previous) throws Exception {
        Class<?> type = Class.forName("android.app.IActivityManager");
        Object am = service("activity", type);
        Configuration config = (Configuration) type.getMethod("getConfiguration").invoke(am);
        String before = config.getLocales().toLanguageTags();
        out.put("locale", before);
        if (!follows(previous, before, "en-US".equalsIgnoreCase(before))) {
            out.put("localeStatus", "preserved");
            return;
        }
        LocaleList target = LocaleList.forLanguageTags(request);
        if (target.isEmpty() || !request.equals(target.toLanguageTags()))
            throw new IllegalArgumentException("Invalid locale list");
        if (target.equals(config.getLocales())) {
            out.put("localeStatus", "unchanged");
            return;
        }
        config.setLocales(target);
        Configuration.class.getField("userSetLocale").setBoolean(config, true);
        type.getMethod("updatePersistentConfiguration", Configuration.class).invoke(am, config);
        Configuration actual = (Configuration) type.getMethod("getConfiguration").invoke(am);
        out.put("locale", actual.getLocales().toLanguageTags());
        if (!target.equals(actual.getLocales())) throw new IllegalStateException("Locale readback mismatch");
        out.put("localeStatus", "applied");
    }

    private static String zone() throws Exception {
        String id = (String) Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class).invoke(null, "persist.sys.timezone");
        return id.isEmpty() ? TimeZone.getDefault().getID() : id;
    }

    private static void timeZone(JSONObject out, String request, String previous) throws Exception {
        String before = zone();
        out.put("timeZone", before);
        if (!follows(previous, before, before.matches("(Etc/)?(GMT|UTC)"))) {
            out.put("timeZoneStatus", "preserved");
            return;
        }
        if (request.equals(before)) {
            out.put("timeZoneStatus", "unchanged");
            return;
        }
        if (!request.equals(TimeZone.getTimeZone(request).getID()))
            throw new IllegalArgumentException("Time zone unavailable in guest");
        Class<?> type = Class.forName("android.app.IAlarmManager");
        type.getMethod("setTimeZone", String.class).invoke(service("alarm", type), request);
        String after = zone();
        out.put("timeZone", after);
        if (!request.equals(after)) throw new IllegalStateException("Time zone readback mismatch");
        out.put("timeZoneStatus", "applied");
    }

    private static String describe(Exception e) {
        return (e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e).toString();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4 || Build.VERSION.SDK_INT != 33 ||
                !new File("/system/product/etc/init/vine-rootless.rc").isFile())
            throw new IllegalStateException("Expected the Android 13 Lite guest");
        JSONObject out = new JSONObject().put("localeStatus", "failed").put("timeZoneStatus", "failed");
        String error = "";
        try { locale(out, args[0], args[2]); }
        catch (Exception e) { error = "locale " + describe(e); }
        try { timeZone(out, args[1], args[3]); }
        catch (Exception e) { error += (error.isEmpty() ? "" : " / ") + "timeZone " + describe(e); }
        System.out.println("LITE_REGION=" + out.put("error", error));
    }
}
