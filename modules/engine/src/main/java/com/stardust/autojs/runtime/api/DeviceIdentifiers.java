package com.stardust.autojs.runtime.api;

import java.util.regex.Pattern;

/** Normalize unavailable values from the public Android APIs for all script engines. */
final class DeviceIdentifiers {
    private static final Pattern IMEI = Pattern.compile("[0-9]{15}");
    private static final Pattern MAC = Pattern.compile("(?i)[0-9a-f][02468ace](:[0-9a-f]{2}){5}");

    private DeviceIdentifiers() {}

    static String imei(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (!IMEI.matcher(value).matches() || "000000000000000".equals(value)) return null;
        return value;
    }

    static String wifiMac(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        // A Wi-Fi station address may be locally assigned, but cannot be multicast.
        if (!MAC.matcher(value).matches() || "02:00:00:00:00:00".equals(value)
                || "00:00:00:00:00:00".equals(value)) return null;
        return value;
    }
}
