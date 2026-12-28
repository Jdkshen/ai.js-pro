package com.jdkshen.aijspro.inrt;

/** Opaque level colors for the standalone log activity, in Android priority order. */
final class RuntimeLogPalette {
    private static final int[] DAY = {
            0xff526479, 0xff19283a, 0xff007360, 0xff965100, 0xffba283e, 0xff9c266b
    };
    private static final int[] NIGHT = {
            0xffa6b7cb, 0xffedf3fa, 0xff61dbbc, 0xffffcd78, 0xffff9295, 0xffffa0d5
    };

    private RuntimeLogPalette() {}

    static int surface(boolean night) {
        return night ? 0xff14191f : 0xfff8fafc;
    }

    static int ink(int priority, boolean night) {
        int index = priority - android.util.Log.VERBOSE;
        return (night ? NIGHT : DAY)[index];
    }
}
