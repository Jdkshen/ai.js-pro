package org.aijsprobe.vdworker;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.view.WindowManager;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Loaded inside each engine via the SDK v2 factory. The engine binds getService(). */
public final class Registry implements ServiceConnection {
    static final String PKG = "org.aijsprobe.vdworker";
    static final int PROBE = IBinder.FIRST_CALL_TRANSACTION;
    static final int FINISH = PROBE + 1;
    private final Context host, plugin;
    private volatile IBinder worker;
    private final CountDownLatch ready = new CountDownLatch(1);

    private Registry(Context host, Context plugin) {
        this.host = host;
        this.plugin = plugin;
    }

    public static Object loadDefault(Context host, Context plugin, Object runtime, Object scope) {
        return new Registry(host, plugin);
    }

    public String getAssetsScriptDir() { return "plugin"; }
    public int getVersion() { return 2; }
    public ComponentName getService() { return new ComponentName(PKG, PKG + ".WorkerService"); }

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        if (getService().equals(name)) worker = service;
        ready.countDown();
    }

    @Override public void onServiceDisconnected(ComponentName name) { worker = null; }
    @Override public void onNullBinding(ComponentName name) { ready.countDown(); }
    @Override public void onBindingDied(ComponentName name) { worker = null; ready.countDown(); }

    private String call(int code) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Probe on UI thread");
        if (!ready.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("No SDK v2 service callback");
        IBinder remote = worker;
        if (remote == null) throw new IllegalStateException("Worker unavailable");
        Parcel request = Parcel.obtain(), reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(PKG);
            if (!remote.transact(code, request, reply, 0)) throw new IllegalStateException("Worker RPC rejected");
            reply.readException();
            return reply.readString();
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    private static String legacy(Context context) {
        ServiceConnection test = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) { }
            @Override public void onServiceDisconnected(ComponentName name) { }
        };
        Intent intent = new Intent().setClassName(PKG, PKG + ".LegacyService");
        try {
            if (!context.bindService(intent, test, Context.BIND_AUTO_CREATE)) return "bind returned false";
            context.unbindService(test);
            return "accepted";
        } catch (RuntimeException error) {
            return String.valueOf(error.getMessage());
        }
    }

    private static int screen(Context c) {
        return c.getSystemService(WindowManager.class).getDefaultDisplay().getDisplayId();
    }

    public String probe() throws Exception {
        if (screen(host) <= 0 || screen(host) != screen(plugin)) throw new IllegalStateException("Wrong host display");
        JSONObject result = new JSONObject(call(PROBE));
        result.put("hostPackage", host.getPackageName()).put("pluginPackage", plugin.getPackageName())
            .put("hostProcess", Application.getProcessName()).put("hostPid", Process.myPid())
            .put("hostUid", Process.myUid()).put("hostDisplay", screen(host)).put("pluginDisplay", screen(plugin))
            .put("hostLegacy", legacy(host)).put("pluginLegacy", legacy(plugin));
        return result.toString();
    }

    public boolean finish() throws Exception { return "closed".equals(call(FINISH)); }
}
