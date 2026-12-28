package com.stardust.autojs.core.plugin;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.DisplayMetrics;

import com.stardust.autojs.execution.ScriptUiDisplay;

import java.util.IdentityHashMap;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** One SDK package, one script execution. A service receives no arbitrary Intent or command channel. */
final class PluginDisplayServices implements AutoCloseable {
    private static final String PROTOCOL = "com.jdkshen.aijspro.vd.PROTOCOL";
    private static final String TARGET = "com.jdkshen.aijspro.vd.TARGET";
    private static final int OPEN_LAUNCHER = 1;

    private static final Executor OPEN = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> new Thread(r, "vd-plugin-launch"));

    private final Context host;
    private final ScriptUiDisplay display;
    private final String pkg;
    private final IdentityHashMap<ServiceConnection, Route> bindings = new IdentityHashMap<>();
    private volatile boolean closed;

    PluginDisplayServices(Context host, ScriptUiDisplay display, String pkg) {
        this.host = host;
        this.display = display;
        this.pkg = pkg;
    }

    // Older SDKs use either of the Context objects given to loadDefault(). Never
    // forward the original Intent, task flags or options to the Android default display.
    void openLegacy(Intent request, Bundle options) {
        if (closed) throw new IllegalStateException("VD_PLUGIN_RELEASED");
        if (request == null || (options != null && !options.isEmpty()) ||
                request.getData() != null || request.getType() != null || request.getClipData() != null ||
                request.getSelector() != null || request.getSourceBounds() != null ||
                (Build.VERSION.SDK_INT >= 29 && request.getIdentifier() != null) ||
                (request.getFlags() & ~(Intent.FLAG_ACTIVITY_NEW_TASK |
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) != 0) {
            throw PluginDisplayContext.unsupported();
        }
        ComponentName explicit = request.getComponent();
        String owner = request.getPackage();
        boolean main = Intent.ACTION_MAIN.equals(request.getAction());
        Bundle extras = request.getExtras();
        if ((extras != null && !extras.isEmpty()) || (owner != null && !pkg.equals(owner)) ||
                (explicit == null && (!main || !pkg.equals(owner) || !request.hasCategory(Intent.CATEGORY_LAUNCHER))) ||
                (!main && request.getAction() != null) ||
                (request.getCategories() != null && (request.getCategories().size() != 1 ||
                        !request.hasCategory(Intent.CATEGORY_LAUNCHER)))) {
            throw PluginDisplayContext.unsupported();
        }
        Intent launcher = host.getPackageManager().getLaunchIntentForPackage(pkg);
        ComponentName entry = launcher == null ? null : launcher.getComponent();
        if (entry == null || !pkg.equals(entry.getPackageName()) ||
                !launcher.hasCategory(Intent.CATEGORY_LAUNCHER) || (explicit != null && !entry.equals(explicit))) {
            throw PluginDisplayContext.unsupported();
        }
        display.checkAvailable(host);
        if (Looper.myLooper() != Looper.getMainLooper()) {
            openChecked(entry);
            return;
        }
        // Task enumeration and launch confirmation use IPC. Never wait on the UI
        // thread, queue a stale launch, or fall back to an unscoped startActivity.
        try {
            OPEN.execute(() -> {
                try { openChecked(entry); }
                catch (RuntimeException failed) { android.util.Log.w("VdPlugin", "Virtual launch rejected", failed); }
            });
        } catch (RejectedExecutionException busy) {
            throw new IllegalStateException("VD_PLUGIN_BUSY", busy);
        }
    }

    private void openChecked(ComponentName entry) {
        if (closed) throw new IllegalStateException("VD_PLUGIN_RELEASED");
        display.launchPluginEntry(host, entry);
    }

    @SuppressWarnings("deprecation")
    private ServiceInfo service(Intent intent) {
        if (closed) throw new IllegalStateException("VD_PLUGIN_RELEASED");
        display.checkAvailable(host);
        ComponentName component = intent.getComponent();
        if (component == null || !pkg.equals(component.getPackageName()) ||
                (intent.getPackage() != null && !pkg.equals(intent.getPackage())) ||
                intent.getSelector() != null || intent.hasExtra(TARGET)) {
            throw new IllegalArgumentException("VD_PLUGIN_INVALID_SERVICE");
        }
        try {
            ServiceInfo info = host.getPackageManager().getServiceInfo(component, PackageManager.GET_META_DATA);
            if (!info.enabled || !info.exported || !info.applicationInfo.enabled ||
                    (info.flags & ServiceInfo.FLAG_ISOLATED_PROCESS) != 0)
                throw new IllegalArgumentException("VD_PLUGIN_SERVICE_UNAVAILABLE");
            return info;
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IllegalArgumentException("VD_PLUGIN_SERVICE_UNAVAILABLE", missing);
        }
    }

    private final class Route {
        final AtomicBoolean live = new AtomicBoolean(true);
        final AtomicBoolean opening = new AtomicBoolean();
        final Intent intent;
        final int uid;

        Route(Intent request, boolean binding) {
            ServiceInfo info = service(request);
            uid = info.applicationInfo.uid;
            intent = new Intent(request);
            int protocol = info.metaData == null ? 0 : info.metaData.getInt(PROTOCOL, 0);
            // Preserve the legacy Binder contract, including Intent identity. Only
            // the opt-in protocol accepts per-run TARGET extras and launcher handles.
            if ((info.metaData == null || !info.metaData.containsKey(PROTOCOL)) && headless()) return;
            if (protocol != 1) throw new IllegalStateException("VD_PLUGIN_PROTOCOL_REQUIRED");
            // Extras alone are NOT part of Android's binding key. Never share a
            // worker's first onBind result between runs or two different displays.
            if (binding) {
                String key = UUID.randomUUID().toString();
                if (Build.VERSION.SDK_INT >= 29) intent.setIdentifier(key);
                else intent.addCategory(TARGET + "." + key);
            }
            DisplayMetrics metrics = display.metrics(host);
            Bundle target = new Bundle();
            target.putInt("version", 1);
            target.putInt("displayId", display.getId());
            target.putInt("width", metrics.widthPixels);
            target.putInt("height", metrics.heightPixels);
            target.putInt("dpi", metrics.densityDpi);
            target.putParcelable("launcher", new Messenger(new Handler(Looper.getMainLooper(), this::receive)));
            intent.putExtra(TARGET, target);
        }

        private boolean isLive() { return !closed && live.get(); }

        private boolean receive(Message message) {
            Messenger reply = message.replyTo;
            if (message.sendingUid != uid || reply == null) return true;
            if (message.what != OPEN_LAUNCHER || !isLive()) {
                answer(reply, isLive() ? "VD_PLUGIN_UNKNOWN_REQUEST" : "VD_PLUGIN_RELEASED");
            } else if (!opening.compareAndSet(false, true)) {
                answer(reply, "VD_PLUGIN_BUSY");
            } else {
                try {
                    OPEN.execute(() -> launch(reply));
                } catch (RejectedExecutionException busy) {
                    opening.set(false);
                    answer(reply, "VD_PLUGIN_BUSY");
                }
            }
            return true;
        }

        private void launch(Messenger reply) {
            String error = null;
            try {
                if (!isLive()) throw new IllegalStateException("VD_PLUGIN_RELEASED");
                display.checkAvailable(host);
                if (host.getPackageManager().getPackageUid(pkg, 0) != uid)
                    throw new IllegalStateException("VD_PLUGIN_PACKAGE_CHANGED");
                if (!isLive() || !display.launchPlugin(host, pkg))
                    throw new IllegalStateException("VD_PLUGIN_LAUNCH_FAILED");
                display.checkAvailable(host);
            } catch (Exception failure) {
                error = failure.getMessage();
                if (error == null || !error.matches("(?:ERR )?VD_[A-Z0-9_]+"))
                    error = "VD_PLUGIN_LAUNCH_FAILED";
            } finally {
                opening.set(false);
            }
            answer(reply, isLive() ? error : "VD_PLUGIN_RELEASED");
        }

        private void answer(Messenger reply, String error) {
            Bundle data = new Bundle();
            data.putInt("displayId", display.getId());
            data.putBoolean("ok", error == null);
            if (error != null) data.putString("error", error);
            Message response = Message.obtain(null, OPEN_LAUNCHER);
            response.setData(data);
            try { reply.send(response); } catch (RemoteException disconnected) { /* worker exited */ }
        }
    }

    @SuppressWarnings("deprecation")
    private boolean headless() {
        try {
            android.content.pm.ActivityInfo[] activities =
                    host.getPackageManager().getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities;
            return activities == null || activities.length == 0;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    interface Bind { boolean run(Context host, Intent intent); }

    synchronized boolean bind(Intent request, ServiceConnection connection, Bind binder) {
        if (connection == null || bindings.containsKey(connection))
            throw new IllegalArgumentException("VD_PLUGIN_DUPLICATE_BINDING");
        Route route = new Route(request, true);
        boolean bound = false;
        try {
            // The host is the actual client, never the package context used to load SDK classes.
            bound = binder.run(host, route.intent);
            if (bound) bindings.put(connection, route);
            return bound;
        } finally {
            if (!bound) {
                route.live.set(false);
                try { host.unbindService(connection); } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    synchronized void unbind(ServiceConnection connection) {
        Route route = bindings.remove(connection);
        if (route == null) throw new IllegalArgumentException("VD_PLUGIN_NOT_BOUND");
        route.live.set(false);
        host.unbindService(connection);
    }

    synchronized ComponentName start(Intent request, boolean foreground) {
        Route route = new Route(request, false);
        ComponentName result = foreground ? host.startForegroundService(route.intent) : host.startService(route.intent);
        if (result == null) route.live.set(false);
        return result;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        for (Route route : bindings.values()) route.live.set(false);
        for (ServiceConnection c : bindings.keySet()) {
            try { host.unbindService(c); }
            catch (RuntimeException error) { android.util.Log.w("VdPlugin", "Unbind failed", error); }
        }
        bindings.clear();
        // Never stop a package-wide service or a task that another script may still use.
    }
}
