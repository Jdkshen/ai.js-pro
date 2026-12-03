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
    private InternalPending internalPending;
    private InternalRunning internalRunning;
    private InternalRunning internalStopping;
    private boolean internalSelected;
    private String internalError = "";

    public boolean onCreate() {
        internalSelected = getContext().getSharedPreferences("internal-adb-backend", 0).getBoolean("selected", false);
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
        if (!"internal_attach".equals(method) && uid != android.os.Process.myUid())
            throw new SecurityException("内置ADB仅服务本应用UID");
        extras.setClassLoader(ResultReceiver.class.getClassLoader());
        synchronized (internalLock) {
            pruneInternal();
            if ("internal_status".equals(method)) return internalState(false);
            if ("internal_get".equals(method)) return internalState(true);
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
            if (!ShizukuCompatPolicy.validToken(token)) throw new SecurityException("无效的内置ADB交接令牌");
            if ("internal_register".equals(method)) {
                selectInternal(true);
                if (internalRunning != null || internalPending != null || internalStopping != null) return internalState(false);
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
                if (internalPending != null && token.equals(internalPending.lease.token)) {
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
                if (!internalSelected || pending == null || service == null || !service.isBinderAlive()
                        || !pending.requester.isBinderAlive()
                        || !InternalAdbPolicy.acceptsAttach(uid, extras.getInt("appUid", -1), appUid)
                        || !pending.lease.valid(SystemClock.elapsedRealtime()) || !pending.lease.token.equals(token)) return result;
                InternalRunning running = new InternalRunning(token, service, uid, Binder.getCallingPid());
                try { service.linkToDeath(running, 0); } catch (RemoteException failure) { return result; }
                if (!pending.lease.consume(token, uid, extras.getInt("appUid", -1), appUid, SystemClock.elapsedRealtime())) {
                    running.unlink(); return result;
                }
                internalPending = null; pending.close(false);
                internalRunning = running; internalError = "";
                // Binder ownership is the provider process, independent of the launching script.
                result.putBinder("owner", running.owner); result.putInt("appUid", appUid);
                Bundle ready = internalState(true); pending.callback.send(0, ready);
                return result;
            }
            throw new IllegalArgumentException("未知的内置ADB交接操作");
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
        state.putBoolean("starting", internalPending != null);
        state.putBoolean("active", internalRunning != null);
        state.putBoolean("stopping", internalStopping != null);
        state.putString("lastError", internalError);
        if (internalStopping != null) {
            state.putInt("stoppingPid", internalStopping.pid);
            state.putString("stopError", internalStopping.stopError);
        }
        if (internalRunning != null) {
            state.putInt("backendUid", internalRunning.uid); state.putInt("pid", internalRunning.pid);
            state.putLong("startedAtElapsed", internalRunning.started);
            if (includeService) state.putBinder("service", internalRunning.service);
        }
        return state;
    }

    private void pruneInternal() {
        if (internalPending != null && (!internalPending.lease.valid(SystemClock.elapsedRealtime())
                || !internalPending.requester.isBinderAlive())) {
            internalPending.close(true); internalPending = null; internalError = "内置ADB启动超时或启动者已结束";
        }
        if (internalRunning != null && !internalRunning.service.isBinderAlive()) {
            internalRunning.unlink(); internalRunning = null; internalError = "内置ADB进程已断开，请重新启动";
        }
        if (internalStopping != null && !internalStopping.service.isBinderAlive()) {
            internalStopping.unlink(); internalStopping = null;
        }
    }

    private void stopInternal(String reason) {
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
        final IBinder requester;
        final ResultReceiver callback;
        InternalPending(String token, IBinder requester, ResultReceiver callback, long timeout) {
            lease = new InternalAdbPolicy.Lease(token, SystemClock.elapsedRealtime(), timeout);
            this.requester = requester; this.callback = callback;
        }
        @Override public void binderDied() { run(); }
        @Override public void run() {
            synchronized (internalLock) {
                if (internalPending == this) {
                    close(true); internalPending = null; internalError = "内置ADB启动超时或启动者已结束";
                }
            }
        }
        void close(boolean notify) {
            lease.cancel(); MAIN.removeCallbacks(this);
            try { requester.unlinkToDeath(this, 0); } catch (RuntimeException ignored) { }
            if (notify) callback.send(1, new Bundle());
        }
    }

    private final class InternalRunning implements IBinder.DeathRecipient {
        final String activationToken;
        final IBinder service;
        final IBinder owner = new Binder();
        final int uid, pid;
        final long started = SystemClock.elapsedRealtime();
        String stopError = "";
        InternalRunning(String token, IBinder service, int uid, int pid) {
            this.activationToken = token; this.service = service; this.uid = uid; this.pid = pid;
        }
        @Override public void binderDied() {
            synchronized (internalLock) {
                if (internalRunning == this) { internalRunning = null; internalError = "内置ADB进程已断开，请重新启动"; }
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
