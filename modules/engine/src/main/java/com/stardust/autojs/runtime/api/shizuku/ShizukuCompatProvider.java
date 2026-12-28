package com.stardust.autojs.runtime.api.shizuku;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import java.util.LinkedHashMap;
import java.util.Map;

/** Privileged handoff only; no commands or persistent credentials are exposed by this provider. */
public final class ShizukuCompatProvider extends ContentProvider {
    private static final Map<String,Pending> PENDING = new LinkedHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Object internalLock = new Object();
    private boolean directEnabled;
    private TerminalUpdateSession terminal;
    private InternalPending internalPending;
    private InternalRunning internalRunning;
    private InternalRunning internalStopping;
    private boolean internalSelected;
    private String internalError = "";

    public boolean onCreate() {
        android.content.SharedPreferences prefs = getContext().getSharedPreferences("internal-adb-backend", 0);
        internalSelected = prefs.getBoolean("selected", false);
        directEnabled = prefs.getBoolean("terminalDirect", false);
        if (Build.VERSION.SDK_INT >= 30 && InternalAdbPc.supported(
                getContext().getPackageName(), android.os.Process.myUid())) {
            terminal = new TerminalUpdateSession(getContext().getNoBackupFilesDir(),
                    getContext().getApplicationInfo().sourceDir);
            if (!directEnabled || !internalSelected) terminal.clear();
        }
        return true;
    }

    @Override public Bundle call(String method, String argument, Bundle extras) {
        if (method != null && method.startsWith("internal_")) return internalCall(method, extras == null ? new Bundle() : extras);
        Bundle result = new Bundle();
        if (extras == null) return result;
        extras.setClassLoader(ResultReceiver.class.getClassLoader());
        String token = extras.getString("token");
        if (!ShizukuCompatPolicy.validToken(token)) throw new SecurityException("无效的Shizuku交接令牌");
        int uid = Binder.getCallingUid();
        if ("register".equals(method)) {
            if (uid != android.os.Process.myUid()) throw new SecurityException("仅本应用可登记执行进程");
            IBinder owner = extras.getBinder("owner");
            ResultReceiver callback = extras.getParcelable("callback");
            int expectedUid = extras.getInt("backendUid",-1);
            if (owner == null || callback == null || !ShizukuCompatPolicy.acceptsUid(expectedUid,expectedUid))
                throw new SecurityException("Shizuku交接参数不完整");
            Pending pending = new Pending(token,owner,callback,expectedUid);
            synchronized (PENDING) {
                prune();
                if (PENDING.size() >= ShizukuCompatPolicy.MAX_PENDING || PENDING.containsKey(token))
                    throw new IllegalStateException("Shizuku待连接任务已满或重复");
                try { owner.linkToDeath(pending,0); } catch (RemoteException error) { return result; }
                PENDING.put(token,pending);
            }
            MAIN.postDelayed(pending,ShizukuCompatPolicy.LEASE_MILLIS);
            result.putBoolean("registered",true);
        } else if ("cancel".equals(method)) {
            if (uid != android.os.Process.myUid()) throw new SecurityException("仅本应用可取消交接");
            synchronized (PENDING) { Pending old = PENDING.remove(token); if (old != null) old.unlink(); }
        } else if ("attach".equals(method)) {
            IBinder service = extras.getBinder("service");
            synchronized (PENDING) {
                prune();
                Pending pending = PENDING.get(token);
                if (pending == null || !ShizukuCompatPolicy.acceptsUid(pending.expectedUid,uid) || service == null || !service.pingBinder()) return result;
                PENDING.remove(token); pending.unlink();
                Bundle value = new Bundle(); value.putBinder("service",service);
                pending.callback.send(0,value);
                result.putBinder("owner",pending.owner);
            }
        }
        return result;
    }

    /** All internal state lives in this main-process provider, not in client statics. */
    private Bundle internalCall(String method, Bundle extras) {
        final int uid = Binder.getCallingUid();
        boolean shellCall = "internal_attach".equals(method) || "internal_pc_request".equals(method);
        if (shellCall ? uid != InternalAdbPolicy.SHELL_UID : uid != android.os.Process.myUid())
            throw new SecurityException("内置ADB仅服务本应用UID");
        extras.setClassLoader(ResultReceiver.class.getClassLoader());
        if ("internal_pc_request".equals(method)) return requestTerminal(extras);
        // Route lookup is frequent (including on the main thread). It needs
        // neither a component lookup nor a service state refresh.
        if ("internal_selected".equals(method)) {
            Bundle route = new Bundle();
            synchronized (internalLock) { route.putBoolean("selected", internalSelected); }
            return route;
        }
        if ("internal_status".equals(method) || "internal_get".equals(method) || "internal_demand".equals(method)) {
            final InternalAdbBroker.DemandHandler handler = InternalAdbBroker.demand;
            final Bundle state;
            synchronized (internalLock) {
                pruneInternal();
                state = internalState(!"internal_status".equals(method));
            }
            // No NSD, component access or callbacks while holding the provider lock.
            if (handler != null && state.getBoolean("selected")) {
                if ("internal_status".equals(method)) {
                    state.putBoolean("backendOnDemand", handler.enabled(getContext()));
                    state.putLong("idleTimeoutMs", handler.idleMillis(getContext()));
                } else if (!state.getBoolean("active") && !state.getBoolean("starting") && !state.getBoolean("stopping")) {
                    if ("internal_demand".equals(method) && handler.request(getContext()))
                        state.putBoolean("starting", true);
                    else if ("internal_get".equals(method) && handler.connecting())
                        state.putBoolean("starting", true);
                    else if (!handler.detail().isEmpty()) state.putString("lastError", handler.detail());
                }
            }
            return state;
        }
        synchronized (internalLock) {
            pruneInternal();
            if ("internal_select".equals(method)) {
                selectInternal(extras.getBoolean("selected"));
                if (!internalSelected) stopInternal("内置ADB已取消选择");
                return internalState(false);
            }
            if ("internal_stop".equals(method)) {
                stopInternal("内置ADB已停止");
                return internalState(false);
            }
            String token = extras.getString("token");
            if ("internal_attach".equals(method) && extras.containsKey("pcRequest")) {
                // PC arguments never carry an internal token, including a wireless one.
                if (extras.containsKey("token") || !extras.containsKey("pcApk")) return new Bundle();
            } else if (!ShizukuCompatPolicy.validToken(token) || extras.containsKey("pcApk")) {
                throw new SecurityException("无效的内置ADB交接令牌");
            }
            if ("internal_register".equals(method)) {
                // Check and admit under the same lock as selection and stop.
                if (extras.getBoolean("requireSelected")) {
                    if (!internalSelected) return internalState(false);
                } else selectInternal(true);
                if (internalRunning != null || internalPending != null || internalStopping != null
                        || waitingForTerminal()) return internalState(false);
                IBinder requester = extras.getBinder("owner");
                ResultReceiver callback = extras.getParcelable("callback");
                if (requester == null || callback == null || !requester.isBinderAlive())
                    throw new SecurityException("内置ADB交接参数不完整");
                InternalPending pending = new InternalPending(token, requester, callback, extras.getLong("timeoutMillis"));
                try { requester.linkToDeath(pending, 0); }
                catch (RemoteException failure) { internalError = "内置ADB启动者已结束"; return internalState(false); }
                internalPending = pending;
                internalError = "";
                MAIN.postDelayed(pending, pending.lease.duration);
                Bundle result = internalState(false); result.putBoolean("registered", true); return result;
            }
            if ("internal_cancel".equals(method)) {
                if (internalPending != null && internalPending.lease.pc == null && token.equals(internalPending.lease.token)) {
                    internalPending.close(true); internalPending = null;
                    internalError = safeInternalError(extras.getString("error"));
                }
                if (extras.getBoolean("stopAttached") && internalRunning != null && token.equals(internalRunning.activationToken))
                    stopInternal(safeInternalError(extras.getString("error")));
                return internalState(false);
            }
            if ("internal_attach".equals(method)) {
                Bundle result = new Bundle();
                IBinder service = extras.getBinder("service");
                int appUid = android.os.Process.myUid();
                InternalPending pending = internalPending;
                String pcRequest = extras.getString("pcRequest");
                String pcApk = extras.getString("pcApk");
                int requestedUid = extras.getInt("appUid", -1);
                if (!internalSelected || pending == null || service == null || !service.isBinderAlive()
                        || !pending.requester.isBinderAlive()
                        || !pending.lease.matches(token, pcRequest, pcApk, uid, requestedUid, appUid,
                                SystemClock.elapsedRealtime())) return result;
                if (pending.resuming && (!directEnabled || !notificationConfirmed())) return result;
                InternalRunning running = new InternalRunning(token, service, uid, Binder.getCallingPid(),
                        pending.lease.pc != null, pending.resuming);
                try { service.linkToDeath(running, 0); } catch (RemoteException failure) { return result; }
                if (!pending.lease.consume(token, pcRequest, pcApk, uid, requestedUid, appUid, SystemClock.elapsedRealtime())) {
                    running.unlink(); return result;
                }
                internalPending = null; pending.close(false);
                internalRunning = running; internalError = "";
                if (terminal != null) {
                    if (running.terminal && directEnabled && extras.getBoolean("supportsUpdate")) {
                        running.terminalSession = terminal.remember(running.pid);
                        result.putString("terminalSession", running.terminalSession);
                    } else terminal.clear();
                }
                notifyBroker(true);
                // Binder ownership is the provider process, independent of the launching script.
                result.putBinder("owner", running.owner); result.putInt("appUid", appUid);
                // Private per-activation completion channel. Never accept a stale notice
                // as the exit of another session, and wait for Binder death as usual.
                result.putParcelable("idleNotice", InternalAdbBroker.frameworkReceiver(new ResultReceiver(null) {
                    @Override protected void onReceiveResult(int code, Bundle data) {
                        synchronized (internalLock) {
                            if (internalRunning != running) return;
                            if (terminal != null) terminal.clear();
                            internalRunning = null;
                            internalStopping = running;
                            internalError = "";
                        }
                    }
                }));
                if (pending.callback != null) pending.callback.send(0,
                        pending.lease.pc == null ? internalState(true) : new Bundle());
                return result;
            }
            throw new IllegalArgumentException("未知的内置ADB交接操作");
        }
    }

    private boolean waitingForTerminal() {
        return terminal != null && terminal.waiting(SystemClock.elapsedRealtime());
    }

    private boolean notificationConfirmed() {
        InternalAdbBroker.DemandHandler listener = InternalAdbBroker.demand;
        return listener != null && listener.terminalUpdateAllowed(getContext());
    }

    private Bundle requestTerminal(Bundle extras) {
        Bundle result = new Bundle();
        int uid = android.os.Process.myUid();
        String source = getContext().getApplicationInfo().sourceDir;
        if (Build.VERSION.SDK_INT < 30 || !InternalAdbPc.supported(getContext().getPackageName(), uid)
                || getContext().getApplicationInfo().uid != uid || extras.getInt("appUid", -1) != uid
                || source == null || !source.equals(extras.getString("pcApk"))) return result;
        java.io.File base = new java.io.File(source);
        if (!base.isFile() || base.canWrite()) return result;
        IBinder requester = extras.getBinder("owner");
        ResultReceiver callback = extras.getParcelable("callback");
        if (requester == null || callback == null || !requester.isBinderAlive()) return result;
        InternalAdbBroker.DemandHandler handler = InternalAdbBroker.demand;
        boolean connecting = handler != null && handler.connecting();
        synchronized (internalLock) {
            pruneInternal();
            if (!directEnabled || !internalSelected) return result;
            boolean resuming = extras.containsKey("previousSession");
            if (resuming) {
                String id = extras.getString("previousSession");
                if (terminal == null || !terminal.matches(Binder.getCallingPid(), id)) return result;
                if (!waitingForTerminal()) {
                    // Package replacement starts a new provider before dispatching the
                    // broadcast. The old process may ask first, but cannot open the gate.
                    result.putBoolean("notReady", true);
                    return result;
                }
                if (!notificationConfirmed() ||
                        !terminal.take(Binder.getCallingPid(), id, SystemClock.elapsedRealtime())) return result;
            } else if (waitingForTerminal()) {
                result.putBoolean("busy", true);
                return result;
            }
            if (internalRunning != null) {
                result.putBoolean("active", true);
                return result;
            }
            if (!InternalAdbPc.eligible(internalSelected, internalRunning != null, internalPending != null,
                    internalStopping != null, connecting)) {
                result.putBoolean("busy", true);
                return result;
            }
            InternalAdbPc request = new InternalAdbPc(getContext().getPackageName(), uid, source);
            InternalPending pending = new InternalPending(request, requester, callback);
            pending.resuming = resuming;
            try { requester.linkToDeath(pending, 0); } catch (RemoteException gone) { return result; }
            internalPending = pending;
            internalError = "";
            MAIN.postDelayed(pending, pending.lease.duration);
            result.putString("pcRequest", request.handoffId());
            return result;
        }
    }

    /** The permission is owned by local settings. A terminal cannot enable it. */
    org.json.JSONObject pcControl(InternalAdbPc.Action action) {
        int appUid = android.os.Process.myUid();
        if (Binder.getCallingUid() != appUid || Binder.getCallingPid() != android.os.Process.myPid()
                || !InternalAdbPc.supported(getContext().getPackageName(), appUid)
                || getContext().getApplicationInfo().uid != appUid)
            throw new SecurityException("请在本机主用户的应用中操作");
        synchronized (internalLock) {
            pruneInternal();
            if (action == InternalAdbPc.Action.UPDATE) {
                boolean waiting = internalSelected && directEnabled && terminal != null
                        && internalPending == null && internalRunning == null && internalStopping == null
                        && notificationConfirmed() && terminal.open(SystemClock.elapsedRealtime());
                if (waiting) MAIN.postDelayed(() -> {
                    synchronized (internalLock) {
                        if (terminal.candidate() && !waitingForTerminal()) terminal.clear();
                    }
                }, TerminalUpdateSession.WINDOW_MS);
                try { return new org.json.JSONObject().put("waiting", waiting); }
                catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
            }
            if (action != InternalAdbPc.Action.STATE) {
                boolean enable = action == InternalAdbPc.Action.ENABLE;
                if (enable && !internalSelected) throw new IllegalStateException("请先选择内置 ADB");
                if (enable != directEnabled) {
                    android.content.SharedPreferences prefs = getContext().getSharedPreferences("internal-adb-backend", 0);
                    if (!prefs.edit().putBoolean("terminalDirect", enable).commit()) {
                        prefs.edit().putBoolean("terminalDirect", directEnabled).apply();
                        throw new IllegalStateException("未能保存终端启动设置");
                    }
                    directEnabled = enable;
                    // A switch toggle does not terminate the connected process.
                    // Only re-arm the exact live session that received this ID.
                    if (enable && terminal != null && internalRunning != null
                            && internalRunning.terminalSession != null) {
                        terminal.remember(internalRunning.pid, internalRunning.terminalSession);
                    }
                }
                if (!enable && terminal != null) terminal.clear();
                if (!enable && internalPending != null && internalPending.lease.pc != null) {
                    internalPending.close(true);
                    internalPending = null;
                }
            }
            try {
                org.json.JSONObject state = new org.json.JSONObject().put("enabled", directEnabled);
                if (directEnabled) state.put("command", InternalAdbPc.command(appUid))
                        .put("phoneCommand", InternalAdbPc.phoneCommand(appUid));
                return state;
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }

    private void selectInternal(boolean selected) {
        if (internalSelected == selected) return;
        // Selection controls privileged routing after process death. Acknowledging an
        // asynchronous write could silently restore the old backend on a quick kill.
        if (!getContext().getSharedPreferences("internal-adb-backend", 0).edit().putBoolean("selected", selected).commit())
            throw new IllegalStateException("无法保存特权后端选择，当前后端未变更");
        internalSelected = selected;
    }

    private Bundle internalState(boolean includeService) {
        Bundle state = new Bundle();
        state.putBoolean("selected", internalSelected);
        state.putBoolean("starting", internalPending != null || waitingForTerminal());
        state.putBoolean("terminalUpdateCandidate", terminal != null && terminal.candidate()
                && internalSelected && directEnabled);
        state.putBoolean("active", internalRunning != null);
        state.putBoolean("stopping", internalStopping != null);
        state.putString("lastError", internalError);
        if (internalStopping != null) {
            state.putInt("stoppingPid", internalStopping.pid);
            state.putString("stopError", internalStopping.stopError);
        }
        if (internalRunning != null) {
            state.putString("activationSource", internalRunning.terminal ? "terminal" : "wireless");
            state.putBoolean("resumedAfterUpdate", internalRunning.resumed);
            state.putInt("backendUid", internalRunning.uid); state.putInt("pid", internalRunning.pid);
            state.putLong("startedAtElapsed", internalRunning.started);
            if (includeService) state.putBinder("service", internalRunning.service);
        }
        return state;
    }

    // No service calls or network operations while the provider is locked. Normal idle
    // completion and a manual stop move to internalStopping before the death callback.
    private void notifyBroker(boolean attached) {
        MAIN.post(() -> {
            InternalAdbBroker.DemandHandler listener = InternalAdbBroker.demand;
            if (listener != null) listener.brokerChanged(getContext().getApplicationContext(), attached);
        });
    }

    private void pruneInternal() {
        if (internalPending != null && (!internalPending.lease.valid(SystemClock.elapsedRealtime())
                || !internalPending.requester.isBinderAlive())) {
            internalPending.expire();
        }
        if (internalRunning != null && !internalRunning.service.isBinderAlive()) {
            if (terminal != null) terminal.clear();
            internalRunning.unlink(); internalRunning = null; internalError = "内置 ADB 服务意外断开";
            notifyBroker(false);
        }
        if (internalStopping != null && !internalStopping.service.isBinderAlive()) {
            internalStopping.unlink(); internalStopping = null;
        }
    }

    private void stopInternal(String reason) {
        if (terminal != null) terminal.clear();
        if (internalPending != null) { internalPending.close(true); internalPending = null; }
        InternalRunning old = internalRunning;
        if (old == null && internalStopping != null && !internalStopping.stopError.isEmpty()) old = internalStopping;
        internalRunning = null; internalError = reason;
        if (old != null) {
            // Keep the death subscription and provider-owned owner Binder until real
            // process death. Unlinking here leaves BpBinder::isBinderAlive's cached
            // mAlive flag stale and loses tracking of a broker still stopping.
            internalStopping = old;
            old.stopError = "";
            final InternalRunning stopping = old;
            // Never wait for a shell-process Binder on a UI/provider caller.
            Thread stopper = new Thread(() -> {
                try { IShizukuUserService.Stub.asInterface(stopping.service).destroy(); }
                catch (RemoteException | RuntimeException failure) {
                    synchronized (internalLock) {
                        if (internalStopping == stopping && stopping.service.isBinderAlive())
                            stopping.stopError = "内置ADB停止请求失败，请重试或重启应用";
                    }
                }
            }, "internal-adb-stop");
            stopper.setDaemon(true); stopper.start();
        }
    }

    private static String safeInternalError(String value) {
        // Do not persist arbitrary transport output: it may include a one-use token.
        if (value != null && value.startsWith("内置ADB启动超时")) return "内置ADB启动超时，请检查配对和连接端口";
        if (value != null && value.startsWith("内置ADB启动已取消")) return "内置ADB启动已取消";
        return "内置ADB启动失败，请检查配对和连接状态";
    }

    private final class InternalPending implements IBinder.DeathRecipient, Runnable {
        final InternalAdbPolicy.Lease lease;
        boolean resuming;
        final IBinder requester;
        final ResultReceiver callback;
        InternalPending(InternalAdbPc pc, IBinder requester, ResultReceiver callback) {
            lease = new InternalAdbPolicy.Lease(pc, SystemClock.elapsedRealtime());
            this.requester = requester;
            this.callback = callback;
        }
        InternalPending(String token, IBinder requester, ResultReceiver callback, long timeout) {
            lease = new InternalAdbPolicy.Lease(token, SystemClock.elapsedRealtime(), timeout);
            this.requester = requester; this.callback = callback;
        }
        @Override public void binderDied() { run(); }
        @Override public void run() {
            synchronized (internalLock) {
                if (internalPending == this) expire();
            }
        }
        void expire() {
            close(true);
            internalPending = null;
            internalError = "内置ADB启动超时或启动者已结束";
        }
        void close(boolean notify) {
            lease.cancel(); MAIN.removeCallbacks(this);
            if (callback != null) {
                try { requester.unlinkToDeath(this, 0); } catch (RuntimeException ignored) { }
                if (notify) callback.send(1, new Bundle());
            }
        }
    }

    private final class InternalRunning implements IBinder.DeathRecipient {
        final String activationToken;
        final IBinder service;
        final IBinder owner = new Binder();
        final int uid, pid;
        final long started = SystemClock.elapsedRealtime();
        String stopError = "";
        final boolean terminal, resumed;
        String terminalSession;
        InternalRunning(String token, IBinder service, int uid, int pid, boolean terminal, boolean resumed) {
            this.terminal = terminal; this.resumed = resumed;
            this.activationToken = token; this.service = service; this.uid = uid; this.pid = pid;
        }
        @Override public void binderDied() {
            synchronized (internalLock) {
                if (internalRunning == this) {
                    if (ShizukuCompatProvider.this.terminal != null) ShizukuCompatProvider.this.terminal.clear();
                    internalRunning = null;
                    internalError = "内置 ADB 服务意外断开";
                    notifyBroker(false);
                }
                if (internalStopping == this) internalStopping = null;
                unlink();
            }
        }
        void unlink() { try { service.unlinkToDeath(this, 0); } catch (RuntimeException ignored) { } }
    }
    private static void prune() {
        java.util.Iterator<Pending> iterator = PENDING.values().iterator();
        long now = SystemClock.elapsedRealtime();
        while (iterator.hasNext()) {
            Pending item = iterator.next();
            if (ShizukuCompatPolicy.expired(item.created,now) || !item.owner.pingBinder()) { iterator.remove(); item.unlink(); }
        }
    }
    private static final class Pending implements IBinder.DeathRecipient,Runnable {
        final String token; final IBinder owner; final ResultReceiver callback; final int expectedUid;
        final long created = SystemClock.elapsedRealtime();
        Pending(String token,IBinder owner,ResultReceiver callback,int expectedUid) {
            this.token=token;this.owner=owner;this.callback=callback;this.expectedUid=expectedUid;
        }
        public void binderDied() { run(); }
        public void run() { synchronized (PENDING) { if (PENDING.get(token)==this) { PENDING.remove(token); unlink(); } } }
        void unlink() { MAIN.removeCallbacks(this); try { owner.unlinkToDeath(this,0); } catch (RuntimeException ignored) { } }
    }
    public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order) { return null; }
    public String getType(Uri uri) { return null; }
    public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
    public int delete(Uri uri,String selection,String[] args) { throw new UnsupportedOperationException(); }
    public int update(Uri uri,ContentValues values,String selection,String[] args) { throw new UnsupportedOperationException(); }
}
