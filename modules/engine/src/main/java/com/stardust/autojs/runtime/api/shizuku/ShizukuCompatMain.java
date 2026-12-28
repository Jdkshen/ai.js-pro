package com.stardust.autojs.runtime.api.shizuku;

import android.content.AttributionSource;
import android.os.*;
import androidx.annotation.Keep;
import java.lang.reflect.Method;

/** A real shell/root Java process without ActivityThread.makeApplication. */
@Keep public final class ShizukuCompatMain {
    private ShizukuCompatMain() { }
    @Keep public static void main(String[] args) {
        if (args.length > 0 && "request".equals(args[0])) {
            int result = 1;
            try {
                result = requestLaunch(args);
            } catch (Exception failure) {
                System.err.println("启动请求失败，请检查终端的 ADB 授权，并从 AI.js Pro 重新复制命令。");
            }
            System.exit(result);
            return;
        }
        ShizukuUserService service = null;
        boolean pc = args.length > 0 && "pc".equals(args[0]);
        try {
            boolean internal = pc || (args.length == 5 && "internal".equals(args[3]));
            if (!pc && ((!internal && args.length != 3) || !ShizukuCompatPolicy.validToken(args[2])))
                throw new IllegalArgumentException("Shizuku兼容引导参数无效");
            String apk = pc ? System.getenv("CLASSPATH") : null;
            int appUid = pc ? InternalAdbPc.readUid(args, apk, android.os.Process.myUid())
                    : internal ? Integer.parseInt(args[4]) : -1;
            int user = pc ? 0 : Integer.parseInt(args[1]);
            TerminalPackageIdentity installed = pc ? TerminalPackageIdentity.current(appUid) : null;
            if (pc && (installed == null || !apk.equals(installed.apk)))
                android.util.Log.w("TerminalUpdate", "无法确认原安装包，本次终端会话不接续更新");
            if (internal && (!InternalAdbPolicy.acceptsAttach(android.os.Process.myUid(), appUid, appUid)
                    || user != appUid / 100000)) throw new SecurityException("内置ADB必须由shell身份启动");
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            service = internal ? new ShizukuUserService(appUid) : new ShizukuUserService();
            Bundle request = new Bundle();
            if (pc) {
                request.putString("pcRequest", args[2]);
                request.putString("pcApk", apk);
                request.putBoolean("supportsUpdate", installed != null && apk.equals(installed.apk));
            } else request.putString("token", args[2]);
            request.putBinder("service",service);
            if (internal) request.putInt("appUid", appUid);
            Bundle result = handoff(pc ? InternalAdbPc.AUTHORITY : args[0], user,
                    internal ? "internal_attach" : "attach", request);
            IBinder owner = result == null ? null : result.getBinder("owner");
            if (owner == null) throw new IllegalStateException("Shizuku执行进程交接被拒绝或已取消");
            if (internal && result.getInt("appUid", -1) != appUid) throw new SecurityException("内置ADB应用身份不匹配");
            ShizukuUserService owned = service;
            String session = result.getString("terminalSession");
            Runnable replace = pc && installed != null && apk.equals(installed.apk)
                    && ShizukuCompatPolicy.validToken(session)
                    ? () -> resumeAfterUpdate(appUid, installed, session) : null;
            owner.linkToDeath(() -> owned.ownerGone(replace), 0);
            sOwner = owner;
            if (internal) service.startExpiry(result.getParcelable("idleNotice"));
            Looper.loop();
        } catch (Throwable failure) {
            if (!pc) {
                System.err.println("Shizuku兼容引导失败: " + failure);
                failure.printStackTrace(System.err);
            }
            if (service != null) service.destroy(); else System.exit(1);
        }
    }
    /** A trusted ADB shell can launch only when the owner has enabled direct start. */
    private static int requestLaunch(String[] args) throws Exception {
        String apk = System.getenv("CLASSPATH");
        int uid = InternalAdbPc.readUid(args, apk, android.os.Process.myUid());
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        return requestLaunch(uid, apk, null, 0);
    }

    private static void resumeAfterUpdate(int uid, TerminalPackageIdentity installed, String session) {
        // Do not contact (and potentially restart) the app on ordinary process death.
        // Wait briefly for PackageManager to publish a genuine replacement.
        long deadline = SystemClock.elapsedRealtime() + TerminalUpdateSession.WINDOW_MS;
        try {
            for (int delay = 60; SystemClock.elapsedRealtime() < deadline; delay = Math.min(delay * 2, 500)) {
                TerminalPackageIdentity next = TerminalPackageIdentity.current(uid);
                if (installed.replacedBy(next)) {
                    if (requestLaunch(uid, next.apk, session, deadline) == 0)
                        android.util.Log.i("TerminalUpdate", "终端会话已交接到更新后的应用");
                    return;
                }
                if (next != null && (!installed.apk.equals(next.apk)
                        || SystemClock.elapsedRealtime() >= deadline - TerminalUpdateSession.WINDOW_MS + 1800)) return;
                Thread.sleep(delay);
            }
        } catch (Exception | LinkageError failed) {
            android.util.Log.w("TerminalUpdate", "更新交接未完成，旧会话已停止");
        }
    }

    private static int requestLaunch(int uid, String apk, String session, long deadline) throws Exception {
        java.util.concurrent.BlockingQueue<Integer> replies = new java.util.concurrent.ArrayBlockingQueue<>(1);
        ResultReceiver receiver = new ResultReceiver(null) {
            @Override protected void onReceiveResult(int status, Bundle data) { replies.offer(status); }
        };
        Bundle request = new Bundle();
        request.putInt("appUid", uid);
        request.putString("pcApk", apk);
        request.putBinder("owner", new Binder());
        request.putParcelable("callback", InternalAdbBroker.frameworkReceiver(receiver));
        if (session != null) request.putString("previousSession", session);
        Bundle state;
        for (int delay = 70; ; delay = Math.min(delay * 2, 500)) {
            if (session != null && SystemClock.elapsedRealtime() >= deadline) return 1;
            state = handoff(InternalAdbPc.AUTHORITY, 0, "internal_pc_request", request);
            if (session == null || state == null || !state.getBoolean("notReady")) break;
            Thread.sleep(delay);
        }
        if (state != null && state.getBoolean("active")) {
            System.out.println("内置 ADB 已在运行");
            return 0;
        }
        if (state != null && state.getBoolean("busy")) {
            System.err.println("内置 ADB 正在连接或停止，请稍后再试");
            return 1;
        }
        String ticket = state == null ? null : state.getString("pcRequest");
        if (ticket == null) {
            System.err.println("请在 AI.js Pro「配对与启动」选择内置 ADB，并开启「允许终端直接启动」");
            return 1;
        }
        // Same installed app_process entry and detached streams as wireless activation.
        // Never evaluate command text received over IPC.
        if (session != null) {
            TerminalPackageIdentity current = TerminalPackageIdentity.current(uid);
            if (current == null || !current.apk.equals(apk) || SystemClock.elapsedRealtime() >= deadline) return 1;
        }
        ProcessBuilder child = new ProcessBuilder(InternalAdbPc.launchArgs(uid, ticket));
        child.environment().put("CLASSPATH", apk);
        java.io.File devNull = new java.io.File("/dev/null");
        child.redirectInput(devNull).redirectOutput(devNull).redirectError(devNull).start();
        Integer result = replies.poll(InternalAdbPc.HANDOFF_MS + 1000, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (result == null || result != 0) {
            System.err.println("内置 ADB 未能完成启动，请查看手机状态并重试");
            return 1;
        }
        System.out.println("内置 ADB 已启动");
        return 0;
    }

    private static IBinder sOwner;
    private static Bundle handoff(String authority,int user,String method,Bundle extras) throws Exception {
        Object manager = Class.forName("android.app.ActivityManager").getDeclaredMethod("getService").invoke(null);
        Class<?> managerType = Class.forName("android.app.IActivityManager");
        IBinder lease = new Binder();
        Object holder = managerType.getMethod("getContentProviderExternal",String.class,int.class,IBinder.class,String.class)
                .invoke(manager,authority,user,lease,authority);
        if (holder == null) throw new IllegalStateException("无法取得Shizuku交接Provider");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            Class<?> type = Class.forName("android.content.IContentProvider");
            if (Build.VERSION.SDK_INT >= 31) return AttributionHandoff.call(type,provider,authority,method,extras);
            String callingPackage = android.os.Process.myUid()==2000 ? "com.android.shell" : null;
            if (Build.VERSION.SDK_INT >= 30) {
                // Android 11 predates AttributionSource, but already has attributionTag.
                Method call = type.getMethod("call",String.class,String.class,String.class,String.class,String.class,Bundle.class);
                return (Bundle)call.invoke(provider,callingPackage,null,authority,method,null,extras);
            }
            Method call = type.getMethod("call",String.class,String.class,String.class,String.class,Bundle.class);
            return (Bundle)call.invoke(provider,callingPackage,authority,method,null,extras);
        } finally {
            // Release the same Android user rather than implicitly assuming user 0.
            managerType.getMethod("removeContentProviderExternalAsUser",String.class,IBinder.class,int.class).invoke(manager,authority,lease,user);
        }
    }

    /** Keep the API-31-only type out of the Android-11 handoff path. */
    private static final class AttributionHandoff {
        static Bundle call(Class<?> type,Object provider,String authority,String method,Bundle extras) throws Exception {
            Method call = type.getMethod("call",AttributionSource.class,String.class,String.class,String.class,Bundle.class);
            AttributionSource source = new AttributionSource.Builder(android.os.Process.myUid())
                    .setPackageName(android.os.Process.myUid()==2000 ? "com.android.shell" : null).build();
            return (Bundle)call.invoke(provider,source,authority,method,null,extras);
        }
    }
}
