package com.stardust.autojs.runtime.api.shizuku;

/** Pure policy shared by the bootstrap and the provider. No Android or SDK state. */
final class InternalAdbPolicy {
    static final int SHELL_UID = 2000;
    static final long MAX_START_MILLIS = 30_000;

    private InternalAdbPolicy() { }

    static long timeout(long requested) { return Math.max(1, Math.min(requested, MAX_START_MILLIS)); }

    static boolean acceptsAttach(int callingUid, int requestedAppUid, int appUid) {
        return callingUid == SHELL_UID && appUid >= 10_000 && requestedAppUid == appUid;
    }

    static boolean allowsCaller(int appUid, int callingUid, int callingPid, int servicePid) {
        return appUid < 0 || callingPid == servicePid || callingUid == appUid;
    }

    static String command(String apk, String authority, int appUid, String token) {
        if (apk == null || !apk.startsWith("/") || !apk.endsWith(".apk") || apk.indexOf('\0') >= 0
                || authority == null || !authority.matches("[A-Za-z0-9_.]+") || appUid < 10_000
                || !ShizukuCompatPolicy.validToken(token))
            throw new IllegalArgumentException("内置ADB引导参数无效");
        // setsid drops the ADB session; every inherited stream is detached before launch.
        // Only the installed read-only APK is used, never a downloaded executable APK.
        return "/system/bin/setsid /system/bin/env " + quote("CLASSPATH=" + apk)
                + " /system/bin/app_process /system/bin " + quote("--nice-name=aijs-internal-adb-" + appUid)
                + " com.stardust.autojs.runtime.api.shizuku.ShizukuCompatMain "
                + quote(authority) + " " + (appUid / 100000) + " " + quote(token)
                + " internal " + appUid + " </dev/null >/dev/null 2>&1 &";
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    /** One-use activation lease. Expired/cancelled handoffs can never be revived. */
    static final class Lease {
        final String token;
        final InternalAdbPc pc;
        final long created;
        final long duration;
        private boolean consumed;

        Lease(String token, long created, long duration) {
            this(token, created, duration, null);
        }

        Lease(InternalAdbPc pc, long created) {
            this(java.util.UUID.randomUUID().toString(), created, InternalAdbPc.HANDOFF_MS,
                    java.util.Objects.requireNonNull(pc));
        }

        private Lease(String token, long created, long duration, InternalAdbPc pc) {
            if (!ShizukuCompatPolicy.validToken(token)) throw new IllegalArgumentException("无效的引导租约");
            this.token = token;
            this.pc = pc;
            this.created = created;
            this.duration = timeout(duration);
        }

        synchronized boolean valid(long now) {
            return !consumed && now >= created && now - created < duration;
        }

        synchronized boolean consume(String offered, int callingUid, int requestedAppUid, int appUid, long now) {
            return consume(offered, null, null, callingUid, requestedAppUid, appUid, now);
        }

        synchronized boolean matches(String offered, String pcRequest, String pcApk,
                                     int callingUid, int requestedAppUid, int appUid, long now) {
            if (!valid(now) || !acceptsAttach(callingUid, requestedAppUid, appUid)) return false;
            if (pc != null) return offered == null && pc.matches(pcRequest, pcApk, appUid);
            return pcRequest == null && pcApk == null && token.equals(offered);
        }

        synchronized boolean consume(String offered, String pcRequest, String pcApk,
                                     int callingUid, int requestedAppUid, int appUid, long now) {
            if (!matches(offered, pcRequest, pcApk, callingUid, requestedAppUid, appUid, now)) return false;
            consumed = true;
            return true;
        }

        synchronized void cancel() { consumed = true; }
    }
}
