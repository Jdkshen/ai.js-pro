// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import org.json.JSONException;
import org.json.JSONObject;

/** Evidence from this job only. Do not blame the previous occupant of a warm slot. */
final class NodeProcessExit {
    private NodeProcessExit() {}

    static JSONObject retirement(boolean cancelled, String reason) throws JSONException {
        return new JSONObject().put("slotRetired", true).put("success", false)
                .put("status", cancelled ? "CANCELLED" : "ENGINE_ERROR")
                .put("cancelled", cancelled).put("message", "Node24 运行进程已回收，" + reason);
    }

    static boolean matches(int pid, String process, long start, int exitPid, String exitProcess, long at) {
        return pid > 0 && pid == exitPid && process != null && !process.isEmpty()
                && process.equals(exitProcess) && at >= start;
    }

    interface Lookup { String read(boolean lastAttempt); }
    interface Wait { void pause(long millis) throws InterruptedException; }

    // Binder death can reach the client before ActivityManager has published the exit.
    // Run only on the evaluation worker, only after an unexpected disconnect.
    static String awaitRecord(Lookup lookup, Wait wait) {
        int[] delays = {0, 40, 100, 200, 400};
        for (int attempt = 0; attempt < delays.length; attempt++) {
            int delay = delays[attempt];
            if (Thread.currentThread().isInterrupted()) return null;
            if (delay > 0) {
                try { wait.pause(delay); }
                catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            String found = lookup.read(attempt == delays.length - 1);
            if (found != null) return found;
        }
        return null;
    }

    static String describe(Context context, String failure, int pid, String process, long start) {
        if (pid <= 0 || process == null || process.isEmpty()) return failure;
        String detail = failure + " (" + process + ", pid=" + pid + ")";
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                ActivityManager am = context.getSystemService(ActivityManager.class);
                if (am != null) {
                    String record = awaitRecord(lastAttempt -> {
                        for (ApplicationExitInfo info : am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 32)) {
                            if (matches(pid, process, start, info.getPid(), info.getProcessName(), info.getTimestamp())) {
                                // Android can publish reason=UNKNOWN before the zygote exit status arrives.
                                if (info.getReason() == ApplicationExitInfo.REASON_UNKNOWN) {
                                    if (!lastAttempt) continue;
                                    return "系统已记录进程退出，未提供原因";
                                }
                                return reason(info.getReason()) + " (reason=" + info.getReason()
                                        + ", status=" + info.getStatus() + ", importance=" + info.getImportance()
                                        + ", rssKiB=" + info.getRss() + ")";
                            }
                        }
                        return null;
                    }, Thread::sleep);
                    if (record != null) return detail + "，" + record;
                }
            } catch (RuntimeException ignored) {
                // Some ROMs do not expose this report. Preserve the original Binder error.
            }
        }
        return detail + "，未取得本次系统退出记录";
    }

    static String reason(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH: return "Java 进程崩溃";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "原生进程崩溃";
            case ApplicationExitInfo.REASON_ANR: return "进程无响应";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "系统低内存回收";
            case ApplicationExitInfo.REASON_SIGNALED: return "进程因信号退出";
            case ApplicationExitInfo.REASON_EXIT_SELF: return "进程主动退出";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "系统记录为用户请求停止";
            default: return "进程退出";
        }
    }
}
