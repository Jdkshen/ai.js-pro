package com.stardust.autojs.runtime.api;

import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Optional action 7 fallback for a previously authorized primary-display shell. */
public final class AdbSplitScreen {
    private AdbSplitScreen() {}

    private static final String WM = "dumpsys activity service SystemUIService WMShell";
    private static final String FOCUS =
            "dumpsys window | grep -E 'mTopFocusedDisplayId=|mCurrentFocus='; " +
            "dumpsys activity activities | grep -E '^Display #|topResumedActivity=|^[ ]+[*] Task[{].*type=standard' | head -n 20";
    private static final String STAGES = WM + " | sed -n '/^    SplitScreenController$/,+30p'";
    private static final Pattern FOCUSED = Pattern.compile("mCurrentFocus=Window\\{\\S+ u(\\d+) ([\\w.]+)/");
    private static final Pattern RESUMED = Pattern.compile("topResumedActivity=ActivityRecord\\{\\S+ u(\\d+) ([\\w.]+)/\\S+ t(\\d+)[ }]");
    private static final Pattern TASK = Pattern.compile("(?m)^ +\\* Task\\{\\S+ #(\\d+) type=standard .*? visible=true .*? mode=(fullscreen|multi-window) ");

    static int target(String dump, boolean active) {
        if (!Pattern.compile("(?m)^\\s*mTopFocusedDisplayId=0\\s*$").matcher(dump).find()) return -1;
        Matcher focus = FOCUSED.matcher(dump);
        if (!focus.find() || dump.indexOf("mCurrentFocus=") != dump.lastIndexOf("mCurrentFocus=")) return -1;
        int start = dump.indexOf("Display #0 ");
        if (start < 0) return -1;
        int end = dump.indexOf("\nDisplay #", start);
        String display = dump.substring(start, end < 0 ? dump.length() : end);
        Matcher resumed = RESUMED.matcher(display);
        String id = null;
        while (resumed.find()) {
            if (!resumed.group(1).equals(focus.group(1)) || !resumed.group(2).equals(focus.group(2))) continue;
            if (id != null && !id.equals(resumed.group(3))) return -1;
            id = resumed.group(3);
        }
        if (id == null || id.length() > 9) return -1;
        Matcher task = TASK.matcher(display);
        while (task.find()) {
            if (id.equals(task.group(1)) && (active ? "multi-window" : "fullscreen").equals(task.group(2)))
                return Integer.parseInt(id);
        }
        return -1;
    }

    // Refuse unknown OEM layouts or a transition in progress.
    static int state(String stages) {
        if (stages.indexOf("isSplitVisible=") != stages.lastIndexOf("isSplitVisible=") ||
                stages.indexOf("isSplitActive=") != stages.lastIndexOf("isSplitActive=") ||
                !stages.contains("StageCoordinator mDisplayId=0\n") ||
                stages.indexOf("StageCoordinator") != stages.lastIndexOf("StageCoordinator")) return -1;
        for (int i = 0; i <= 1; i++) {
            String value = Boolean.toString(i == 1);
            if (stages.contains("isSplitActive=" + value + "\n") &&
                    stages.contains("isSplitVisible=" + value + "\n")) return i;
        }
        return -1;
    }

    private static String read(String cmd) {
        ShizukuShell.Result r = ShizukuShell.execute(cmd, 1800, 12288);
        return r.code == 0 ? r.output + "\n" : "";
    }

    public static boolean toggle() {
        if (Build.VERSION.SDK_INT < 31 || Looper.myLooper() == Looper.getMainLooper() ||
                Thread.currentThread().isInterrupted() || !ShizukuShell.hasPermission()) return false;
        synchronized (AdbSplitScreen.class) { return toggleWorker(); }
    }

    private static boolean toggleWorker() {
        String stages = read(STAGES);
        int before = state(stages);
        if (before < 0) return false;
        int id = target(read(FOCUS), before == 1);
        if (id <= 0 || (before == 1 && !stages.contains("taskID=" + id + " "))) return false;
        if (Thread.currentThread().isInterrupted()) return false;
        // Only interpolate a positive integer. Never reissue a toggle on a timeout.
        String operation = before == 0 ? "moveToSideStage " + id + " 1" : "exitSplitScreen " + id;
        if (ShizukuShell.execute(WM + " splitscreen " + operation + " > /dev/null", 2000, 1024).code != 0) return false;
        long until = SystemClock.elapsedRealtime() + 1400L;
        while (!Thread.currentThread().isInterrupted()) {
            String now = read(STAGES);
            if (state(now) == 1 - before) {
                return before == 0 ? now.contains("taskID=" + id + " ") : target(read(FOCUS), false) == id;
            }
            if (now.isEmpty() || SystemClock.elapsedRealtime() >= until) break;
            SystemClock.sleep(80);
        }
        return false;
    }
}
