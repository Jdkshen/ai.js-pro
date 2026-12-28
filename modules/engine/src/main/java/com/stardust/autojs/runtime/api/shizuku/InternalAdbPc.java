package com.stardust.autojs.runtime.api.shizuku;

import java.util.UUID;
import java.util.regex.Pattern;

/** One terminal launch. Public launcher text never contains an activation lease. */
final class InternalAdbPc {
    enum Action { ENABLE, DISABLE, STATE, UPDATE }
    static final String PACKAGE = "com.jdkshen.aijspro";
    static final String AUTHORITY = PACKAGE + ".shizuku.exec";
    // Only applies to machine-to-machine handoff after a command is executed.
    static final long HANDOFF_MS = 15_000L;
    static final String MAIN = "com.stardust.autojs.runtime.api.shizuku.ShizukuCompatMain";
    private static final Pattern BASE_APK = Pattern.compile(
            "/data/app/(?:~~[A-Za-z0-9_+=-]+/)?" + Pattern.quote(PACKAGE)
                    + "-[A-Za-z0-9_+=-]+/base\\.apk");
    private final String apk;
    private final int appUid;
    // Private one-use handoff. Not shared with the UI or embedded in the public command.
    private final String requestId = UUID.randomUUID().toString().replace("-", "");

    static boolean supported(String packageName, int uid) {
        return PACKAGE.equals(packageName) && uid >= 10_000 && uid <= 19_999;
    }

    static boolean eligible(boolean selected, boolean active, boolean pending, boolean stopping,
                            boolean reconnecting) {
        return selected && !active && !pending && !stopping && !reconnecting;
    }

    InternalAdbPc(String packageName, int uid, String sourceDir) {
        if (!supported(packageName, uid) || sourceDir == null || !BASE_APK.matcher(sourceDir).matches())
            throw new IllegalArgumentException("终端启动仅支持主用户安装的 AI.js Pro");
        appUid = uid;
        apk = sourceDir;
    }

    // The package manager returns the base first. Keep device-side shell
    // expansion intact for PowerShell. No arbitrary path or script is accepted.
    static String phoneCommand(int uid) {
        if (!supported(PACKAGE, uid)) throw new IllegalArgumentException("应用 UID 无效");
        return "CLASSPATH=$(/system/bin/pm path --user 0 " + PACKAGE
                + " | /system/bin/head -n 1 | /system/bin/cut -c9-)"
                + " /system/bin/app_process /system/bin " + MAIN + " request " + uid;
    }

    static String command(int uid) { return "adb -d shell '" + phoneCommand(uid) + "'"; }

    static String[] launchArgs(int uid, String id) {
        if (!supported(PACKAGE, uid) || id == null || !id.matches("[0-9a-f]{32}"))
            throw new SecurityException("无效的启动请求");
        return new String[]{"/system/bin/setsid", "/system/bin/app_process", "/system/bin",
                "--nice-name=aijs-internal-adb-" + uid, MAIN, "pc", Integer.toString(uid), id};
    }

    String handoffId() { return requestId; }

    boolean matches(String offeredId, String sourceDir, int uid) {
        return requestId.equals(offeredId) && apk.equals(sourceDir) && uid == appUid;
    }

    static int readUid(String[] args, String classPath, int callingUid) {
        boolean request = args.length == 2 && "request".equals(args[0]);
        boolean launch = args.length == 3 && "pc".equals(args[0]) && args[2].matches("[0-9a-f]{32}");
        if ((!request && !launch) || !args[1].matches("1[0-9]{4}")
                || callingUid != InternalAdbPolicy.SHELL_UID
                || classPath == null || !BASE_APK.matcher(classPath).matches())
            throw new SecurityException("终端启动参数无效");
        return Integer.parseInt(args[1]);
    }
}
