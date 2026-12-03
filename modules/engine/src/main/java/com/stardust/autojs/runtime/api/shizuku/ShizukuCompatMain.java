package com.stardust.autojs.runtime.api.shizuku;

import android.content.AttributionSource;
import android.os.*;
import androidx.annotation.Keep;
import java.lang.reflect.Method;

/** A real shell/root Java process without ActivityThread.makeApplication. */
@Keep public final class ShizukuCompatMain {
    private ShizukuCompatMain() { }
    @Keep public static void main(String[] args) {
        ShizukuUserService service = null;
        try {
            boolean internal = args.length == 5 && "internal".equals(args[3]);
            if ((!internal && args.length != 3) || !ShizukuCompatPolicy.validToken(args[2])) throw new IllegalArgumentException("Shizuku兼容引导参数无效");
            int appUid = internal ? Integer.parseInt(args[4]) : -1;
            int user = Integer.parseInt(args[1]);
            if (internal && (!InternalAdbPolicy.acceptsAttach(android.os.Process.myUid(), appUid, appUid)
                    || user != appUid / 100000)) throw new SecurityException("内置ADB必须由shell身份启动");
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            service = internal ? new ShizukuUserService(appUid, true) : new ShizukuUserService();
            Bundle request = new Bundle(); request.putString("token",args[2]); request.putBinder("service",service);
            if (internal) request.putInt("appUid", appUid);
            Bundle result = handoff(args[0],user,internal ? "internal_attach" : "attach",request);
            IBinder owner = result == null ? null : result.getBinder("owner");
            if (owner == null) throw new IllegalStateException("Shizuku执行进程交接被拒绝或已取消");
            if (internal && result.getInt("appUid", -1) != appUid) throw new SecurityException("内置ADB应用身份不匹配");
            ShizukuUserService owned = service;
            owner.linkToDeath(owned::destroy,0);
            sOwner = owner;
            Looper.loop();
        } catch (Throwable failure) {
            System.err.println("Shizuku兼容引导失败: " + failure);
            failure.printStackTrace(System.err);
            if (service != null) service.destroy(); else System.exit(1);
        }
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
