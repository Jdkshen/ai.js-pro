package com.jdkshen.aijspro.log;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.jdkshen.aijspro.autojs.AutoJs;
import com.stardust.autojs.core.console.ConsoleImpl;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Copy the panel's source snapshot, independently of its viewport, spans and level filter. */
public final class LogClipboard {
    static final int MAX_CHARS = 448 * 1024; // UTF-16, leave room for the rest of the Binder parcel.
    private static final int BUFFER_LINES = 2000;
    private static final Executor WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicLong REQUEST = new AtomicLong();

    private LogClipboard() { }

    public static void copyAll(Context context) {
        if (!UnifiedConsoleLogBridge.isAvailable()) {
            copyConsole(context, AutoJs.getInstance().getGlobalConsole(), Log.VERBOSE, true);
            return;
        }
        List<UnifiedConsoleLogBridge.Line> rows = UnifiedConsoleLogBridge.snapshot(BUFFER_LINES);
        copy(context, () -> format(rows), "已复制全部日志");
    }

    public static void copyConsole(Context context, ConsoleImpl console, int level, boolean all) {
        List<ConsoleImpl.LogEntry> rows = console.snapshotLogs();
        copy(context, () -> {
            StringBuilder result = new StringBuilder();
            for (ConsoleImpl.LogEntry entry : rows) {
                if (entry.level < level || entry.content == null) continue;
                if (!append(result, entry.content)) return null;
            }
            return result.toString();
        }, all ? "已复制全部日志" : "已复制显示日志");
    }

    /** Null signals overflow. Never report success for an incomplete tail. */
    static String format(List<UnifiedConsoleLogBridge.Line> rows) {
        StringBuilder result = new StringBuilder();
        for (UnifiedConsoleLogBridge.Line row : rows) {
            if (!append(result, row.formatted())) return null;
        }
        return result.toString();
    }

    public static void copyRows(Context context, List<UnifiedConsoleLogBridge.Line> rows) {
        copy(context, () -> format(rows), "已复制显示日志");
    }

    private static boolean append(StringBuilder result, CharSequence row) {
        if (result.length() > 0) result.append('\n');
        if (row.length() > MAX_CHARS - result.length()) return false;
        result.append(row);
        return true;
    }

    public static void copyText(Context context, String text) {
        copy(context, () -> text, "已复制日志");
    }

    private interface TextSource { String get(); }

    private static void copy(Context context, TextSource source, String success) {
        Context app = context.getApplicationContext();
        long request = REQUEST.incrementAndGet();
        WORKER.execute(() -> {
            if (request != REQUEST.get()) return;
            String text = source.get();
            new Handler(Looper.getMainLooper()).post(() -> {
                if (request != REQUEST.get()) return;
                String message;
                if (text == null || text.length() > MAX_CHARS) {
                    message = "日志太长，无法完整复制，请筛选后复制显示日志";
                } else if (text.isEmpty()) {
                    message = "没有可复制的日志";
                } else {
                    try {
                        ClipboardManager manager = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (manager == null) throw new IllegalStateException("No clipboard service");
                        manager.setPrimaryClip(ClipData.newPlainText("运行日志", text));
                        message = success;
                    } catch (RuntimeException error) {
                        message = "复制日志失败，请缩小筛选范围后重试";
                    }
                }
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show();
            });
        });
    }
}
