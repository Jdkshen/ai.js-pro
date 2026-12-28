package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Main-process half of HostLedger. The client task-table lock serializes receipt acceptance,
 * connection changes and polling. No timer or retry in this class can emit a RUN or a STOP.
 */
public final class HostMonitor<T> {
    static final long POLL_MS = 5_000L, SILENCE_MS = 30_000L;
    private final Object lock;
    private final Handler handler;
    private final Messenger client;
    private final Map<String, T> tasks;
    private final Function<T, HostRun> runOf;
    private final Function<Bundle, T> restore;
    private final BiConsumer<String, Bundle> failed;
    private final Runnable idle;
    private final Runnable tick = this::poll;
    private final Set<String> rows = new HashSet<>(), ended = new HashSet<>();
    private Messenger service;
    private String session, generation;
    private long inventory, sessionStart, submission;
    private boolean reconciling, scheduled;

    public HostMonitor(Object lock, Handler handler, Messenger client, Map<String, T> tasks,
                       Function<T, HostRun> runOf, Function<Bundle, T> restore,
                       BiConsumer<String, Bundle> failed, Runnable idle) {
        this.lock = lock;
        this.handler = handler;
        this.client = client;
        this.tasks = tasks;
        this.runOf = runOf;
        this.restore = restore;
        this.failed = failed;
        this.idle = idle;
    }

    public void recovering() {
        synchronized (lock) { reconciling = true; }
    }

    public boolean reconciling() {
        synchronized (lock) { return reconciling; }
    }

    public boolean connect(Messenger target) {
        synchronized (lock) {
            service = target;
            for (T task : tasks.values()) runOf.apply(task).probed = false;
            session = UUID.randomUUID().toString();
            sessionStart = SystemClock.elapsedRealtimeNanos();
            submission = 0;
            generation = null;
            return inventory();
        }
    }

    private boolean inventory() {
        reconciling = true;
        rows.clear();
        ended.clear();
        Bundle data = new Bundle();
        data.putLong("inventory", ++inventory);
        data.putLong("sessionStart", sessionStart);
        arm();
        return control(HostLedger.INVENTORY, data);
    }

    public void disconnect() {
        synchronized (lock) {
            service = null;
            session = null;
            generation = null;
            scheduled = false;
            handler.removeCallbacks(tick);
            rows.clear();
            ended.clear();
        }
    }

    private void stamp(Bundle data) {
        data.putString(HostLedger.SESSION, session);
        if (generation != null) data.putString(HostLedger.GENERATION, generation);
    }

    /** Called immediately before a single outbound RUN, STOP or STOP_ALL. */
    public void outgoing(Message message) {
        synchronized (lock) {
            stamp(message.getData());
            if (message.what == 1) message.getData().putLong("submission", ++submission);
            arm();
        }
    }

    private boolean control(int what, Bundle data) {
        stamp(data);
        Message request = Message.obtain(null, what);
        request.setData(data);
        request.replyTo = client;
        try {
            service.send(request);
            return true;
        } catch (RemoteException | RuntimeException error) {
            Log.w("HostMonitor", "未能发送回执确认或状态查询", error);
            return false;
        }
    }

    private void arm() {
        if (scheduled || service == null || (tasks.isEmpty() && !reconciling)) return;
        scheduled = true;
        handler.postDelayed(tick, POLL_MS);
    }

    private void poll() {
        synchronized (lock) {
            scheduled = false;
            if (service == null) return;
            long now = SystemClock.uptimeMillis();
            boolean refresh = reconciling;
            for (String token : new ArrayList<>(tasks.keySet())) {
                HostRun run = runOf.apply(tasks.get(token));
                // An affirmative ACTIVE response renews this indefinitely, including during STOPPING.
                if (run.probed && now - run.lastContact >= SILENCE_MS) {
                    unknown(token, run);
                    refresh = true;
                    continue;
                }
                Bundle data = new Bundle();
                data.putString("token", token);
                data.putString("runId", run.id());
                if (!run.probed) {
                    run.probed = true;
                    run.lastContact = now;
                }
                control(HostLedger.QUERY, data);
            }
            if (refresh) inventory();
            arm();
        }
    }

    public static Bundle unknownOutcome() {
        Bundle data = new Bundle();
        data.putString("errorType", "HOST_OUTCOME_UNKNOWN");
        data.putBoolean("unknownOutcome", true);
        data.putString("message", "宿主未确认执行结果，脚本可能已运行，请勿自动重试");
        return data;
    }

    private void unknown(String token, HostRun run) {
        run.disconnected();
        if (reconciling) ended.add(token);
        failed.accept(token, unknownOutcome());
    }

    /**
     * True consumes a control message. A recovered STARTED uses the ordinary acceptance path,
     * including its original sequence, so it cannot fire a second listener callback.
     */
    public boolean receive(Message message) {
        synchronized (lock) {
            Bundle data = message.getData();
            String host = data.getString(HostLedger.GENERATION);
            if (session == null || !session.equals(data.getString(HostLedger.SESSION))
                    || host == null || (generation != null && !generation.equals(host))) return true;
            generation = host;
            String token = data.getString("token");
            long round = data.getLong("inventory");
            if (round != 0 && (!reconciling || round != inventory)) return true;
            if (message.what == HostLedger.END) {
                if (round == inventory && data.getInt("count", -1) == rows.size()) {
                    reconciling = false;
                    rows.clear();
                    ended.clear();
                    if (tasks.isEmpty()) idle.run();
                }
                return true;
            }
            T task = tasks.get(token);
            if (message.what == HostLedger.ACTIVE && round != 0) {
                if (!rows.add(token) || ended.contains(token)) return true;
                if (task == null) {
                    try {
                        task = restore.apply(data);
                        tasks.put(token, task);
                        arm();
                    } catch (IllegalArgumentException error) {
                        rows.remove(token);
                        Log.w("HostMonitor", "无法恢复宿主任务", error);
                        return true;
                    }
                }
            }
            boolean terminal = message.what == 101 || message.what == 102;
            if (task == null) {
                if (terminal && reconciling) ended.add(token);
                return true;
            }
            HostRun run = runOf.apply(task);
            if (!run.id().equals(data.getString("runId"))) return true;
            if (message.what == HostLedger.UNKNOWN) {
                unknown(token, run);
                return true;
            }
            if (message.what == HostLedger.ACTIVE) {
                run.lastContact = SystemClock.uptimeMillis();
                if (data.getLong("eventSequence") == 0) return true;
                message.what = 100;
            }
            return false;
        }
    }

    public void accepted(String token, Bundle data, boolean terminal) {
        synchronized (lock) {
            if (!terminal) return;
            if (reconciling) ended.add(token);
            Bundle ack = new Bundle();
            ack.putString("token", token);
            ack.putString("runId", data.getString("runId"));
            ack.putLong("eventSequence", data.getLong("eventSequence"));
            control(HostLedger.ACK, ack);
        }
    }
}
