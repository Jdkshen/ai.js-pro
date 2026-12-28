package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Receipt journal for one service lifetime. All mutations share the service's run-table lock.
 * An inventory reattaches a new main process. Ordinary queries never submit or stop a script.
 */
public final class HostLedger<T extends HostLedger.Entry> {
    static final int INVENTORY = 4, QUERY = 5, ACK = 6;
    static final int ACTIVE = 104, END = 105, UNKNOWN = 106;
    static final int MAX_RECENT = 128;
    static final long RETENTION_MS = 120_000L;
    static final String SESSION = "clientSession", GENERATION = "hostGeneration";

    public static class Entry {
        public final String token, runId;
        public final int scriptDisplayId;
        public volatile Messenger replyTo;
        public volatile boolean stopRequested, finished;
        private final Bundle status = new Bundle();
        private String session;
        private long sequence;

        protected Entry(String token, Messenger replyTo, Bundle request) {
            this.token = token;
            this.replyTo = replyTo;
            this.runId = request.getString("runId");
            session = request.getString(SESSION);
            scriptDisplayId = request.getInt("scriptDisplayId", -1);
            if (scriptDisplayId > 0) status.putInt("scriptDisplayId", scriptDisplayId);
            status.putString("token", token);
            status.putString("runId", runId);
            status.putString("runOrigin", request.getString("runOrigin"));
            status.putString("runEngine", HostReceipt.limit(request.getString("runEngine"), 128));
            status.putString("path", HostReceipt.limit(request.getString("path"), 4096));
            status.putLong("startedAt", System.currentTimeMillis());
        }

        private Bundle snapshot() {
            Bundle data = new Bundle(status);
            data.putBoolean("stopping", stopRequested);
            return data;
        }
    }

    private static final class Recent {
        final int what;
        final long expires = SystemClock.elapsedRealtime() + RETENTION_MS;
        final String runId;
        final long sequence;
        Bundle data;

        Recent(int what, Bundle receipt) {
            this.what = what;
            runId = receipt.getString("runId");
            sequence = receipt.getLong("eventSequence");
            data = HostReceipt.compact(receipt);
        }
    }

    private final String generation = UUID.randomUUID().toString();
    private final Object lock;
    private final Map<String, T> active;
    private final LinkedHashMap<String, Recent> recent = new LinkedHashMap<>();
    private final Handler handler;
    private String session;
    private long sessionStart, lastSubmission;
    private boolean cleanupScheduled, closed;
    private final Runnable cleanup = this::expire;

    private void expire() {
        synchronized (lock) {
            cleanupScheduled = false;
            prune();
        }
    }

    public void close() {
        synchronized (lock) {
            closed = true;
            recent.clear();
            handler.removeCallbacks(cleanup);
        }
    }

    public HostLedger(Object lock, Map<String, T> active, Handler handler) {
        this.lock = lock;
        this.active = active;
        this.handler = handler;
    }

    private void prune() {
        long now = SystemClock.elapsedRealtime();
        recent.values().removeIf(item -> item.expires <= now);
        if (!recent.isEmpty() && !cleanupScheduled) {
            cleanupScheduled = true;
            handler.postDelayed(cleanup, Math.max(1L, recent.values().iterator().next().expires - now));
        }
    }

    private boolean current(Bundle data) {
        String expected = data.getString(GENERATION);
        return session != null && session.equals(data.getString(SESSION))
                && (expected == null || generation.equals(expected));
    }

    /** A duplicate RUN must never terminate, overwrite or start a second copy of the original. */
    public boolean begin(T entry, Bundle request) {
        synchronized (lock) {
            prune();
            long submission = request.getLong("submission");
            if (closed || !current(request) || submission <= lastSubmission || entry.token.isEmpty() || entry.token.length() > 96
                    || entry.runId == null || entry.runId.length() != 36
                    || active.containsKey(entry.token) || recent.containsKey(entry.token)) return false;
            for (Entry run : active.values()) if (entry.runId.equals(run.runId)) return false;
            for (Recent item : recent.values()) if (entry.runId.equals(item.runId)) return false;
            lastSubmission = submission;
            active.put(entry.token, entry);
            return true;
        }
    }

    public boolean canStop(Bundle data, Entry entry) {
        synchronized (lock) {
            return current(data) && entry != null && !entry.finished
                    && entry.runId.equals(data.getString("runId"));
        }
    }

    public boolean canStopAll(Bundle data) {
        synchronized (lock) { return current(data); }
    }

    /** Publish the compact terminal and remove the live entry atomically, before touching Binder. */
    public Messenger record(Entry entry, int what, Bundle data, boolean terminal) {
        synchronized (lock) {
            if (active.get(entry.token) != entry || (!terminal && entry.finished)) return null;
            data.putLong("eventSequence", ++entry.sequence);
            data.putString(GENERATION, generation);
            data.putString(SESSION, entry.session);
            if (terminal) {
                if (!closed) recent.put(entry.token, new Recent(what, data));
                if (recent.size() > MAX_RECENT) recent.remove(recent.keySet().iterator().next());
                active.remove(entry.token);
                prune();
            } else {
                entry.status.putAll(HostReceipt.compact(data));
            }
            return entry.replyTo;
        }
    }

    /** If optional diagnostics threw before record(), a query must report UNKNOWN, not ACTIVE forever. */
    public void discardIncomplete(Entry entry) {
        synchronized (lock) {
            if (entry.finished && active.get(entry.token) == entry) active.remove(entry.token);
        }
    }

    public boolean handle(Message message) {
        Bundle request = message.getData();
        switch (message.what) {
            case INVENTORY:
                inventory(request, message.replyTo);
                return true;
            case QUERY:
                query(request, message.replyTo);
                return true;
            case ACK:
                synchronized (lock) {
                    Recent item = recent.get(request.getString("token"));
                    if (current(request) && generation.equals(request.getString(GENERATION))
                            && item != null && item.runId.equals(request.getString("runId"))
                            && item.sequence == request.getLong("eventSequence")) {
                        item.data = null; // Preserve a tiny duplicate-RUN guard until expiry.
                    }
                }
                return true;
            default:
                return false;
        }
    }

    private void inventory(Bundle request, Messenger client) {
        String next = request.getString(SESSION);
        if (client == null || next == null || next.length() != 36) return;
        List<Bundle> rows = new ArrayList<>();
        synchronized (lock) {
            long start = request.getLong("sessionStart");
            if (!next.equals(session)) {
                // elapsedRealtimeNanos is common to all processes until reboot. A delayed inventory
                // from a dead main process must never steal a newer connection or reset its RUN cursor.
                if (start <= sessionStart) return;
                sessionStart = start;
                session = next;
                lastSubmission = 0;
            }
            for (Entry entry : active.values()) {
                entry.replyTo = client;
                entry.session = next;
                rows.add(entry.snapshot());
            }
        }
        // One small transaction per run. A missing row invalidates the inventory count.
        for (Bundle row : rows) respond(request, client, ACTIVE, row);
        Bundle end = new Bundle();
        end.putInt("count", rows.size());
        respond(request, client, END, end);
    }

    private void query(Bundle request, Messenger client) {
        String token = request.getString("token"), runId = request.getString("runId");
        Bundle data;
        int what;
        synchronized (lock) {
            if (client == null || !current(request)) return;
            prune();
            Entry entry = active.get(token);
            Recent item = recent.get(token);
            if (entry != null && entry.runId.equals(runId)) {
                what = ACTIVE;
                data = entry.snapshot();
            } else if (item != null && item.data != null && item.runId.equals(runId)) {
                what = item.what;
                data = new Bundle(item.data);
            } else {
                what = UNKNOWN;
                data = new Bundle();
                data.putString("token", token);
                data.putString("runId", runId);
            }
        }
        respond(request, client, what, data);
    }

    private void respond(Bundle request, Messenger client, int what, Bundle data) {
        data.putString(GENERATION, generation);
        data.putString(SESSION, request.getString(SESSION));
        data.putLong("inventory", request.getLong("inventory"));
        try {
            HostReceipt.send(client, what, data);
        } catch (RemoteException | RuntimeException error) {
            Log.w("HostLedger", "状态回复未送达，等待重查", error);
        }
    }
}
