package com.jdkshen.aijspro.privilege;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.util.Log;
import com.jdkshen.aijspro.adbkeepalive.KeepAliveMode;
import com.jdkshen.aijspro.adbkeepalive.ReconnectPlan;
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Application-process coordinator shared by Rhino, QuickJS and Node.js. Never holds a
 * script, command, activity or pairing secret. No activation on boot or status reads. */
public final class InternalAdbKeepAlive {
    private static final String TAG = "InternalAdbKeepAlive";
    private static final String MODE = "keepAliveMode";
    private static final Object MODE_LOCK = new Object();
    private static final ScheduledThreadPoolExecutor SERIAL = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "adb-keepalive");
        thread.setDaemon(true);
        return thread;
    });
    private static final ReconnectPlan RETRIES = new ReconnectPlan();
    private static final AtomicLong EPOCH = new AtomicLong();
    private static volatile KeepAliveMode saved;
    // The notification callback runs on the main thread. Do not restart it while
    // the worker is still handling the user's stop request.
    private static volatile boolean ending;
    private static volatile boolean scripts;
    private static volatile String problem = "";
    private static volatile String retryNote = "";
    private static WifiWatch watch; // SERIAL only

    private InternalAdbKeepAlive() {}

    static KeepAliveMode preference(Context app) {
        KeepAliveMode value = saved;
        if (value != null) return value;
        if (Build.VERSION.SDK_INT < 30 || !app.getSystemService(android.os.UserManager.class).isUserUnlocked())
            return KeepAliveMode.ECO;
        return KeepAliveMode.restore(app.getSharedPreferences("internal-adb", 0).getString(MODE, ""));
    }

    static KeepAliveMode mode(Context app) {
        return preference(app).effective(AdbKeepAliveService.running());
    }

    static void describe(Context app, JSONObject state) throws Exception {
        KeepAliveMode selected = preference(app);
        KeepAliveMode value = selected.effective(AdbKeepAliveService.running());
        String message = problem;
        if (message.isEmpty() && selected != value)
            message = "已保留持续保活选择，暂按省电模式运行。可点「恢复持续保活」重试";
        if (message.isEmpty()) message = retryNote;
        if (message.isEmpty() && value == KeepAliveMode.CONTINUOUS)
            message = state.optBoolean("active") ? "持续保活中，可通过通知结束" : "保活通知已开启，内置 ADB 尚未连接";
        if (message.isEmpty() && value == KeepAliveMode.SMART && scripts && state.optBoolean("active"))
            message = "脚本运行中，结束后开始计算空闲时间";
        state.put(MODE, selected.id).put("effectiveKeepAliveMode", value.id)
                .put("idleTimeoutMs", value.idleMillis).put("keepAliveStatus", message);
    }

    /** Called only for an explicit local UI change, on a worker thread. */
    static void select(Context app, String id) throws Exception {
        KeepAliveMode target = KeepAliveMode.parse(id);
        synchronized (MODE_LOCK) {
            if (!InternalAdbBroker.isSelected(app)) throw new IllegalStateException("请先选择内置 ADB");
            if (target == KeepAliveMode.CONTINUOUS && ending)
                throw new IllegalStateException("正在结束保活，请稍后重试");
            applySelection(app, target);
        }
        if (target == KeepAliveMode.CONTINUOUS) connectIfContinuous(app);
    }

    /** Restore a visible session for local use or an opted-in package update. */
    static void restoreForUse(Context app) {
        synchronized (MODE_LOCK) {
            if (ending || preference(app) != KeepAliveMode.CONTINUOUS || AdbKeepAliveService.running()) return;
            try {
                if (InternalAdbBroker.isSelected(app)) applySelection(app, KeepAliveMode.CONTINUOUS);
            } catch (Exception failure) {
                problem = "暂按省电模式运行。请打开应用并检查通知权限，再点「恢复持续保活」重试";
                Log.w(TAG, "恢复内置 ADB 保活失败", failure);
            }
        }
    }

    // MODE_LOCK serializes local changes, broker callbacks and foreground restoration.
    private static void applySelection(Context app, KeepAliveMode target) throws Exception {
        KeepAliveMode old = preference(app);
        if (target == old && old.effective(AdbKeepAliveService.running()) == target) return;
        if (target == KeepAliveMode.CONTINUOUS) AdbKeepAliveService.startChecked(app);
        try {
            InternalAdbBroker.applyKeepAlive(app, target.id, scripts);
            if (target != old) save(app, target, old);
            problem = "";
        } catch (Exception failure) {
            if (target == KeepAliveMode.CONTINUOUS) AdbKeepAliveService.stop(app);
            applyCurrent(app);
            throw failure;
        }
        if (target != KeepAliveMode.CONTINUOUS && old == KeepAliveMode.CONTINUOUS)
            AdbKeepAliveService.stop(app);
    }

    private static void save(Context app, KeepAliveMode target, KeepAliveMode old) {
        android.content.SharedPreferences prefs = app.getSharedPreferences("internal-adb", 0);
        if (!prefs.edit().putString(MODE, target.id).commit()) {
            // SharedPreferences changes the in-memory value even on a failed commit.
            saved = old;
            prefs.edit().putString(MODE, old.id).apply();
            throw new IllegalStateException("未能保存保活模式");
        }
        saved = target;
    }

    static void connectIfContinuous(Context app) {
        if (mode(app) != KeepAliveMode.CONTINUOUS) return;
        long epoch = EPOCH.get();
        SERIAL.execute(() -> {
            if (epoch == EPOCH.get() && mode(app) == KeepAliveMode.CONTINUOUS)
                InternalAdbController.retryIfAllowed(app, epoch);
        });
    }

    /** Stopping the backend or changing routes ends the session but keeps the choice. */
    static void stopped(Context app) {
        resetRetries(app);
        synchronized (MODE_LOCK) {
            if (AdbKeepAliveService.running()) {
                AdbKeepAliveService.stop(app);
                applyCurrent(app);
            }
            problem = "";
        }
    }

    static void stopFromNotification(Context app) { endSession(app, false); }
    static void notificationLost(Context app) { endSession(app, true); }

    private static void endSession(Context context, boolean lost) {
        Context app = context.getApplicationContext();
        ending = true;
        SERIAL.execute(() -> {
            try {
                InternalAdbController.endContinuous(app, lost);
            } catch (RuntimeException error) {
                Log.w(TAG, "结束保活失败", error);
            } finally {
                ending = false;
            }
        });
    }

    /** A deliberate notification stop clears the preference. System loss only suspends it. */
    static void notificationEnded(Context app, KeepAliveMode next) {
        synchronized (MODE_LOCK) {
            if (AdbKeepAliveService.running() || preference(app) != KeepAliveMode.CONTINUOUS) return;
            resetRetries(app);
            if (next == KeepAliveMode.CONTINUOUS) {
                problem = "常驻通知不可用，暂按省电模式运行。已保留原设置，恢复通知后可重试";
            } else {
                saved = next;
                problem = app.getSharedPreferences("internal-adb", 0).edit().putString(MODE, saved.id).commit()
                        ? "" : "已结束持续保活，但未能保存省电模式";
            }
            applyCurrent(app);
        }
    }

    public static void scriptChanged(Context context, boolean active) {
        scripts = active;
        if (Build.VERSION.SDK_INT < 30) return;
        Context app = context.getApplicationContext();
        SERIAL.execute(() -> {
            synchronized (MODE_LOCK) {
                if (mode(app) == KeepAliveMode.SMART) applyCurrent(app);
            }
        });
    }

    private static void applyCurrent(Context app) {
        try {
            InternalAdbBroker.applyKeepAlive(app, mode(app).id, scripts);
        } catch (Exception problem) {
            Log.w(TAG, "当前 ADB 会话未接受保活设置", problem);
        }
    }

    static void brokerChanged(Context app, boolean attached) {
        if (!attached) {
            failed(app, EPOCH.get());
            return;
        }
        // Invalidate an outstanding timer before queuing work. A second death may
        // be delivered immediately after this callback, before SERIAL runs.
        resetRetries(app);
        SERIAL.execute(() -> {
            synchronized (MODE_LOCK) { applyCurrent(app); }
        });
    }

    static long epoch() { return EPOCH.get(); }

    static void resetRetries(Context app) {
        long id = EPOCH.incrementAndGet();
        RETRIES.reset();
        retryNote = "";
        SERIAL.execute(() -> { if (id == EPOCH.get()) unwatch(app); });
    }

    static void failed(Context app, long epoch) {
        SERIAL.execute(() -> {
            if (epoch != EPOCH.get()) return;
            if (!InternalAdbController.retryEligible(app)) {
                if (epoch == EPOCH.get()) resetRetries(app);
                return;
            }
            ReconnectPlan.Ticket ticket = RETRIES.failed();
            if (ticket == null) {
                if (RETRIES.exhausted()) {
                    unwatch(app);
                    retryNote = "已尝试重连 4 次，下次使用时再试";
                }
                return;
            }
            watchWifi(app, epoch);
            schedule(app, epoch, ticket);
        });
    }

    private static void schedule(Context app, long epoch, ReconnectPlan.Ticket ticket) {
        if (ticket == null || epoch != EPOCH.get()) return;
        retryNote = "等待第 " + ticket.attempt + " 次重连";
        SERIAL.schedule(() -> {
            if (epoch != EPOCH.get() || !RETRIES.begin(ticket)) return;
            retryNote = "正在进行第 " + ticket.attempt + " 次重连";
            if (!InternalAdbController.retryIfAllowed(app, epoch) && epoch == EPOCH.get())
                resetRetries(app);
        }, ticket.delayMillis, TimeUnit.MILLISECONDS);
    }

    // Observe Wi-Fi only while retrying. No polling, permanent wake lock or network requests.
    private static void watchWifi(Context app, long epoch) {
        if (watch != null && watch.epoch == epoch) return;
        unwatch(app);
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        try {
            WifiWatch callback = new WifiWatch(app, epoch, manager);
            manager.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback);
            watch = callback;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Wi-Fi 监听不可用，保留定时重试");
        }
    }

    private static void unwatch(Context app) {
        WifiWatch old = watch;
        watch = null;
        if (old == null) return;
        try { app.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(old); }
        catch (RuntimeException ignored) { /* callback already gone */ }
    }

    private static final class WifiWatch extends ConnectivityManager.NetworkCallback {
        final Context context;
        final long epoch;
        Network previous;
        WifiWatch(Context context, long epoch, ConnectivityManager cm) {
            this.context = context;
            this.epoch = epoch;
            previous = cm.getActiveNetwork();
        }
        @Override public void onAvailable(Network network) {
            SERIAL.execute(() -> {
                if (watch != this || epoch != EPOCH.get() || network.equals(previous)) return;
                previous = network;
                schedule(context, epoch, RETRIES.wifiReturned());
            });
        }
        @Override public void onLost(Network network) {
            SERIAL.execute(() -> { if (network.equals(previous)) previous = null; });
        }
    }
}
