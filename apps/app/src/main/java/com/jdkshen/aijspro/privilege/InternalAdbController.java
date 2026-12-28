package com.jdkshen.aijspro.privilege;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;
import com.jdkshen.aijspro.adbkeepalive.KeepAliveMode;
import com.jdkshen.aijspro.external.HostProcess;
import com.jdkshen.aijspro.privilege.InternalAdbReconnectPolicy.Restore;
import com.jdkshen.aijspro.privilege.InternalAdbReconnectPolicy.Trigger;
import com.jdkshen.aijspro.vd.VdHost;
import com.stardust.autojs.components.ComponentAutoProvisioner;
import com.stardust.autojs.components.ComponentDescriptor;
import com.stardust.autojs.components.ComponentRegistry;
import com.stardust.autojs.components.ComponentRuntime;
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.os.Handler;
import android.os.Looper;

/** App-owned wireless ADB control. Pairing secrets are accepted only by the local UI. */
public final class InternalAdbController {
    public static final String COMPONENT_ID = "privilege-adb";
    private static final String ENTRY = "com.jdkshen.aijspro.privilege.component.AdbComponent";
    private static final Object LOCK = new Object();
    // Route changes can call a remote binder. Never hold the NSD/UI monitor across them.
    private static final Object ROUTE = new Object();
    private static final ExecutorService RECOVERY = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "internal-adb-reconnect"); t.setDaemon(true); return t;
    });
    private static final AtomicReference<Recovery> RECOVERY_OWNER = new AtomicReference<>();
    private static final InternalAdbReconnectPolicy.UpdateRetry UPDATE_RETRY =
            new InternalAdbReconnectPolicy.UpdateRetry();
    private static final class Recovery {
        final Trigger trigger;
        Recovery(Trigger trigger) { this.trigger = trigger; }
        boolean allowed(Context app) {
            return RECOVERY_OWNER.get() == this && autoEnabled(app)
                    && trigger.allowed(InternalAdbKeepAlive.preference(app), AdbKeepAliveService.running());
        }
    }
    private static volatile boolean connecting;
    private static volatile String recoveryStatus = "";
    private static long recoveryDeadline;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "internal-adb-control"); t.setDaemon(true); return t;
    });
    private static final Map<String, JSONObject> SERVICES = new LinkedHashMap<>();
    private static final ArrayList<NsdManager.DiscoveryListener> LISTENERS = new ArrayList<>();
    private static final Handler DISCOVERY_MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService DISCOVERY_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "internal-adb-discovery"); t.setDaemon(true); return t;
    });
    private static final AtomicBoolean NETWORK_REFRESH = new AtomicBoolean();
    private static final InternalAdbPairingPolicy.ResolveQueue<Resolution> RESOLVES = new InternalAdbPairingPolicy.ResolveQueue<>();
    private static final Map<String, NsdServiceInfo> DISCOVERED = new LinkedHashMap<>();
    private static volatile InternalAdbNetworkInfo networkInfo = InternalAdbNetworkInfo.empty();
    private static volatile long networkReadAt;
    private static NsdManager discoveryManager;
    private static WifiManager.MulticastLock multicast;
    private static Object scanOwner, assistantOwner;
    private static Runnable assistantChanged;
    private static long pageDeadline, assistantDeadline, scanStarted;
    private static boolean discovering;
    private static String discoveryError = "", networkError = "";
    private static int receivedCount, resolvedCount, nonLocalCount, offlineCount, failureCount;
    private static long resolveRevision;
    private static volatile String operation = "idle", lastError = "", lastResult = "";
    private static volatile String operationId = "";
    private static volatile String operationOutcome = "idle";
    private static volatile boolean busy;
    private static long scanGeneration;
    private InternalAdbController() { }

    public static JSONObject call(Context context, JSONObject args, boolean localUi) throws Exception {
        Context app = context.getApplicationContext();
        String action = args.optString("action", "state");
        if ("state".equals(action)) return response(app, localUi);
        if ("discover".equals(action)) { discover(app); return response(app, localUi); }
        if ("install".equals(action)) {
            ComponentAutoProvisioner.ensureAsync(app, COMPONENT_ID, "internal-adb-settings");
            return response(app, localUi);
        }
        if ("keepAliveMode".equals(action) || "pcDirect".equals(action)) {
            if (!localUi) throw new SecurityException("仅本机可更改保活和终端启动设置");
            if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("内置 ADB 需要 Android 11 或更高版本");
            synchronized (ROUTE) {
                if ("pcDirect".equals(action)) {
                    if (!(args.opt("enabled") instanceof Boolean)) throw new IllegalArgumentException("enabled 必须为布尔值");
                    if (args.getBoolean("enabled") && (!(context instanceof android.app.Activity)
                            || !((android.app.Activity) context).hasWindowFocus()))
                        throw new IllegalStateException("请在前台开启终端直接启动");
                    InternalAdbBroker.setPcDirect(app, args.getBoolean("enabled"));
                } else {
                    if (busy || InternalAdbPairingService.status(app).optBoolean("active"))
                        throw new IllegalStateException("请等待当前启动或配对操作结束");
                    InternalAdbKeepAlive.select(app, args.optString("mode", ""));
                    UPDATE_RETRY.clear();
                }
            }
            return response(app, true);
        }
        if ("autoReconnect".equals(action)) {
            if (!localUi) throw new SecurityException("只能在本机设置内置 ADB 自动重连");
            if (!(args.opt("enabled") instanceof Boolean)) throw new IllegalArgumentException("enabled 必须为布尔值");
            boolean enabled = args.getBoolean("enabled");
            synchronized (ROUTE) {
                if (enabled) {
                    if (Build.VERSION.SDK_INT < 30 || !preferences(app).getBoolean("paired", false) ||
                            !InternalAdbBroker.isSelected(app) || ComponentRegistry.activeOrNull(app, COMPONENT_ID) == null)
                        throw new IllegalStateException("请先安装内置 ADB 组件、完成配对并选择内置 ADB");
                    saveAuto(app, true);
                    InternalAdbKeepAlive.restoreForUse(app);
                    InternalAdbKeepAlive.connectIfContinuous(app);
                } else saveAuto(app, false);
            }
            return response(app, localUi);
        }
        if ("stop".equals(action)) {
            synchronized (ROUTE) {
                if (busy) throw new IllegalStateException("操作进行中，请等待配对或启动结束后再停止");
                Runnable stop = () -> { saveAuto(app, false); InternalAdbBroker.stop(app); InternalAdbKeepAlive.stopped(app); };
                if (InternalAdbBroker.isSelected(app)) VdHost.withBackendChange(false, stop);
                else stop.run();
            }
            lastResult = InternalAdbBroker.status(app).optBoolean("stopping") ? "已请求停止服务，正在确认进程退出" : "服务已停止";
            return response(app, localUi);
        }
        if ("select".equals(action)) {
            String provider = args.optString("provider", "");
            if (!"internal-adb".equals(provider) && !"shizuku".equals(provider))
                throw new IllegalArgumentException("provider 必须是 internal-adb 或 shizuku");
            boolean internal = "internal-adb".equals(provider);
            synchronized (ROUTE) {
                if (busy) throw new IllegalStateException("操作进行中，请等待配对或启动结束后再切换");
                VdHost.withBackendChange(internal, () -> {
                    if (!internal) saveAuto(app, false);
                    InternalAdbBroker.setSelected(app, internal);
                    if (!internal) InternalAdbKeepAlive.stopped(app);
                });
                if (internal && localUi) InternalAdbKeepAlive.restoreForUse(app);
            }
            return response(app, localUi);
        }
        if (!"pair".equals(action) && !"activate".equals(action))
            throw new IllegalArgumentException("未知的内置 ADB 操作");
        if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("无线配对需要 Android 11 及以上");
        if ("pair".equals(action) && !localUi)
            throw new SecurityException("配对码只允许在本机界面输入，MCP 不接收配对码");
        if (!localUi && args.has("code")) throw new SecurityException("MCP 不接收配对码");
        String requestedHost = args.optString("host", "127.0.0.1").trim();
        requireLocalHost(requestedHost);
        final String host = requestedHost;
        int port = args.optInt("port", 0);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("请输入 1–65535 的端口号");
        final String code = args.optString("code", "").trim();
        if ("pair".equals(action) && !code.matches("[0-9]{6}"))
            throw new IllegalArgumentException("请输入系统显示的六位配对码");
        final String admittedId;
        synchronized (ROUTE) {
            if (busy) throw new IllegalStateException("已有配对或启动操作进行中");
            if (connecting) throw new IllegalStateException("内置 ADB 正在自动重连，请稍后重试");
            cancelReconnect(RECOVERY_OWNER.get());
            InternalAdbKeepAlive.resetRetries(app);
            if ("activate".equals(action)) {
                VdHost.withBackendChange(true, () -> InternalAdbBroker.setSelected(app, true));
                if (localUi) InternalAdbKeepAlive.restoreForUse(app);
            }
            admittedId = java.util.UUID.randomUUID().toString();
            operationId = admittedId;
            operationOutcome = "running";
            busy = true; operation = action; lastError = ""; lastResult = "";
        }
        WORKER.execute(() -> {
            try {
                if ("pair".equals(action)) {
                    invoke(app, "pair", host, port, code, 20000);
                    app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply();
                    lastResult = "配对成功，请填写无线调试主页的连接端口并启动";
                } else {
                    JSONObject result = InternalAdbBroker.activateSelected(app, (command, timeout) -> {
                        invoke(app, "shell", host, port, command, (int) Math.min(timeout, 20000));
                    }, 25000);
                    if (!result.optBoolean("available", false)) throw new IllegalStateException("服务未完成 UID 2000 握手");
                    app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).edit()
                            .putString("host", requestedHost).putInt("port", port).apply();
                    lastResult = "内置 ADB 服务已启动（shell UID 2000）";
                }
                operationOutcome = "succeeded";
            } catch (Throwable error) {
                // Never forward component/native errors: they may include the command or pairing secret.
                lastError = "pair".equals(action) ? "配对失败，请检查配对码、配对端口和无线调试状态" :
                        "启动失败，请确认已配对，且填写的是无线调试主页的连接端口";
                operationOutcome = "failed";
            } finally { synchronized (ROUTE) { operation = "idle"; busy = false; } }
        });
        return response(app, localUi).put("acceptedOperationId", admittedId);
    }

    public static JSONObject state(Context app) throws Exception {
        JSONObject out = new JSONObject(InternalAdbBroker.status(app).toString());
        ComponentDescriptor component = ComponentRegistry.activeOrNull(app, COMPONENT_ID);
        boolean auto = autoEnabled(app);
        out.put("componentId", COMPONENT_ID).put("componentInstalled", component != null)
                .put("componentVersion", component == null ? "" : component.version())
                .put("wirelessSupported", Build.VERSION.SDK_INT >= 30)
                .put("busy", busy).put("operation", operation).put("operationError", lastError)
                .put("autoReconnect", auto)
                .put("operationId", operationId)
                .put("operationOutcome", operationOutcome)
                .put("operationResult", lastResult)
                .put("paired", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getBoolean("paired", false))
                .put("host", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getString("host", "127.0.0.1"))
                .put("port", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getInt("port", 0));
        InternalAdbKeepAlive.describe(app, out);
        out.put("reconnectStatus", InternalAdbReconnectPolicy.status(out, recoveryStatus));
        JSONObject discovered = discoveryState(app);
        for (String key : new String[]{"deviceIp", "localAddresses", "pairPort", "connectPort", "discovery", "services"})
            out.put(key, discovered.get(key));
        return out.put("pairingAssistant", InternalAdbPairingService.status(app));
    }

    private static SharedPreferences preferences(Context app) {
        return app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE);
    }

    static boolean autoEnabled(Context app) {
        return Build.VERSION.SDK_INT >= 30 && app.getSystemService(UserManager.class).isUserUnlocked()
                && preferences(app).getBoolean("autoReconnect", false);
    }

    private static void saveAuto(Context app, boolean enabled) {
        UPDATE_RETRY.clear();
        if (!preferences(app).edit().putBoolean("autoReconnect", enabled).commit())
            throw new IllegalStateException("未能保存自动重连开关");
        if (!enabled) {
            cancelReconnect(RECOVERY_OWNER.get());
            InternalAdbKeepAlive.resetRetries(app);
        }
        recoveryStatus = "";
    }

    /** A cold start and package replacement share one notification-backed recovery.
     * Boot, process startup and status reads never initiate this work. */
    public static void onHostVisible(Context context) {
        if (Build.VERSION.SDK_INT < 30) return;
        hostVisible = true;
        restoreSession(context, false, null);
    }

    public static void onAppUpdated(Context context, Runnable finished) {
        restoreSession(context, true, finished);
    }

    private static volatile boolean hostVisible;
    public static void onHostHidden() { hostVisible = false; }

    private static void restoreSession(Context context, boolean updated, Runnable finished) {
        Context app = context.getApplicationContext();
        Runnable restore = () -> {
            try {
                restoreSessionOnWorker(app, updated);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("InternalAdbController", "本次未恢复内置 ADB，保留原设置", unavailable);
            } finally {
                if (finished != null) finished.run();
            }
        };
        if (updated) {
            // A broadcast must not queue behind a 25 s manual activation on WORKER.
            new Thread(restore, "internal-adb-updated").start();
        } else WORKER.execute(restore);
    }

    private static void restoreSessionOnWorker(Context app, boolean updated) {
        if (Build.VERSION.SDK_INT < 30 || busy) return;
        synchronized (ROUTE) {
            KeepAliveMode preference = InternalAdbKeepAlive.preference(app);
            long epoch = InternalAdbKeepAlive.epoch();
            boolean foregroundRetry = !updated && hostVisible && UPDATE_RETRY.pending(epoch);
            if (preference != KeepAliveMode.CONTINUOUS || (AdbKeepAliveService.running() && !foregroundRetry)) return;
            JSONObject state = InternalAdbBroker.status(app);
            if (state.optBoolean("terminalUpdateCandidate") && !state.optBoolean("active")
                    && !state.optBoolean("starting") && !state.optBoolean("stopping")
                    && RECOVERY_OWNER.get() == null && !InternalAdbPairingService.status(app).optBoolean("active")) {
                // Only MY_PACKAGE_REPLACED opens the one-use window. If the Activity
                // wins the startup race, leave the terminal session to that receiver.
                if (!updated) return;
                InternalAdbKeepAlive.restoreForUse(app);
                if (AdbKeepAliveService.running() && epoch == InternalAdbKeepAlive.epoch()
                        && InternalAdbBroker.acceptTerminalUpdate(app)) {
                    finishTerminalUpdate(app, epoch, false);
                    return;
                }
            }
            Restore action = InternalAdbReconnectPolicy.restore(preference, updated, hostVisible,
                    AdbKeepAliveService.running() && !foregroundRetry, busy || RECOVERY_OWNER.get() != null
                            || InternalAdbPairingService.status(app).optBoolean("active"), state);
            if (action == Restore.NONE) return;
            InternalAdbKeepAlive.restoreForUse(app);
            // startChecked waits for the actual notification with its stop action.
            // Re-read the provider because an explicit request can win during this wait.
            if (action == Restore.CONNECT && (updated || hostVisible) && AdbKeepAliveService.running()
                    && epoch == InternalAdbKeepAlive.epoch() && retryEligible(app)
                    && (!foregroundRetry || UPDATE_RETRY.take(epoch))) {
                beginRecovery(app, updated ? Trigger.UPDATE : Trigger.RESTORE, epoch);
            }
        }
    }

    private static void finishTerminalUpdate(Context app, long epoch, boolean attaching) {
        // Time out even if the previous owner disappeared between update and
        // delivery. A live attachment, explicit stop or route change bumps epoch.
        DISCOVERY_MAIN.postDelayed(() -> WORKER.execute(() -> {
            synchronized (ROUTE) {
                if (epoch != InternalAdbKeepAlive.epoch() || busy || !AdbKeepAliveService.running()) return;
                JSONObject state = InternalAdbBroker.status(app);
                if (state.optBoolean("active") || state.optBoolean("stopping")) return;
                if (state.optBoolean("starting")) {
                    if (!attaching) finishTerminalUpdate(app, epoch, true);
                } else if (retryEligible(app)) {
                    beginRecovery(app, Trigger.UPDATE, epoch);
                } else {
                    InternalAdbKeepAlive.stopped(app);
                }
            }
        }), 500 + (attaching ? InternalAdbBroker.TERMINAL_ATTACH_TIMEOUT_MS
                : InternalAdbBroker.TERMINAL_UPDATE_WINDOW_MS));
    }

    static void endContinuous(Context app, boolean lost) {
        synchronized (ROUTE) {
            if (AdbKeepAliveService.running() || InternalAdbKeepAlive.preference(app) != KeepAliveMode.CONTINUOUS) return;
            KeepAliveMode next = InternalAdbReconnectPolicy.preferenceAfterNotification(lost);
            try {
                if (next == KeepAliveMode.CONTINUOUS) {
                    Recovery owner = RECOVERY_OWNER.get();
                    if (owner != null && owner.trigger != Trigger.DEMAND) cancelReconnect(owner);
                } else saveAuto(app, false);
            } finally {
                InternalAdbKeepAlive.notificationEnded(app, next);
            }
        }
    }

    private static JSONObject response(Context app, boolean localUi) throws Exception {
        JSONObject result = state(app);
        if (localUi && Build.VERSION.SDK_INT >= 30 && app.getApplicationInfo().uid >= 10000 &&
                app.getApplicationInfo().uid <= 19999 &&
                "com.jdkshen.aijspro".equals(app.getPackageName())) {
            result.put("pcActivation", InternalAdbBroker.pcState(app));
        }
        return result;
    }

    private static boolean enabled(Context app) {
        return autoEnabled(app) && preferences(app).getBoolean("paired", false)
                && ComponentRegistry.activeOrNull(app, COMPONENT_ID) != null;
    }

    /** One provider in the main process serves requests from every script engine. */
    public static void installDemandHandler() {
        InternalAdbBroker.installDemandHandler(new InternalAdbBroker.DemandHandler() {
            @Override public boolean enabled(Context app) { return InternalAdbController.enabled(app); }
            @Override public boolean connecting() { return RECOVERY_OWNER.get() != null; }
            @Override public String detail() { return recoveryStatus; }
            @Override public long idleMillis(Context app) { return InternalAdbKeepAlive.mode(app).idleMillis; }
            @Override public boolean terminalUpdateAllowed(Context app) {
                return AdbKeepAliveService.running() && InternalAdbKeepAlive.mode(app) == KeepAliveMode.CONTINUOUS;
            }
            @Override public void brokerChanged(Context app, boolean active) {
                if (active) UPDATE_RETRY.clear();
                InternalAdbKeepAlive.brokerChanged(app, active);
                if (active && hostVisible) restoreSession(app, false, null);
            }
            @Override public boolean request(Context app) {
                if (connecting()) return true;
                if (!enabled(app) || busy) return false;
                return beginRecovery(app, Trigger.DEMAND, InternalAdbKeepAlive.epoch());
            }
        });
    }

    static boolean retryEligible(Context app) {
        try {
            if (!Trigger.RETRY.allowed(InternalAdbKeepAlive.preference(app), AdbKeepAliveService.running())) return false;
            if (busy || !enabled(app) || InternalAdbPairingService.status(app).optBoolean("active")) return false;
            JSONObject state = InternalAdbBroker.status(app);
            return state.optBoolean("selected") && !state.optBoolean("active") &&
                    !state.optBoolean("starting") && !state.optBoolean("stopping");
        } catch (Exception unavailable) { return false; }
    }

    static boolean retryIfAllowed(Context app, long epoch) {
        return epoch == InternalAdbKeepAlive.epoch() && retryEligible(app) && beginRecovery(app, Trigger.RETRY, epoch);
    }

    private static boolean beginRecovery(Context app, Trigger trigger, long expectedEpoch) {
        if (busy || !app.getPackageName().equals(HostProcess.name())) return false;
        Recovery owner = new Recovery(trigger);
        if (!RECOVERY_OWNER.compareAndSet(null, owner)) return true;
        if (expectedEpoch != InternalAdbKeepAlive.epoch() || !owner.allowed(app)) {
            RECOVERY_OWNER.compareAndSet(owner, null);
            return false;
        }
        if (trigger == Trigger.DEMAND) {
            UPDATE_RETRY.clear();
            InternalAdbKeepAlive.resetRetries(app);
        }
        long epoch = InternalAdbKeepAlive.epoch();
        RECOVERY.execute(() -> {
            boolean retryable = false;
            try {
                retryable = reconnect(app, owner);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                if (RECOVERY_OWNER.get() == owner) {
                    recoveryStatus = "重连失败，请检查无线调试和配对状态";
                    retryable = true;
                }
            } finally {
                synchronized (LOCK) { recoveryDeadline = 0; }
                DISCOVERY_MAIN.post(InternalAdbController::expireDiscovery);
                connecting = false;
                if (RECOVERY_OWNER.compareAndSet(owner, null) && epoch == InternalAdbKeepAlive.epoch()) {
                    if (retryable && trigger == Trigger.UPDATE) {
                        UPDATE_RETRY.failed(epoch);
                        if (hostVisible) restoreSession(app, false, null);
                    } else if (retryable && trigger.retryAfterFailure()) InternalAdbKeepAlive.failed(app, epoch);
                    else InternalAdbKeepAlive.resetRetries(app);
                }
            }
        });
        return true;
    }

    private static void cancelReconnect(Recovery owner) {
        synchronized (LOCK) {
            if (owner != null && RECOVERY_OWNER.compareAndSet(owner, null)) {
                recoveryStatus = "";
                LOCK.notifyAll();
            }
        }
    }

    private static boolean admitted(Context app, Recovery owner) {
        if (!owner.allowed(app)) return false;
        JSONObject state = InternalAdbBroker.status(app);
        return InternalAdbReconnectPolicy.eligible(preferences(app).getBoolean("autoReconnect", false),
                preferences(app).getBoolean("paired", false), state.optBoolean("selected"), state.optBoolean("active"),
                state.optBoolean("starting"), state.optBoolean("stopping"), busy,
                app.getSystemService(UserManager.class).isUserUnlocked());
    }

    private static boolean reconnect(Context app, Recovery owner) throws Exception {
        if (!admitted(app, owner)) return false;
        if (ComponentRegistry.activeOrNull(app, COMPONENT_ID) == null) {
            recoveryStatus = "请安装内置 ADB 组件";
            return false;
        }
        if (InternalAdbPairingService.status(app).optBoolean("active")) {
            recoveryStatus = "请先完成当前配对操作";
            return false;
        }
        recoveryStatus = "正在发现本机无线调试服务";
        int port = awaitConnectPort(app, owner);
        if (!admitted(app, owner)) return false;
        if (port == 0) {
            recoveryStatus = "未发现唯一的本机连接端口，请检查 Wi-Fi 和无线调试";
            return true;
        }
        connecting = true;
        recoveryStatus = "正在重连内置 ADB";
        AtomicBoolean needsPairing = new AtomicBoolean();
        JSONObject result = InternalAdbBroker.activateSelected(app, (command, timeout) -> {
            if (!owner.allowed(app) || !InternalAdbBroker.isSelected(app) ||
                    liveConnectPort() != port) throw new IllegalStateException("本机连接已变化");
            try {
                invoke(app, "shell", "127.0.0.1", port, command, (int) Math.min(timeout, 15_000));
            } catch (PairingRequired error) {
                needsPairing.set(true);
                throw error;
            }
        }, 20_000);
        // A route change may be waiting for the display request that initiated
        // this reconnect. Completion must not wait for ROUTE or display locks.
        synchronized (LOCK) {
            if (RECOVERY_OWNER.get() != owner) return false;
            if (result.optBoolean("available")) {
                preferences(app).edit().putString("host", "127.0.0.1").putInt("port", port).apply();
                recoveryStatus = "";
                return false;
            }
            recoveryStatus = needsPairing.get() ? "配对已失效，请在本机重新配对" : "重连失败，请检查无线调试和配对状态";
            return !needsPairing.get();
        }
    }

    // Only resolved, local _adb-tls-connect endpoints. Never use a saved port,
    // a pairing endpoint or the advertised LAN address for this check.
    private static void checkLoopback(int port) throws java.io.IOException {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 400);
        }
    }

    // The settings page can keep discovery alive while adbd rotates its port.
    // Do the I/O off the main thread and never remove a replacement record.
    private static void recheckConnections(int exceptPort) {
        Map<String, JSONObject> snapshot;
        synchronized (LOCK) {
            if (!discovering || SERVICES.isEmpty()) return;
            snapshot = new LinkedHashMap<>(SERVICES);
        }
        for (Map.Entry<String, JSONObject> e : snapshot.entrySet()) {
            JSONObject row = e.getValue();
            int port = row.optInt("port");
            if (port == exceptPort || !"connect".equals(row.optString("kind")) ||
                    !InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.CONNECT, port, InternalAdbController::checkLoopback)) continue;
            synchronized (LOCK) {
                if (SERVICES.get(e.getKey()) != row) continue;
                SERVICES.remove(e.getKey());
                DISCOVERED.remove(e.getKey());
                offlineCount++;
            }
            changed();
        }
    }

    private static int awaitConnectPort(Context app, Object owner) throws InterruptedException {
        recheckConnections(0);
        long end = SystemClock.elapsedRealtime() + InternalAdbReconnectPolicy.SCAN_MS;
        synchronized (LOCK) {
            recoveryDeadline = end;
            DISCOVERY_MAIN.post(() -> ensureDiscovery(app));
            int candidate = 0;
            long ready = end;
            while (RECOVERY_OWNER.get() == owner) {
                long now = SystemClock.elapsedRealtime();
                if (now >= end) break;
                int current = liveConnectPort();
                if (current != candidate) {
                    candidate = current;
                    ready = now + InternalAdbReconnectPolicy.SETTLE_MS;
                }
                if (candidate > 0 && now >= ready) return candidate;
                LOCK.wait((candidate > 0 ? Math.min(ready, end) : end) - now);
            }
        }
        return 0;
    }

    private static int liveConnectPort() {
        synchronized (LOCK) {
            if (!discovering || scanDeadline() <= SystemClock.elapsedRealtime()) return 0;
            InternalAdbReconnectPolicy.Ports found = new InternalAdbReconnectPolicy.Ports();
            for (Map.Entry<String, JSONObject> entry : SERVICES.entrySet()) {
                if (!DISCOVERED.containsKey(entry.getKey())) continue;
                JSONObject item = entry.getValue();
                found.add(item.optString("kind"), item.optInt("port"));
            }
            return found.unique();
        }
    }

    private static long scanDeadline() {
        return Math.max(recoveryDeadline, Math.max(pageDeadline, assistantDeadline));
    }

    private static final class PairingRequired extends Exception {}

    private static void invoke(Context app, String method, String host, int port, String secret, int timeout) throws Exception {
        ComponentDescriptor descriptor = ComponentRegistry.active(app, COMPONENT_ID);
        ClassLoader loader = ComponentRuntime.classLoader(app, descriptor);
        Class<?> type = Class.forName(ENTRY, true, loader);
        File keys = new File(app.getNoBackupFilesDir(), "internal-adb/identity");
        if (!keys.isDirectory() && !keys.mkdirs()) throw new IllegalStateException("无法创建私有身份目录");
        String library = new File(descriptor.versionDir(), "lib/arm64-v8a/libadb.so").getAbsolutePath();
        Object raw;
        try {
            raw = type.getMethod(method, String.class, int.class, String.class, String.class, String.class, int.class)
                    .invoke(null, host, port, secret, keys.getAbsolutePath(), library, timeout);
        } catch (InvocationTargetException error) { throw new IllegalStateException("ADB 组件调用失败"); }
        JSONObject result = new JSONObject(String.valueOf(raw));
        if ("shell".equals(method) && InternalAdbReconnectPolicy.requiresPairing(result.optString("error")))
            throw new PairingRequired();
        if (!result.optBoolean("ok", false) || ("shell".equals(method) && result.optInt("exitCode", -1) != 0))
            throw new IllegalStateException("ADB 组件未完成操作");
    }

    static void requireLocalHost(String host) throws Exception {
        InetAddress candidate = InternalAdbNetworkInfo.numericHost(host);
        if (candidate.isLoopbackAddress() || InternalAdbNetworkInfo.read().contains(candidate)) return;
        throw new IllegalArgumentException("内置 ADB 只连接本机无线调试服务");
    }

    private static void discover(Context app) {
        synchronized (LOCK) { pageDeadline = SystemClock.elapsedRealtime() + 20_000; }
        DISCOVERY_MAIN.post(() -> ensureDiscovery(app.getApplicationContext()));
        refreshNetwork();
    }

    /** One shared scanner: page requests extend it instead of replacing an assistant scan. */
    static void subscribeDiscovery(Context app, Object owner, long duration, Runnable changed) {
        synchronized (LOCK) {
            assistantOwner = owner; assistantChanged = changed;
            assistantDeadline = SystemClock.elapsedRealtime() + Math.max(1, Math.min(duration, 120_000));
        }
        DISCOVERY_MAIN.post(() -> ensureDiscovery(app.getApplicationContext()));
        refreshNetwork();
    }
    static void unsubscribeDiscovery(Object owner) {
        synchronized (LOCK) {
            if (assistantOwner != owner) return;
            assistantOwner = null; assistantChanged = null; assistantDeadline = 0;
        }
        DISCOVERY_MAIN.post(InternalAdbController::expireDiscovery);
    }

    /** Cached local metadata, safe for Service.status; never calls Controller.state(). */
    static JSONObject discoveryState(Context app) throws Exception {
        refreshNetwork();
        JSONObject out = new JSONObject(), details = new JSONObject();
        JSONArray addresses = new JSONArray(), entries = new JSONArray();
        InternalAdbNetworkInfo local = networkInfo;
        Set<String> uniqueAddresses = new HashSet<>();
        for (InternalAdbNetworkInfo.Address address : local.addresses) if (uniqueAddresses.add(address.literal())) addresses.put(address.literal());
        Set<Integer> pairs = new HashSet<>(), connects = new HashSet<>();
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            boolean active = scanDeadline() > now;
            for (JSONObject item : SERVICES.values()) {
                if (!discovering && now - item.optLong("seenAtElapsed") > 30_000) continue;
                entries.put(new JSONObject(item.toString()));
                if ("pair".equals(item.optString("kind"))) pairs.add(item.optInt("port")); else connects.add(item.optInt("port"));
            }
            int pair = pairs.size() == 1 ? pairs.iterator().next() : 0, connect = connects.size() == 1 ? connects.iterator().next() : 0;
            String message = pairs.size() > 1 || connects.size() > 1 ? "发现多个本机候选，请手动选择，未自动使用不唯一的端口"
                    : pair > 0 && connect > 0 ? "已发现本机配对端口和连接端口"
                    : connect > 0 ? "已发现本机连接端口；配对端口仅在系统配对码窗口打开时出现"
                    : pair > 0 ? "已发现本机配对端口，正在等待无线调试连接端口"
                    : active ? "正在发现本机无线调试端口；请保持 Wi-Fi 和无线调试开启，打开配对码窗口后才会出现配对端口"
                    : "尚未发现本机无线调试端口，请点击重新发现；配对端口只在配对码窗口打开期间有效";
            if (offlineCount > 0) message = "已忽略 " + offlineCount + " 条失效的本机连接记录。" + message;
            String error = discoveryError.isEmpty() ? networkError : discoveryError;
            details.put("active", active).put("status", entries.length() > 0 ? "found" : !error.isEmpty() ? "error" : active ? "searching" : "idle")
                    .put("message", message).put("error", entries.length() > 0 ? "" : error)
                    .put("startedAtElapsed", scanStarted).put("expiresAtElapsed", Math.max(pageDeadline, assistantDeadline))
                    .put("receivedCount", receivedCount).put("resolvedCount", resolvedCount).put("ignoredNonLocalCount", nonLocalCount).put("ignoredOfflineCount", offlineCount)
                    .put("resolveFailureCount", failureCount).put("resolutionPending", RESOLVES.active() != null);
            out.put("pairPort", pair).put("connectPort", connect);
        }
        return out.put("deviceIp", local.deviceIp).put("localAddresses", addresses).put("executionHost", "127.0.0.1")
                .put("services", entries).put("discovery", details);
    }

    private static void refreshNetwork() {
        if (networkReadAt != 0 && SystemClock.elapsedRealtime() - networkReadAt < 3000 || !NETWORK_REFRESH.compareAndSet(false, true)) return;
        DISCOVERY_IO.execute(() -> {
            try { networkInfo = InternalAdbNetworkInfo.read(); synchronized (LOCK) { networkError = ""; } }
            catch (Exception ignored) { synchronized (LOCK) { networkError = "无法读取本机网卡地址，请检查网络状态"; } }
            finally { networkReadAt = SystemClock.elapsedRealtime(); NETWORK_REFRESH.set(false); changed(); }
        });
    }
    private static void changed() {
        Runnable callback;
        synchronized (LOCK) {
            callback = assistantDeadline > SystemClock.elapsedRealtime() ? assistantChanged : null;
            LOCK.notifyAll();
        }
        if (callback != null) DISCOVERY_MAIN.post(callback);
    }

    private static void ensureDiscovery(Context app) {
        if (Build.VERSION.SDK_INT < 30) return;
        synchronized (LOCK) {
            if (scanDeadline() <= SystemClock.elapsedRealtime()) return;
            if (discovering) { scheduleExpiry(); changed(); return; }
            discoveryManager = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            if (discoveryManager == null) { discoveryError = "系统 NSD 服务不可用，可手动填写配对端口和连接端口"; changed(); return; }
            discovering = true; scanOwner = new Object(); ++scanGeneration;
            scanStarted = SystemClock.elapsedRealtime(); discoveryError = "";
            receivedCount = resolvedCount = nonLocalCount = offlineCount = failureCount = 0;
            SERVICES.clear(); DISCOVERED.clear();
        }
        try {
            WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) { multicast = wifi.createMulticastLock("aijspro-adb-discovery"); multicast.setReferenceCounted(false); multicast.acquire(); }
        } catch (RuntimeException ignored) { synchronized (LOCK) { discoveryError = "多播接收锁不可用，系统 NSD 仍会尝试发现，可手动填写端口"; } }
        final long generation = scanGeneration;
        for (String type : new String[]{InternalAdbPairingPolicy.PAIR_TYPE, InternalAdbPairingPolicy.CONNECT_TYPE}) {
            final int kind = InternalAdbPairingPolicy.kind(type);
            NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
                public void onDiscoveryStarted(String ignored) { DISCOVERY_MAIN.post(() -> { if (!validScan(generation)) try { discoveryManager.stopServiceDiscovery(this); } catch (RuntimeException error) { } }); }
                public void onDiscoveryStopped(String ignored) { }
                public void onStartDiscoveryFailed(String ignored, int code) { DISCOVERY_MAIN.post(() -> recordFailure(generation, "发现启动", code)); }
                public void onStopDiscoveryFailed(String ignored, int code) { }
                public void onServiceLost(NsdServiceInfo info) { DISCOVERY_MAIN.post(() -> {
                    if (!validScan(generation)) return;
                    String lost = key(kind, info);
                    synchronized (LOCK) {
                        SERVICES.remove(lost);
                        DISCOVERED.remove(lost);
                    }
                    changed();
                }); }
                public void onServiceFound(NsdServiceInfo info) { DISCOVERY_MAIN.post(() -> {
                    if (!validScan(generation) || InternalAdbPairingPolicy.kind(info.getServiceType()) != kind) return;
                    String key = key(kind, info);
                    synchronized (LOCK) {
                        receivedCount++;
                        NsdServiceInfo previous = DISCOVERED.get(key);
                        if (previous == info || (previous != null && kind != InternalAdbPairingPolicy.CONNECT)) return;
                        // Wi-Fi can advertise a changed port under the same service name without
                        // first delivering onServiceLost. Never leave a stale port eligible.
                        if (previous != null) SERVICES.remove(key);
                        DISCOVERED.put(key, info);
                        LOCK.notifyAll();
                    }
                    Resolution request = new Resolution(scanOwner, generation, kind, key, ++resolveRevision, info, discoveryManager);
                    RESOLVES.add(scanOwner, request.queueKey(), request); pumpResolves();
                }); }
            };
            LISTENERS.add(listener);
            try { discoveryManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener); }
            catch (RuntimeException ignored) { recordFailure(generation, "发现启动", -1); }
        }
        scheduleExpiry(); changed();
    }
    private static boolean validScan(long generation) { synchronized (LOCK) { return discovering && scanGeneration == generation && scanDeadline() > SystemClock.elapsedRealtime(); } }
    private static boolean validResolution(Resolution request) {
        synchronized (LOCK) { return validScan(request.generation) && DISCOVERED.get(request.key) == request.info; }
    }
    private static String key(int kind, NsdServiceInfo info) {
        String network = "";
        if (Build.VERSION.SDK_INT >= 33) try { network = String.valueOf(info.getNetwork()); } catch (LinkageError ignored) { }
        return kind + ":" + info.getServiceName() + ":" + network;
    }
    private static void scheduleExpiry() {
        long generation = scanGeneration, remaining;
        synchronized (LOCK) { remaining = scanDeadline() - SystemClock.elapsedRealtime(); }
        DISCOVERY_MAIN.postDelayed(() -> { if (scanGeneration == generation) expireDiscovery(); }, Math.max(1, remaining));
    }
    private static void expireDiscovery() {
        final Object oldOwner;
        synchronized (LOCK) {
            if (scanDeadline() > SystemClock.elapsedRealtime()) { scheduleExpiry(); return; }
            if (!discovering) return;
            oldOwner = scanOwner; discovering = false; ++scanGeneration;
        }
        RESOLVES.cancel(oldOwner);
        InternalAdbPairingPolicy.ResolveQueue.Task<Resolution> active = RESOLVES.active(oldOwner);
        if (Build.VERSION.SDK_INT >= 34 && active != null && active.value.listener != null)
            try { active.value.manager.stopServiceResolution(active.value.listener); } catch (RuntimeException ignored) { }
        for (NsdManager.DiscoveryListener listener : LISTENERS) try { discoveryManager.stopServiceDiscovery(listener); } catch (RuntimeException ignored) { }
        LISTENERS.clear(); DISCOVERED.clear();
        if (multicast != null) try { if (multicast.isHeld()) multicast.release(); } catch (RuntimeException ignored) { }
        multicast = null; changed();
    }
    private static void recordFailure(long generation, String stage, int code) {
        if (!validScan(generation)) return;
        synchronized (LOCK) { failureCount++; discoveryError = stage + "失败（NSD " + code + "），可重试或手动填写端口"; }
        changed();
    }
    private static void pumpResolves() {
        InternalAdbPairingPolicy.ResolveQueue.Task<Resolution> next;
        while ((next = RESOLVES.take()) != null) {
            final InternalAdbPairingPolicy.ResolveQueue.Task<Resolution> task = next;
            Resolution request = task.value;
            if (!validResolution(request)) { RESOLVES.finish(task); continue; }
            request.listener = new NsdManager.ResolveListener() {
                public void onResolveFailed(NsdServiceInfo info, int code) { DISCOVERY_MAIN.post(() -> {
                    RESOLVES.finish(task);
                    if (validResolution(request)) recordFailure(request.generation, "端口解析", code);
                    if (validResolution(request) && (code == 0 || code == 3 || code == 4) && request.retries++ < 3)
                        DISCOVERY_MAIN.postDelayed(() -> { if (validResolution(request)) { RESOLVES.add(request.owner, request.queueKey(), request); pumpResolves(); } }, 400L * request.retries);
                    pumpResolves();
                }); }
                public void onServiceResolved(NsdServiceInfo info) { DISCOVERY_MAIN.post(() -> {
                    RESOLVES.finish(task); pumpResolves();
                    if (!validResolution(request)) return;
                    DISCOVERY_IO.execute(() -> {
                        try {
                            InternalAdbNetworkInfo currentNetwork = InternalAdbNetworkInfo.read();
                            ArrayList<InetAddress> candidates = new ArrayList<>();
                            if (Build.VERSION.SDK_INT >= 34) candidates.addAll(info.getHostAddresses());
                            if (info.getHost() != null) candidates.add(info.getHost());
                            InetAddress local = currentNetwork.match(candidates);
                            boolean admitted = local != null && InternalAdbPairingPolicy.kind(info.getServiceType()) == request.kind
                                    && InternalAdbPairingPolicy.validPort(info.getPort()) && validResolution(request);
                            boolean offline = admitted && InternalAdbReconnectPolicy.refused(request.kind, info.getPort(),
                                    InternalAdbController::checkLoopback);
                            if (admitted && !offline && request.kind == InternalAdbPairingPolicy.CONNECT)
                                recheckConnections(info.getPort());
                            DISCOVERY_MAIN.post(() -> {
                                if (!validResolution(request)) return;
                                synchronized (LOCK) {
                                    resolvedCount++; networkInfo = currentNetwork; networkReadAt = SystemClock.elapsedRealtime();
                                    if (local == null) nonLocalCount++;
                                    else if (offline) {
                                        DISCOVERED.remove(request.key);
                                        offlineCount++;
                                    } else if (admitted) {
                                        try { SERVICES.put(request.key, new JSONObject().put("kind", request.kind == InternalAdbPairingPolicy.PAIR ? "pair" : "connect")
                                                .put("host", local.getHostAddress()).put("port", info.getPort()).put("serviceName", info.getServiceName())
                                                .put("seenAtElapsed", SystemClock.elapsedRealtime())); discoveryError = ""; }
                                        catch (Exception ignored) { }
                                    }
                                }
                                changed();
                            });
                        } catch (Exception ignored) { DISCOVERY_MAIN.post(() -> recordFailure(request.generation, "本机地址校验", -1)); }
                    });
                }); }
                public void onResolutionStopped(NsdServiceInfo info) { DISCOVERY_MAIN.post(() -> { RESOLVES.finish(task); pumpResolves(); }); }
                public void onStopResolutionFailed(NsdServiceInfo info, int code) { }
            };
            try { request.manager.resolveService(request.info, request.listener); }
            catch (RuntimeException ignored) { RESOLVES.finish(task); recordFailure(request.generation, "端口解析", -1); DISCOVERY_MAIN.post(InternalAdbController::pumpResolves); }
            return;
        }
    }
    private static final class Resolution {
        final Object owner; final long generation, revision; final int kind; final String key;
        final NsdServiceInfo info; final NsdManager manager;
        NsdManager.ResolveListener listener; int retries;
        Resolution(Object owner, long generation, int kind, String key, long revision, NsdServiceInfo info, NsdManager manager) {
            this.owner = owner; this.generation = generation; this.kind = kind; this.key = key; this.revision = revision; this.info = info; this.manager = manager;
        }
        String queueKey() { return key + "#" + revision; }
    }
}
