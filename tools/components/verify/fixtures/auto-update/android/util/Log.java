package android.util;

/** JVM-only Log sink. Preserve production component messages in the regression log. */
public final class Log {
    public static int d(String tag, String text) { return write(tag, text, null); }
    public static int i(String tag, String text) { return write(tag, text, null); }
    public static int w(String tag, String text) { return write(tag, text, null); }
    public static int w(String tag, String text, Throwable error) { return write(tag, text, error); }
    public static int e(String tag, String text, Throwable error) { return write(tag, text, error); }
    private static int write(String tag, String text, Throwable error) {
        System.out.println(tag + ": " + text + (error == null ? "" : " " + error)); return 0;
    }
}
