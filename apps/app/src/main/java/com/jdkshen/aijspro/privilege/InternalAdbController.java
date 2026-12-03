package com.jdkshen.aijspro.privilege;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.os.Handler;
import android.os.Looper;

/** App-owned wireless ADB control. Pairing secrets are accepted only by the local UI. */
public final class InternalAdbController {
    public static final String COMPONENT_ID = "privilege-adb";
    private static final String ENTRY = "com.jdkshen.aijspro.privilege.component.AdbComponent";
    private static final Object LOCK = new Object();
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
    private static int receivedCount, resolvedCount, nonLocalCount, failureCount;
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
        if ("state".equals(action)) return state(app);
        if ("discover".equals(action)) { discover(app); return state(app); }
        if ("install".equals(action)) {
            ComponentAutoProvisioner.ensureAsync(app, COMPONENT_ID, "internal-adb-settings");
            return state(app);
        }
        if ("stop".equals(action)) {
            synchronized (LOCK) { if (busy) throw new IllegalStateException("操作进行中，请等待配对或启动结束后再停止"); }
            InternalAdbBroker.stop(app);
            lastResult = InternalAdbBroker.status(app).optBoolean("stopping") ? "已请求停止服务，正在确认进程退出" : "服务已停止";
            return state(app);
        }
        if ("select".equals(action)) {
            String provider = args.optString("provider", "");
            if (!"internal-adb".equals(provider) && !"shizuku".equals(provider))
                throw new IllegalArgumentException("provider 必须是 internal-adb 或 shizuku");
            InternalAdbBroker.setSelected(app, "internal-adb".equals(provider));
            return state(app);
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
        synchronized (LOCK) {
            if (busy) throw new IllegalStateException("已有配对或启动操作进行中");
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
                    InternalAdbBroker.setSelected(app, true);
                    JSONObject result = InternalAdbBroker.activate(app, (command, timeout) -> {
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
            } finally { synchronized (LOCK) { busy = false; operation = "idle"; } }
        });
        return state(app).put("acceptedOperationId", admittedId);
    }

    public static JSONObject state(Context app) throws Exception {
        JSONObject out = new JSONObject(InternalAdbBroker.status(app).toString());
        ComponentDescriptor component = ComponentRegistry.activeOrNull(app, COMPONENT_ID);
        out.put("componentId", COMPONENT_ID).put("componentInstalled", component != null)
                .put("componentVersion", component == null ? "" : component.version())
                .put("wirelessSupported", Build.VERSION.SDK_INT >= 30)
                .put("busy", busy).put("operation", operation).put("operationError", lastError)
                .put("operationId", operationId)
                .put("operationOutcome", operationOutcome)
                .put("operationResult", lastResult)
                .put("paired", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getBoolean("paired", false))
                .put("host", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getString("host", "127.0.0.1"))
                .put("port", app.getSharedPreferences("internal-adb", Context.MODE_PRIVATE).getInt("port", 0));
        JSONObject discovered = discoveryState(app);
        for (String key : new String[]{"deviceIp", "localAddresses", "pairPort", "connectPort", "discovery", "services"})
            out.put(key, discovered.get(key));
        return out.put("pairingAssistant", InternalAdbPairingService.status(app));
    }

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
            boolean active = Math.max(pageDeadline, assistantDeadline) > now;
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
            String error = discoveryError.isEmpty() ? networkError : discoveryError;
            details.put("active", active).put("status", entries.length() > 0 ? "found" : !error.isEmpty() ? "error" : active ? "searching" : "idle")
                    .put("message", message).put("error", entries.length() > 0 ? "" : error)
                    .put("startedAtElapsed", scanStarted).put("expiresAtElapsed", Math.max(pageDeadline, assistantDeadline))
                    .put("receivedCount", receivedCount).put("resolvedCount", resolvedCount).put("ignoredNonLocalCount", nonLocalCount)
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
        synchronized (LOCK) { callback = assistantDeadline > SystemClock.elapsedRealtime() ? assistantChanged : null; }
        if (callback != null) DISCOVERY_MAIN.post(callback);
    }

    private static void ensureDiscovery(Context app) {
        if (Build.VERSION.SDK_INT < 30) return;
        synchronized (LOCK) {
            if (Math.max(pageDeadline, assistantDeadline) <= SystemClock.elapsedRealtime()) return;
            if (discovering) { scheduleExpiry(); changed(); return; }
            discoveryManager = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            if (discoveryManager == null) { discoveryError = "系统 NSD 服务不可用，可手动填写配对端口和连接端口"; changed(); return; }
            discovering = true; scanOwner = new Object(); ++scanGeneration;
            scanStarted = SystemClock.elapsedRealtime(); discoveryError = "";
            receivedCount = resolvedCount = nonLocalCount = failureCount = 0;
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
                    String prefix = kind + ":" + info.getServiceName() + ":";
                    synchronized (LOCK) { SERVICES.keySet().removeIf(key -> key.startsWith(prefix)); DISCOVERED.keySet().removeIf(key -> key.startsWith(prefix)); }
                    changed();
                }); }
                public void onServiceFound(NsdServiceInfo info) { DISCOVERY_MAIN.post(() -> {
                    if (!validScan(generation) || InternalAdbPairingPolicy.kind(info.getServiceType()) != kind) return;
                    String key = key(kind, info);
                    synchronized (LOCK) { receivedCount++; if (DISCOVERED.containsKey(key)) return; DISCOVERED.put(key, info); }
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
    private static boolean validScan(long generation) { synchronized (LOCK) { return discovering && scanGeneration == generation && Math.max(pageDeadline, assistantDeadline) > SystemClock.elapsedRealtime(); } }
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
        synchronized (LOCK) { remaining = Math.max(pageDeadline, assistantDeadline) - SystemClock.elapsedRealtime(); }
        DISCOVERY_MAIN.postDelayed(() -> { if (scanGeneration == generation) expireDiscovery(); }, Math.max(1, remaining));
    }
    private static void expireDiscovery() {
        final Object oldOwner;
        synchronized (LOCK) {
            if (Math.max(pageDeadline, assistantDeadline) > SystemClock.elapsedRealtime()) { scheduleExpiry(); return; }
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
                            DISCOVERY_MAIN.post(() -> {
                                if (!validResolution(request)) return;
                                synchronized (LOCK) {
                                    resolvedCount++; networkInfo = currentNetwork; networkReadAt = SystemClock.elapsedRealtime();
                                    if (local == null) nonLocalCount++;
                                    else if (InternalAdbPairingPolicy.kind(info.getServiceType()) == request.kind && InternalAdbPairingPolicy.validPort(info.getPort())) {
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
