package com.stardust.autojs.runtime.api.shizuku;

import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** App-only shell broker. Bootstrap transport must already have system ADB trust. */
public final class InternalAdbBroker {
    public interface BootstrapTransport {
        /** Send this fixed command to the authenticated local device. Do not log it. */
        void execute(String shellCommand, long timeoutMillis) throws Exception;
    }

    private static final ThreadPoolExecutor LAUNCHER = new ThreadPoolExecutor(0, 2, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                Thread thread = new Thread(task, "internal-adb-bootstrap"); thread.setDaemon(true); return thread;
            });

    private InternalAdbBroker() { }

    /** Explicit activation selects this backend even when activation fails; no fallback. */
    public static JSONObject activate(Context context, BootstrapTransport transport, long timeoutMillis) {
        String token = UUID.randomUUID().toString();
        boolean registered = false, success = false;
        Future<?> launched = null;
        String failure = "内置ADB启动失败";
        try {
            requireWorker();
            if (context == null || transport == null) throw new IOException("缺少内置ADB启动参数");
            long duration = InternalAdbPolicy.timeout(timeoutMillis);
            long deadline = SystemClock.elapsedRealtime() + duration;
            String apk = context.getApplicationInfo().sourceDir;
            File installed = new File(apk);
            if (!installed.isFile() || installed.canWrite()) throw new IOException("内置ADB必须使用已安装的只读APK");
            CountDownLatch attached = new CountDownLatch(1);
            // This owner only covers the pending activation. The provider owns the running broker.
            IBinder owner = new Binder();
            Bundle request = new Bundle();
            request.putString("token", token);
            request.putBinder("owner", owner);
            request.putLong("timeoutMillis", duration);
            ResultReceiver callback = new ResultReceiver(null) {
                @Override protected void onReceiveResult(int resultCode, Bundle data) { attached.countDown(); }
            };
            // Cross-process Bundle unparcelling must see the framework base class,
            // not this anonymous callback subclass from the client class loader.
            Parcel parcel = Parcel.obtain();
            try {
                callback.writeToParcel(parcel, 0); parcel.setDataPosition(0);
                request.putParcelable("callback", ResultReceiver.CREATOR.createFromParcel(parcel));
            } finally { parcel.recycle(); }
            Bundle admission = call(context, "internal_register", request);
            if (admission.getBoolean("active")) return json(admission);
            if (!admission.getBoolean("registered")) {
                return json(admission, admission.getBoolean("stopping") ? "内置ADB正在停止，请稍后再试" : "内置ADB正在启动，请稍后再试");
            }
            registered = true;
            String command = InternalAdbPolicy.command(apk, authority(context), context.getApplicationInfo().uid, token);
            launched = LAUNCHER.submit(() -> {
                try { transport.execute(command, left(deadline)); }
                catch (Exception error) { throw new BootstrapFailure(error); }
            });
            launched.get(left(deadline), TimeUnit.MILLISECONDS);
            if (!attached.await(left(deadline), TimeUnit.MILLISECONDS)) throw new TimeoutException();
            Bundle state = call(context, "internal_get", new Bundle());
            if (!state.getBoolean("active") || state.getBinder("service") == null)
                throw new IOException("内置ADB交接已失效");
            success = true;
            return json(state);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); failure = "内置ADB启动已取消";
        } catch (TimeoutException error) {
            failure = "内置ADB启动超时，请确认无线调试连接端口";
        } catch (Throwable error) {
            // Transport failures may contain the command/token. Never expose their message.
            failure = "内置ADB启动失败（" + error.getClass().getSimpleName() + "），请检查配对和连接状态";
        } finally {
            if (!success && launched != null) {
                launched.cancel(true);
                if (launched instanceof Runnable) LAUNCHER.remove((Runnable) launched);
            }
            if (registered) {
                Bundle cancel = new Bundle(); cancel.putString("token", token);
                cancel.putBoolean("stopAttached", !success); cancel.putString("error", success ? "" : failure);
                try { call(context, "internal_cancel", cancel); } catch (RuntimeException ignored) { }
            }
        }
        return json(readState(context), failure);
    }

    /** Provider metadata only: no shell commands, remote service transactions or waits. */
    public static JSONObject status(Context context) { return json(readState(context)); }

    public static boolean isSelected(Context context) {
        // Fail closed if the authority cannot be read; a lookup failure is not consent
        // to route a previously selected privileged backend somewhere else.
        return call(context, "internal_status", new Bundle()).getBoolean("selected");
    }

    public static void setSelected(Context context, boolean value) {
        Bundle request = new Bundle(); request.putBoolean("selected", value);
        call(context, "internal_select", request);
    }

    /** Does not launch or fall back to another provider. Pending activation is bounded. */
    public static IShizukuUserService connect(Context context, long timeoutMillis) throws IOException {
        requireWorker();
        long deadline = SystemClock.elapsedRealtime() + InternalAdbPolicy.timeout(timeoutMillis);
        while (true) {
            final Bundle state;
            try { state = call(context, "internal_get", new Bundle()); }
            catch (RuntimeException error) { throw new IOException("内置ADB状态不可用", error); }
            IBinder service = state.getBinder("service");
            if (state.getBoolean("active") && state.getInt("backendUid", -1) == InternalAdbPolicy.SHELL_UID
                    && service != null && service.isBinderAlive()) return IShizukuUserService.Stub.asInterface(service);
            if (!state.getBoolean("starting")) {
                String error = state.getString("lastError", "");
                throw new IOException(error.isEmpty() ? "内置ADB尚未激活，请先在设置中配对并启动" : error);
            }
            long remaining = left(deadline);
            try { Thread.sleep(Math.min(25, remaining)); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("等待内置ADB已取消", error); }
        }
    }

    public static void stop(Context context) { call(context, "internal_stop", new Bundle()); }

    private static String authority(Context context) { return context.getPackageName() + ".shizuku.exec"; }

    private static Bundle call(Context context, String method, Bundle request) {
        if (context == null) throw new IllegalStateException("内置ADB缺少应用Context");
        Bundle result = context.getContentResolver().call(Uri.parse("content://" + authority(context)), method, null, request);
        if (result == null) throw new IllegalStateException("内置ADB交接Provider未响应");
        return result;
    }

    private static Bundle readState(Context context) {
        try { return call(context, "internal_status", new Bundle()); }
        catch (RuntimeException error) {
            Bundle failed = new Bundle(); failed.putString("lastError", "内置ADB交接Provider不可用"); return failed;
        }
    }

    private static JSONObject json(Bundle state) { return json(state, null); }

    private static JSONObject json(Bundle state, String errorOverride) {
        JSONObject result = new JSONObject();
        boolean active = state.getBoolean("active") && state.getInt("backendUid", -1) == InternalAdbPolicy.SHELL_UID;
        String error = errorOverride == null ? state.getString("lastError", "") : errorOverride;
        try {
            result.put("provider", "internal-adb"); result.put("selected", state.getBoolean("selected"));
            result.put("active", active); result.put("available", active); result.put("binderAlive", active);
            result.put("permissionGranted", active); result.put("starting", state.getBoolean("starting"));
            result.put("stopping", state.getBoolean("stopping"));
            result.put("state", active ? "active" : state.getBoolean("starting") ? "starting" : state.getBoolean("stopping") ? "stopping" : "inactive");
            result.put("stoppingPid", state.getBoolean("stopping") ? state.getInt("stoppingPid") : JSONObject.NULL);
            result.put("stopError", state.getString("stopError", ""));
            result.put("uid", active ? InternalAdbPolicy.SHELL_UID : JSONObject.NULL);
            result.put("backendUid", active ? InternalAdbPolicy.SHELL_UID : JSONObject.NULL);
            result.put("pid", active ? state.getInt("pid") : JSONObject.NULL);
            result.put("startedAtElapsed", active ? state.getLong("startedAtElapsed") : JSONObject.NULL);
            result.put("error", error); result.put("lastError", error);
        } catch (JSONException ignored) { }
        return result;
    }

    private static void requireWorker() throws IOException {
        if (Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper())
            throw new IOException("内置ADB启动和命令连接必须在工作线程执行");
    }

    private static long left(long deadline) throws IOException {
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (remaining <= 0) throw new IOException("内置ADB启动或连接超时");
        return remaining;
    }

    private static final class BootstrapFailure extends RuntimeException {
        BootstrapFailure(Throwable cause) { super(cause); }
    }
}
