package com.jdkshen.aijspro.privilege;

import com.jdkshen.aijspro.adbkeepalive.KeepAliveMode;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Pure admission and local mDNS selection. No saved IPs or ports are candidates. */
final class InternalAdbReconnectPolicy {
    static final long SCAN_MS = 8_000L;
    static final long SETTLE_MS = 850L;

    private InternalAdbReconnectPolicy() {}

    enum Restore { NONE, NOTIFICATION_ONLY, CONNECT }

    /** System loss only changes the effective mode. Only a user stop changes saved settings. */
    static KeepAliveMode preferenceAfterNotification(boolean lost) {
        return lost ? KeepAliveMode.CONTINUOUS : KeepAliveMode.ECO;
    }

    /** backendOnDemand is supplied by the main-process provider only for an unlocked,
     * paired user who enabled automatic reconnection and has the component installed. */
    static Restore restore(KeepAliveMode preference, boolean updated, boolean visible,
                           boolean notificationRunning, boolean busy, JSONObject broker) {
        if ((!updated && !visible) || preference != KeepAliveMode.CONTINUOUS || notificationRunning
                || busy || !broker.optBoolean("selected") || broker.optBoolean("starting")
                || broker.optBoolean("stopping")) return Restore.NONE;
        boolean optedIn = broker.optBoolean("backendOnDemand");
        if (broker.optBoolean("active"))
            return !updated || optedIn ? Restore.NOTIFICATION_ONLY : Restore.NONE;
        return optedIn ? Restore.CONNECT : Restore.NONE;
    }

    enum Trigger {
        DEMAND, RETRY, RESTORE, UPDATE;

        boolean allowed(KeepAliveMode preference, boolean notificationRunning) {
            if (this == DEMAND) return true;
            if (preference == KeepAliveMode.CONTINUOUS) return notificationRunning;
            return this == RETRY;
        }

        boolean retryAfterFailure() { return this == DEMAND || this == RETRY; }
    }

    /** An upgrade can run while Wi-Fi is asleep. Give only that failed session
     * one foreground attempt. Stops, route changes and attachments advance the epoch. */
    static final class UpdateRetry {
        private final AtomicLong pending = new AtomicLong(-1);
        void failed(long epoch) { pending.set(epoch); }
        void clear() { pending.set(-1); }
        boolean pending(long epoch) { return pending.get() == epoch; }
        boolean take(long epoch) { return pending.compareAndSet(epoch, -1); }
    }

    static String status(JSONObject state, String recovery) {
        if (!state.optBoolean("autoReconnect")) return "未开启自动重连";
        if (!state.optBoolean("selected")) return "当前未使用内置 ADB";
        if (state.optBoolean("active")) return "内置 ADB 已连接";
        if (state.optBoolean("stopping")) return "正在停止内置 ADB";
        if (state.optBoolean("starting")) return "正在启动内置 ADB";
        if (!state.optBoolean("componentInstalled")) return "请先安装内置 ADB 组件";
        if (!state.optBoolean("paired")) return "请先完成本机配对";
        if (!recovery.isEmpty()) return recovery;
        return KeepAliveMode.CONTINUOUS.id.equals(state.optString("effectiveKeepAliveMode"))
                ? "内置 ADB 尚未连接，可在下次使用时重试" : "待命，使用时自动连接";
    }

    static boolean requiresPairing(String code) {
        return "ADB_PAIRING_REQUIRED".equals(code) || "ADB_PAIRING_REJECTED".equals(code)
                || "IDENTITY_KEY_UNAVAILABLE_REPAIR_REQUIRED".equals(code);
    }

    static boolean eligible(boolean enabled, boolean paired, boolean selected, boolean active,
                            boolean starting, boolean stopping, boolean busy, boolean unlocked) {
        return enabled && paired && selected && unlocked && !active && !starting && !stopping && !busy;
    }

    // A stale mDNS entry can outlive wireless debugging. Only a definite refusal
    // disqualifies it. Uncertain results must not break a tie between live records.
    interface LocalConnect { void check(int port) throws java.io.IOException; }

    static boolean refused(int kind, int port, LocalConnect endpoint) {
        if (kind != InternalAdbPairingPolicy.CONNECT || !InternalAdbPairingPolicy.validPort(port)) return false;
        try {
            endpoint.check(port);
        } catch (java.net.ConnectException refused) {
            return true;
        } catch (java.io.IOException | SecurityException uncertain) {
            // Preserve the manual choice. Discovery never grants authorization.
        }
        return false;
    }

    /** Only entries from the current, local-address-validated discovery session. */
    static final class Ports {
        private int connect;
        private boolean conflict;
        private final java.util.Set<Integer> pairing = new java.util.HashSet<>();

        void add(String kind, int port) {
            if (!InternalAdbPairingPolicy.validPort(port)) return;
            if ("pair".equals(kind)) pairing.add(port);
            if (!"connect".equals(kind)) return;
            if (connect != 0 && port != connect) conflict = true;
            connect = port;
        }

        int unique() { return conflict || pairing.contains(connect) ? 0 : connect; }
    }
}
