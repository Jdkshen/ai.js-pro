package com.stardust.autojs.execution;

import java.util.Locale;

/** Keys that can be routed to a bound virtual display. No device-wide controls. */
public enum ScriptDisplayKey {
    HOME(3), BACK(4), ENTER(66), DEL(67),
    DPAD_UP(19), DPAD_DOWN(20), DPAD_LEFT(21), DPAD_RIGHT(22), DPAD_CENTER(23);

    private final String number;
    public final String wireName;

    ScriptDisplayKey(int code) {
        number = Integer.toString(code);
        wireName = name().toLowerCase(Locale.ROOT);
    }

    public static ScriptDisplayKey fromInput(String token) {
        if (token == null) return null;
        String value = token.toUpperCase(Locale.ROOT);
        if (value.startsWith("KEYCODE_")) value = value.substring(8);
        for (ScriptDisplayKey key : values()) {
            if (key.number.equals(value) || key.name().equals(value)) return key;
        }
        return null;
    }

    public static ScriptDisplayKey fromWire(String value) {
        for (ScriptDisplayKey key : values()) {
            if (key.wireName.equals(value)) return key;
        }
        return null;
    }

    /** Only a checked display number and an enum constant can enter the shell command. */
    public String command(int displayId) {
        if (displayId <= 0) throw new IllegalArgumentException("VD_INVALID_DISPLAY");
        return "input -d " + displayId + " keyevent KEYCODE_" + name();
    }
}
