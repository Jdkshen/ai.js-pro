package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * One instance per execution. The service drains console batches before its terminal
 * receipt. A failure before onStart (or a lost console batch) only has that receipt.
 */
public final class ScriptFailureLog {
    // Bound per-task memory. A secondary exception can be printed during engine cleanup.
    private final String[] recent = new String[4];
    private int cursor;

    public synchronized void observe(int level, String text) {
        if (level < Log.ERROR || text == null || text.isEmpty()) return;
        recent[cursor] = clean(HostReceipt.limit(text, ConsoleBatch.MAX_CHARS + ConsoleBatch.TRUNCATED.length()));
        cursor = (cursor + 1) % recent.length;
    }

    public String missing(String name, boolean started, boolean stopping, String message, Bundle data) {
        return missing(name, started, stopping || data != null && data.getBoolean("interrupted"),
                message, data == null ? null : data.getString("errorType"),
                data == null ? null : data.getString("errorStack"));
    }

    synchronized String missing(String name, boolean started, boolean stopping, String message,
                                String type, String stack) {
        if (stopping || "脚本已停止".equals(message) ||
                type != null && (type.equals("ScriptInterruptedException") ||
                        type.endsWith(".ScriptInterruptedException"))) return null;

        String summary = clean(message);
        String trace = clean(stack);
        String kind = clean(type);
        if (summary.isEmpty()) summary = kind;
        if (summary.isEmpty() && trace.isEmpty()) summary = "未知错误";
        // A compact receipt may abbreviate the message even when the stack contains it.
        String prefix = summary.endsWith("…") ? summary.substring(0, summary.length() - 1) : summary;
        String detail = trace.isEmpty() ? summary :
                trace.contains(prefix) ? trace : summary + "\n" + trace;
        for (String previous : recent) {
            if (previous == null || previous.isEmpty()) continue;
            if (previous.endsWith(ConsoleBatch.TRUNCATED)) {
                int shown = previous.length() - ConsoleBatch.TRUNCATED.length();
                if (shown > 0 && detail.regionMatches(0, previous, 0, shown)) {
                    if (detail.length() == shown) return null;
                    // Only forward the missing part of a long stack, never repeat the first 8k.
                    return "错误堆栈续行 " + detail.substring(shown);
                }
            }
            if (matches(previous, summary) || matches(previous, trace)
                    || !kind.isEmpty() && matches(previous, kind + ": " + summary)) return null;
        }

        String label = started ? "脚本运行失败" : "脚本启动失败";
        if (name != null && !name.isEmpty()) label += " [" + name + "]";
        return label + " " + detail;
    }

    private static String clean(String text) {
        return text == null ? "" : text.trim();
    }

    private static boolean matches(String seen, String key) {
        // ScriptRuntime appends the script/Java stack after the exception message.
        // A different error printed by the script must not mask the terminal one.
        return !key.isEmpty() && (seen.equals(key) || seen.startsWith(key + "\n")
                || seen.startsWith(key + "\r\n"));
    }

    @FunctionalInterface
    public interface Startup<T> {
        T run() throws IOException;
    }

    /** Synchronous failures occur before a task/token can be returned to the caller. */
    public static <T> T submit(String path, Startup<T> startup) throws IOException {
        try {
            return startup.run();
        } catch (IOException | RuntimeException error) {
            logStartupFailure(path, error);
            throw error;
        }
    }

    private static void logStartupFailure(String path, Throwable error) {
        String name = path == null ? "" : new File(path).getName();
        try {
            String line = new ScriptFailureLog().missing(name, false, false, error.getMessage(),
                    error.getClass().getName(), Log.getStackTraceString(error));
            if (line != null) HostConsoleSink.append("", name, Log.ERROR, line);
        } catch (Throwable loggingError) {
            Log.w("ScriptFailureLog", "记录脚本启动错误失败", loggingError);
        }
    }
}
