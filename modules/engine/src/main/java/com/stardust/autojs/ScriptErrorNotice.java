package com.stardust.autojs;

/** Bound the amount of exception text handed to Android's UI thread, not the script's exception. */
public final class ScriptErrorNotice {
    private ScriptErrorNotice() {}

    public static String summary(String text) {
        if (text == null || text.length() <= 256) return text;
        int end = Character.isHighSurrogate(text.charAt(254)) ? 254 : 255;
        return text.substring(0, end) + "…";
    }
}
