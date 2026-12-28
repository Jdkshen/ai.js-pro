package com.stardust.autojs.core.plugin;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.UserHandle;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.LayoutInflater;
import android.view.WindowManager;

import com.stardust.autojs.components.ComponentPluginBridge;
import com.stardust.autojs.execution.ScriptUiDisplay;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executor;

/**
 * Per-execution SDK context. Package resources and code retain their original owner.
 * Never cache this instance in the shared classloader or replace the process Application.
 * This adapter is not a sandbox for arbitrary plugin Java or native code.
 */
public final class PluginDisplayContext extends ContextWrapper {
    private final ScriptUiDisplay target;
    private final PluginDisplayContext app;
    private LayoutInflater inflater;
    private final PluginDisplayServices services;

    private PluginDisplayContext(Context scoped, ScriptUiDisplay target, PluginDisplayContext app, PluginDisplayServices services) {
        super(scoped);
        this.target = target;
        this.app = app == null ? this : app;
        this.services = services;
    }

    public static Context forRun(Context context, ScriptUiDisplay target, String packageName) {
        if (target == null) return context;
        return new PluginDisplayContext(context.createDisplayContext(screen(context, target)), target, null,
                new PluginDisplayServices(context.getApplicationContext(), target, packageName));
    }

    public static void release(Context host) {
        if (host instanceof PluginDisplayContext) ((PluginDisplayContext) host).services.close();
    }

    @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
        return services.bind(intent, conn, (host, copy) -> host.bindService(copy, conn, flags));
    }

    @android.annotation.TargetApi(29)
    @Override public boolean bindService(Intent intent, int flags, Executor executor, ServiceConnection conn) {
        return services.bind(intent, conn, (host, copy) -> host.bindService(copy, flags, executor, conn));
    }

    @android.annotation.TargetApi(34)
    @Override public boolean bindService(Intent intent, ServiceConnection conn, Context.BindServiceFlags flags) {
        return services.bind(intent, conn, (host, copy) -> host.bindService(copy, conn, flags));
    }

    @android.annotation.TargetApi(34)
    @Override public boolean bindService(Intent intent, Context.BindServiceFlags flags,
                                         Executor executor, ServiceConnection conn) {
        return services.bind(intent, conn, (host, copy) -> host.bindService(copy, flags, executor, conn));
    }

    @Override public boolean bindIsolatedService(Intent intent, int flags, String instanceName,
                                                  Executor executor, ServiceConnection conn) {
        throw new UnsupportedOperationException("VD_PLUGIN_SERVICE_UNAVAILABLE");
    }

    @Override public void unbindService(ServiceConnection conn) { services.unbind(conn); }

    @Override public ComponentName startService(Intent intent) { return services.start(intent, false); }
    @Override public ComponentName startForegroundService(Intent intent) { return services.start(intent, true); }

    private static Display screen(Context context, ScriptUiDisplay target) {
        DisplayManager manager = (DisplayManager) context.getSystemService(DISPLAY_SERVICE);
        Display screen = manager == null ? null : manager.getDisplay(target.getId());
        if (screen == null || !screen.isValid()) throw new IllegalStateException("VD_DISPLAY_CHANGED");
        return screen;
    }

    public static JSONObject info(Context host, ScriptUiDisplay target) {
        if (target == null) return null;
        DisplayMetrics metrics = target.metrics(host);
        try {
            return new JSONObject().put("displayId", target.getId()).put("width", metrics.widthPixels)
                    .put("height", metrics.heightPixels).put("dpi", metrics.densityDpi);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean launch(Context host, ScriptUiDisplay target, String packageName) {
        if (packageName == null || packageName.trim().isEmpty())
            throw new IllegalArgumentException("plugins.launch 需要插件包名");
        if (ComponentPluginBridge.preferFileComponent(host, packageName))
            throw new IllegalStateException("文件组件没有独立应用界面：" + packageName);
        if (!ComponentPluginBridge.isInstalled(host, packageName))
            throw new IllegalStateException("未找到已安装的 SDK 插件：" + packageName);
        Intent intent = host.getPackageManager().getLaunchIntentForPackage(packageName);
        if (intent == null) throw new IllegalStateException("插件没有可启动的界面：" + packageName);
        if (target != null) return target.launchPlugin(host, packageName);
        host.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return true;
    }

    @Override public Context getApplicationContext() {
        return app;
    }

    @Override public Context createPackageContext(String packageName, int flags)
            throws PackageManager.NameNotFoundException {
        Context plugin = super.createPackageContext(packageName, flags);
        return new PluginDisplayContext(plugin.createDisplayContext(screen(app, target)), target, app, services);
    }

    @Override public Context createConfigurationContext(Configuration override) {
        target.checkAvailable(app);
        return new PluginDisplayContext(super.createConfigurationContext(override), target, app, services);
    }

    @Override public Context createDisplayContext(Display display) {
        if (display == null || !display.isValid() || display.getDisplayId() != target.getId())
            throw new IllegalArgumentException("VD_DISPLAY_CHANGED");
        return new PluginDisplayContext(super.createDisplayContext(display), target, app, services);
    }

    @SuppressWarnings("deprecation")
    @Override public Object getSystemService(String name) {
        if (LAYOUT_INFLATER_SERVICE.equals(name)) {
            synchronized (this) {
                if (inflater == null) inflater = LayoutInflater.from(getBaseContext()).cloneInContext(this);
                return inflater;
            }
        }
        Object service = super.getSystemService(name);
        if (WINDOW_SERVICE.equals(name)) {
            Display display = service instanceof WindowManager ? ((WindowManager) service).getDefaultDisplay() : null;
            if (display == null || !display.isValid() || display.getDisplayId() != target.getId())
                throw new IllegalStateException("VD_PLUGIN_WINDOW_UNAVAILABLE");
        }
        return service;
    }

    static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException("VD_PLUGIN_UI_UNSUPPORTED：仅支持本插件无参数的桌面入口");
    }

    @Override public void startActivity(Intent intent) { startActivity(intent, null); }
    @Override public void startActivity(Intent intent, Bundle options) {
        services.openLegacy(intent, options);
    }

    @Override public void startActivities(Intent[] intents) { startActivities(intents, null); }
    @Override public void startActivities(Intent[] intents, Bundle options) {
        if (intents == null || intents.length != 1) throw unsupported();
        startActivity(intents[0], options);
    }

    @Override public void startIntentSender(IntentSender sender, Intent fillIn, int mask, int values,
                                            int extraFlags) { throw unsupported(); }
    @Override public void startIntentSender(IntentSender sender, Intent fillIn, int mask, int values,
                                            int extraFlags, Bundle options) { throw unsupported(); }

    // SEC-04: every launch surface must go through PluginDisplayServices.openLegacy's
    // single-launcher whitelist. These Activity-style overloads are not part of the public
    // Context API on current Android (Context/ContextWrapper have no (Intent, int variant),
    // but plugin hosts receive this concrete type and older/duck-typed SDK code can still
    // resolve them reflectively, so declare them and fail closed.
    public void startActivityForResult(Intent intent, int requestCode) { throw unsupported(); }
    public void startActivityForResult(Intent intent, int requestCode, Bundle options) { throw unsupported(); }

    // @hide ContextWrapper overloads. A plugin can reach them through reflection; leaving
    // any of them to mBase would bypass the whitelist and allow launchDisplayId=0 or an
    // arbitrary package. Overriding them without @Override (they are absent from android.jar)
    // still intercepts framework dispatch at runtime.
    public void startActivityForResult(String who, Intent intent, int requestCode, Bundle options) {
        throw unsupported();
    }
    public void startActivityAsUser(Intent intent, UserHandle user) { throw unsupported(); }
    public void startActivityAsUser(Intent intent, Bundle options, UserHandle user) { throw unsupported(); }
    public int startActivitiesAsUser(Intent[] intents, Bundle options, UserHandle userHandle) {
        throw unsupported();
    }
    public ComponentName startServiceAsUser(Intent service, UserHandle user) { throw unsupported(); }
    public ComponentName startForegroundServiceAsUser(Intent service, UserHandle user) { throw unsupported(); }
}
