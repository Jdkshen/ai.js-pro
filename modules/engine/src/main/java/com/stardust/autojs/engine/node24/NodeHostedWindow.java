package com.stardust.autojs.engine.node24;

import android.app.Activity;
import com.stardust.autojs.execution.HostedPageBackground;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.RequiresApi;

import com.stardust.autojs.execution.ViewHostActivityOwner;
import com.stardust.autojs.execution.HostedSpinnerDialog;

import org.json.JSONObject;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One slot owns one Node job. Keep the Activity and its real Views in that slot.
 * On Android 11+ only a SurfacePackage crosses to the existing :script window.
 * API 26-29 retains its separate, mutually exclusive legacy overlay.
 */
public final class NodeHostedWindow {
    private NodeHostedWindow() {}
    private static final String TAG = "NodeHostedWindow";
    static final int BACK = 1;
    static final int INPUT_VISIBILITY = 2;
    private static volatile Session active;

    public static synchronized void begin(String ticket) {
        if (ticket == null || ticket.trim().isEmpty()) throw new IllegalArgumentException("Missing Node host ticket");
        if (active != null) throw new IllegalStateException("Node slot already hosts a script");
        active = new Session(ticket);
    }

    public static void end(String ticket) {
        Session s;
        synchronized (NodeHostedWindow.class) {
            s = active;
            if (s == null || !s.ticket.equals(ticket)) return;
            active = null;
        }
        s.ready(false);
        Runnable release = () -> s.detach(false);
        if (Looper.myLooper() == Looper.getMainLooper()) release.run();
        else new Handler(Looper.getMainLooper()).post(release);
    }

    static String ticket() {
        Session s = active;
        return s == null ? null : s.ticket;
    }

    public static android.widget.FrameLayout alertPlane(Activity owner) {
        Session s = active;
        return s != null && s.owner == owner && s.ready && s.panel != null && !s.restored
                && s.restoreError == null && NodeUiLocalSession.ownsHostedActivity(owner, s.ticket)
                ? s.panel.plane : null;
    }

    public static void alertChanged(Activity owner) {
        Session s = active;
        if (s != null && s.owner == owner) s.dialogs.syncFocus();
    }

    public static boolean showSpinner(Activity owner, android.widget.Spinner spinner) {
        Session s = active;
        return s != null && s.owner == owner && s.ready && s.panel != null && !s.restored
                && s.restoreError == null && NodeUiLocalSession.ownsHostedActivity(owner, s.ticket)
                && s.dialogs.showSpinner(spinner);
    }

    static JSONObject dialog(JSONObject request) throws Exception {
        Session s = active;
        if (s == null) return null;
        return s.dialogs.show(request, () -> active == s && s.ready && !s.restored && s.restoreError == null
                && NodeUiLocalSession.ownsHostedActivity(s.owner, s.ticket) ? s.owner : null);
    }

    static void launchLocal(Context context, Intent intent, String ticket, String token) {
        if (ticket == null || !ticket.equals(ticket())) throw new IllegalStateException("Node host expired");
        if (Build.VERSION.SDK_INT < 26 || (Build.VERSION.SDK_INT < 30 && !Settings.canDrawOverlays(context)))
            throw new IllegalStateException("Node 托管需要 Android 8 以上版本和悬浮窗权限");
        ViewHostActivityOwner.launch(context, intent, error -> NodeUiLocalSession.failed(token, error));
    }

    public static boolean attached(String ticket, Activity owner, View root) {
        if (ticket == null) return true;
        Session s = active;
        if (s == null || !s.ticket.equals(ticket)) return false;
        if (s.owner != null) s.detach(true);
        s.owner = owner;
        s.root = root;
        s.rehost();
        s.ready(true);
        return true;
    }

    public static void contentChanged(Activity owner, View root) {
        Session s = active;
        if (s == null || s.owner != owner || s.root == root) return;
        s.detach(true);
        s.owner = owner;
        s.root = root;
        s.rehost();
        s.ready(true);
    }

    public static View hostedRoot(Activity owner) {
        Session s = active;
        return s != null && s.owner == owner && s.panel != null ? s.root : null;
    }

    public static void detached(Activity owner, boolean recreating) {
        Session s = active;
        if (s != null && owner != null && s.owner == owner) s.detach(recreating);
    }

    /** An endpoint is accepted only from an authenticated, ticket-scoped host command. */
    private static final class Endpoint {
        final IBinder token;
        final Messenger client;

        Endpoint(IBinder token, Messenger client) {
            this.token = token;
            this.client = client;
        }
    }

    private static final class Session {
        final String ticket;
        final NodeHostedDialogs dialogs = new NodeHostedDialogs();
        private volatile boolean ready;
        Activity owner;
        View root;
        Panel panel;
        boolean reattach;
        boolean restored;
        String restoreError;
        Endpoint endpoint;
        Object mountClaim;
        int width, height, x, y;
        boolean positioned;
        String mode = "scale";
        Session(String ticket) { this.ticket = ticket; }

        synchronized void ready(boolean value) { ready = value; notifyAll(); }

        synchronized boolean awaitReady(long deadline) throws InterruptedException {
            while (active == this && !ready) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                wait(left);
            }
            return active == this && ready;
        }

        void detach(boolean recreating) {
            ready(false);
            dialogs.closeAll();
            reattach = recreating && restoreError == null && (panel != null || reattach);
            restoreError = null;
            if (!reattach) clearMount();
            if (panel != null) {
                try { panel.remove(false); }
                catch (RuntimeException error) { Log.w(TAG,"Detach of Node overlay failed",error); }
                panel = null;
            }
            owner = null;
            root = null;
        }

        void rehost() {
            if (!reattach || active != this) return;
            reattach = false;
            try { host(mountClaim, endpoint); }
            catch (RuntimeException e) { clearMount(); Log.w(TAG,"Cannot rehost recreated content",e); }
        }

        void clearMount() {
            reattach = false;
            endpoint = null;
            mountClaim = null;
        }

        void host(Object claim, Endpoint target) {
            if (restoreError != null) throw new RestoreFailure(restoreError);
            Panel next;
            if (Build.VERSION.SDK_INT >= 30) {
                if (target == null) throw new IllegalStateException("缺少托管窗口的 SurfaceView");
                if (panel != null && endpoint != null && endpoint.token.equals(target.token)
                        && endpoint.client.equals(target.client)) {
                    ((EmbeddedPanel) panel).publish(target);
                    endpoint = target;
                    return;
                }
                if (panel != null) restore();
                next = new EmbeddedPanel(this, target);
            } else {
                if (panel != null) return;
                if (Build.VERSION.SDK_INT < 26 || !Settings.canDrawOverlays(owner))
                    throw new IllegalStateException("请先手动授予悬浮窗权限");
                next = new LegacyPanel(this);
            }
            try {
                next.add();
                if (active != this || owner != next.owner || root != next.root)
                    throw new IllegalStateException("Node host changed during attach");
                dialogs.mount(next.plane, next::modal);
                panel = next;
                restored = false;
                endpoint = target;
                mountClaim = claim;
            } catch (RuntimeException | Error e) {
                dialogs.closeAll();
                clearMount();
                try { next.remove(true); }
                catch (RuntimeException rollback) {
                    e.addSuppressed(rollback);
                    // Keep the only copy of the original parent if the host rejected rollback.
                    if (active == this && owner == next.owner && root == next.root) {
                        panel = next;
                        endpoint = target;
                        restored = false;
                        restoreError = rollback.toString();
                    } else next.remove(false);
                }
                throw e;
            }
        }

        void restore() {
            Panel returning = panel;
            try {
                if (returning != null) returning.requireOwner();
                dialogs.closeAll();
                if (returning != null) returning.remove(true);
                if (panel != returning) throw new IllegalStateException("Node 托管目标已切换");
                panel = null;
                restoreError = null;
                restored = true;
                clearMount();
            } catch (RuntimeException failure) {
                if (panel == returning && returning != null) restoreError = failure.toString();
                throw new RestoreFailure("Node 还原未确认，请检查状态并重试: " + failure);
            }
        }

        JSONObject state() throws Exception {
            JSONObject info = new JSONObject().put("active", active == this).put("ready", ready)
                    .put("hosted", panel != null || reattach).put("mode", mode).put("launchBehind", true)
                    .put("mounted", panel != null && panel.attachedToPlane())
                    .put("restored", restored).put("restorePending", restoreError != null)
                    .put("restoreError",restoreError).put("processId", android.os.Process.myPid());
            if (panel != null) {
                info.put("widthPx", panel.w).put("heightPx", panel.h)
                        .put("naturalWidthPx", panel.nw).put("naturalHeightPx", panel.nh)
                        .put("embedded", endpoint != null);
                if (endpoint == null) info.put("x", x).put("y", y);
            }
            return info;
        }
    }

    private static final class RestoreFailure extends IllegalStateException {
        RestoreFailure(String message) { super(message); }
    }

    private static String fail(String code, String message) {
        return "{\"ok\":false,\"error\":{\"code\":" + JSONObject.quote(code)
                + ",\"message\":" + JSONObject.quote(message == null ? code : message) + "}}";
    }

    // A modern caller can never opt into a second overlay by omitting or
    // partially populating the Binder fields in its request.
    static boolean missingEndpoint(int sdk, Object token, Object receiver) {
        return sdk >= 30 && (token == null || receiver == null);
    }

    /** Binder worker only. Canceled queued work cannot attach a panel to the next job. */
    public static String command(String ticket, String requestJson, long timeoutMs) {
        return command(ticket, requestJson, timeoutMs, null);
    }

    public static String command(String ticket, String requestJson, long timeoutMs, Bundle transport) {
        Session s = active;
        if (s == null || !s.ticket.equals(ticket)) return fail("TARGET_GONE", "Node 托管任务已失效");
        if (Looper.myLooper() == Looper.getMainLooper()) return fail("INVALID_THREAD", "不能在主线程等待");
        long deadline = SystemClock.elapsedRealtime() + Math.min(30000L, Math.max(0L,timeoutMs));
        boolean posted = false;
        try {
            JSONObject request = new JSONObject(requestJson);
            String action = request.getString("action");
            JSONObject p = request.optJSONObject("params");
            if (p == null) p = new JSONObject();
            if ("snap".equals(action) && p.optBoolean("whole") && Build.VERSION.SDK_INT < 30)
                return fail("VIEWHOST_WHOLE_UNSUPPORTED", "Node 整窗截图需要 Android 11 及以上版本");
            Endpoint endpoint = null;
            if ("host".equals(action)) {
                if (Build.VERSION.SDK_INT >= 30) {
                    IBinder token = transport == null ? null : transport.getBinder("vhToken");
                    Messenger client = transport == null ? null : transport.getParcelable("vhClient");
                    if (missingEndpoint(Build.VERSION.SDK_INT, token, client))
                        return fail("VIEWHOST_SURFACE_MISSING", "托管窗口尚未就绪");
                    endpoint = new Endpoint(token, client);
                }
                if (!s.awaitReady(deadline))
                    return fail(active == s ? "VIEW_NOT_READY" : "TARGET_GONE", "未等到当前 Node 界面");
            }
            if (active != s) return fail("TARGET_GONE","Node 托管任务已失效");
            Call call = new Call(s, action, p, deadline, endpoint);
            Handler main = new Handler(Looper.getMainLooper());
            FutureTask<JSONObject> task = new FutureTask<>(call::run);
            if (!main.post(task)) return fail("TARGET_GONE", "主线程不可用");
            posted = true;
            boolean accepted = false;
            try {
                JSONObject result = task.get(Math.max(0L, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
                if (call.host != null && (!call.host.signal.await(
                        Math.max(0L,deadline - SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS)
                        || !call.host.mounted)) {
                    return fail("VIEW_NOT_READY", "Node 内容尚未挂入托管窗口");
                }
                if (call.host != null) result.put("mounted", true);
                // A click listener can close its own activity before Binder sends the acknowledgement.
                if ("tap".equals(action) || "setText".equals(action) || "scroll".equals(action)) {
                    if (result.has("code")) return new JSONObject().put("ok", false).put("error", result).toString();
                } else if (active != s) return fail("TARGET_GONE", "Node 托管任务已失效");
                if (call.bitmap != null) {
                    Bitmap captured = call.bitmap;
                    call.bitmap = null;
                    result = NodeHostedActions.writePng(captured, p,
                            () -> active == s && !call.cancelled && SystemClock.elapsedRealtime() < deadline)
                            .put("dialog", call.dialog)
                            .put("whole", p.optBoolean("whole"));
                }
                String reply = new JSONObject().put("ok", true).put("data", result).toString();
                accepted = true;
                return reply;
            } finally {
                if (!accepted) {
                    call.cancelled = true;
                    task.cancel(false);
                    main.removeCallbacks(task);
                    main.post(call::discard);
                }
            }
        } catch (TimeoutException timeout) {
            return NodeHostedCommands.timeout(posted);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return NodeHostedCommands.error("VIEWHOST_INTERRUPTED", "Node 托管请求已取消，请先检查状态", posted);
        } catch (Exception error) {
            Throwable reason = error instanceof ExecutionException ? error.getCause() : error;
            if (reason instanceof RestoreFailure) return fail("RESTORE_FAILED", reason.getMessage());
            return fail("NODE_VIEWHOST_ERROR", reason == null ? null : reason.getMessage());
        }
    }

    private static final class Call {
        final Session s;
        final String action;
        final JSONObject params;
        final long deadline;
        final Endpoint endpoint;
        volatile boolean cancelled;
        final Object claim = new Object();
        Bitmap bitmap;
        boolean dialog;
        Panel host;
        Call(Session s, String action, JSONObject params, long deadline, Endpoint endpoint) {
            this.s = s; this.action = action; this.params = params; this.deadline = deadline;
            this.endpoint = endpoint;
        }
        JSONObject run() throws Exception {
            if (cancelled || active != s || SystemClock.elapsedRealtime() >= deadline)
                throw new IllegalStateException("Node 托管请求已过期");
            if ("state".equals(action)) return s.state();
            // A restore between detach(true) and the new Activity must cancel
            // the pending remount even though no root is currently attached.
            if ("restore".equals(action)) { s.restore(); return s.state().put("restored",true); }
            if (!s.ready || s.root == null || s.owner == null || s.owner.isFinishing() || s.owner.isDestroyed())
                throw new IllegalStateException("Node UI 已关闭");
            if ("host".equals(action)) {
                if (s.panel == null && params.has("widthPx")) s.width = Math.max(1, params.getInt("widthPx"));
                s.host(claim, endpoint);
                host = s.panel;
                return s.state();
            }
            if (s.restoreError != null) throw new RestoreFailure(s.restoreError);
            if (s.panel == null || !s.panel.attachedToPlane())
                throw new IllegalStateException("Node 托管界面未挂载");
            switch (action) {
                case "resize":
                    s.panel.resize(params.getInt("widthPx"), params.optInt("heightPx",0), s.mode);
                    return s.state();
                case "fit":
                    s.panel.resize(s.width,s.height,params.getString("mode"));
                    return s.state();
                case "snap":
                    View snapshot = s.dialogs.surface(s.root);
                    dialog = snapshot != s.root;
                    // The parent renders its own chrome around this plane. Plain
                    // snap stays in the natural pixels of the interaction target.
                    boolean whole = params.optBoolean("whole");
                    bitmap = NodeHostedActions.capture(whole ? s.panel.plane : snapshot,
                            whole || dialog ? Color.TRANSPARENT : s.panel.pageColor);
                    return null;
                case "tap":
                    Panel panel = s.panel;
                    View target = s.dialogs.surface(s.root);
                    return ViewHostTap.post(target, s.owner, params, deadline,
                            () -> !cancelled && active == s && s.ready && s.panel == panel
                                    && s.root == panel.root && s.owner == panel.owner
                                    && s.dialogs.current(s.root, target)
                                    && NodeUiLocalSession.ownsHostedActivity(panel.owner, s.ticket))
                            .put("dialog", target != s.root);
                case "query": case "setText": case "scroll":
                    View surface = s.dialogs.surface(s.root);
                    return NodeHostedActions.perform(surface, action, params).put("dialog", surface != s.root);
                default: throw new IllegalArgumentException("未知 Node 托管操作");
            }
        }
        void discard() {
            if (bitmap != null) { bitmap.recycle(); bitmap = null; }
            if (s.mountClaim == claim) {
                try { s.restore(); } catch (RuntimeException e) { Log.w(TAG, "Rollback failed", e); }
            }
        }
    }

    /** Content size only. The handle does not consume script pixels. */
    static int[] bounds(int nw, int nh, int maxW, int maxH, int width, int height, String mode) {
        if (nw <= 0 || nh <= 0 || maxW <= 0 || maxH <= 0 || width <= 0 || height < 0)
            throw new IllegalArgumentException("无效的托管尺寸");
        if (!"scale".equals(mode) && !"stretch".equals(mode))
            throw new IllegalArgumentException("mode 必须为 scale 或 stretch");
        int w = Math.min(width, maxW);
        int h = height == 0 ? maxH : Math.min(height, maxH);
        if (height == 0 || "scale".equals(mode)) {
            double scale = Math.min((double) w / nw, (double) h / nh);
            w = Math.max(1, (int) Math.round(nw * scale));
            h = Math.max(1, (int) Math.round(nh * scale));
        }
        return new int[]{w, h};
    }

    static void checkOriginal(Object parent, Object original, int index, int expected,
                              Object params, Object originalParams) {
        if (original == null || parent != original || index < 0 || index != expected || params != originalParams)
            throw new IllegalStateException("Node 原容器、位置或布局参数未恢复");
    }

    private abstract static class Panel implements View.OnAttachStateChangeListener {
        final Session s;
        final Activity owner;
        final View root;
        final ViewGroup original;
        final View originalRoot;
        final ViewGroup.LayoutParams originalParams;
        final int index, nw, nh;
        final FrameLayout plane;
        final int pageColor;
        final DisplayMetrics metrics;
        final CountDownLatch signal = new CountDownLatch(1);
        volatile boolean mounted;
        int w, h;

        Panel(Session session) {
            this.s = session;
            owner = s.owner;
            root = s.root;
            if (!(root.getParent() instanceof ViewGroup)) throw new IllegalStateException("Node 布局尚未挂载");
            original = (ViewGroup) root.getParent();
            originalRoot = original.getRootView();
            index = original.indexOfChild(root);
            if (index < 0) throw new IllegalStateException("Node 原容器未包含当前布局");
            originalParams = root.getLayoutParams();
            metrics = owner.getResources().getDisplayMetrics();
            nw = original.getWidth() > 0 ? original.getWidth() : metrics.widthPixels;
            nh = original.getHeight() > 0 ? original.getHeight() : metrics.heightPixels;
            plane = new FrameLayout(owner);
            if (Build.VERSION.SDK_INT >= 26 && owner.getParent() instanceof ViewHostActivityOwner) {
                plane.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            }
            pageColor = HostedPageBackground.color(owner);
            plane.setBackgroundColor(pageColor);
        }

        void copyViewTreeOwners(View container) {
            View decor = owner.getWindow().getDecorView();
            for (String id : new String[]{"view_tree_lifecycle_owner","view_tree_view_model_store_owner",
                    "view_tree_saved_state_registry_owner","view_tree_on_back_pressed_dispatcher_owner"}) {
                int key = owner.getResources().getIdentifier(id,"id",owner.getPackageName());
                if (key != 0 && decor.getTag(key) != null) container.setTag(key,decor.getTag(key));
            }
        }

        @Override public void onViewAttachedToWindow(View view) {
            mounted = true;
            signal.countDown();
        }

        @Override public void onViewDetachedFromWindow(View view) { mounted = false; }

        final void add() {
            original.removeView(root);
            root.addOnAttachStateChangeListener(this);
            plane.addView(root, new FrameLayout.LayoutParams(-1,-1));
            // A behind Activity has not necessarily received its first layout.
            plane.measure(View.MeasureSpec.makeMeasureSpec(nw,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(nh,View.MeasureSpec.EXACTLY));
            plane.layout(0,0,nw,nh);
            mount();
        }

        final boolean attachedToPlane() {
            return mounted && root.getParent() == plane && root.isAttachedToWindow();
        }

        final void requireOwner() {
            // This Activity is deliberately windowless. Its original hierarchy,
            // not WMS visibility, proves where this particular root belongs.
            if (s != active || owner != s.owner || root != s.root || owner.isFinishing()
                    || owner.isDestroyed() || original.getRootView() != originalRoot)
                throw new IllegalStateException("Node 原界面已更换或关闭");
            if (root.getParent() != null && root.getParent() != plane && root.getParent() != original)
                throw new IllegalStateException("Node 布局已移入其他容器");
        }

        final void remove(boolean restore) {
            if (restore) requireOwner();
            root.removeOnAttachStateChangeListener(this);
            mounted = false;
            signal.countDown();
            if (!restore) {
                try {
                    if (root.getParent() == plane) plane.removeView(root);
                } finally { release(); }
                return;
            }
            try {
                if (root.getParent() == plane) plane.removeView(root);
                requireOwner();
                if (root.getParent() == null)
                    original.addView(root, Math.min(index, original.getChildCount()), originalParams);
                requireOwner();
                checkOriginal(root.getParent(), original, original.indexOfChild(root),
                        Math.min(index, original.getChildCount() - 1), root.getLayoutParams(), originalParams);
                release();
            } catch (RuntimeException rejected) {
                // Restore can be retried even if addView or the overlay removal failed.
                if (s == active && s.owner == owner && s.root == root &&
                        (root.getParent() == null || root.getParent() == plane)) {
                    root.addOnAttachStateChangeListener(this);
                    if (root.getParent() == null) {
                        try { plane.addView(root, new FrameLayout.LayoutParams(-1,-1)); }
                        catch (RuntimeException retry) { rejected.addSuppressed(retry); }
                    }
                    mounted = root.getParent() == plane && root.isAttachedToWindow();
                }
                throw rejected;
            }
        }

        abstract void mount();
        abstract void release();
        void modal(boolean active) { /* Embedded panels inherit their tab's input focus. */ }
        void resize(int width, int height, String mode) {
            throw new IllegalStateException("嵌入式托管尺寸由主窗口控制");
        }
    }

    /** Keep real Views, callbacks and snapshots in the Node slot. The host
     * applies the same visual transform as for its local Rhino and QuickJS tabs. */
    @RequiresApi(30)
    private static final class EmbeddedPanel extends Panel implements
            ViewTreeObserver.OnGlobalFocusChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
        private final Endpoint target;
        private SurfaceControlViewHost surface;
        private EditText editor;
        private boolean modal, requested, paused, awaitingFocus;
        private Runnable pendingIme;

        EmbeddedPanel(Session session, Endpoint target) {
            super(session);
            this.target = target;
            w = nw;
            h = nh;
            copyViewTreeOwners(plane);
        }

        @SuppressWarnings("deprecation")
        @Override void mount() {
            surface = new SurfaceControlViewHost(owner, owner.getWindowManager().getDefaultDisplay(), target.token);
            surface.setView(plane, nw, nh);
            publish(target);
            ViewTreeObserver observer = plane.getViewTreeObserver();
            observer.addOnGlobalFocusChangeListener(this);
            observer.addOnWindowFocusChangeListener(this);
            onGlobalFocusChanged(null, plane.findFocus());
        }

        @Override public void onGlobalFocusChanged(View oldFocus, View newFocus) {
            if (paused) return;
            EditText next = newFocus instanceof EditText ? (EditText) newFocus : null;
            if (next != null && (!next.isEnabled() || !next.onCheckIsTextEditor()
                    || !next.getShowSoftInputOnFocus())) next = null;
            if (editor == next) return;
            cancelIme();
            editor = next;
            syncInput();
            if (next != null) showKeyboard(next);
        }

        @Override void modal(boolean visible) {
            // Back must go to the active hosted dialog even without a text field.
            modal = visible;
            syncInput();
        }

        private void syncInput() {
            boolean wanted = !paused && (modal || editor != null);
            if (wanted == requested) return;
            requested = wanted;
            sendEditor(wanted);
        }

        private void sendEditor(boolean focused) {
            Message message = Message.obtain();
            message.getData().putBoolean("vhEditor", focused);
            try {
                target.client.send(message);
            } catch (RemoteException e) {
                Log.w(TAG, "Cannot notify host of Node editor focus", e);
            }
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            // The outer overlay may only just have received the focus request.
            if (focused && !paused && awaitingFocus && editor != null) showKeyboard(editor);
            else if (!focused) cancelIme();
        }

        private void cancelIme() {
            if (pendingIme != null) plane.removeCallbacks(pendingIme);
            pendingIme = null;
            awaitingFocus = false;
        }

        private boolean handleInput(Message event) {
            if (event.sendingUid != android.os.Process.myUid()
                    || s != active || s.panel != this || surface == null) return true;
            if (event.what == INPUT_VISIBILITY) {
                // The embedded plane can remain shown after the outer tab
                // disappears. Do not require window focus to revoke input.
                if (event.arg1 == 0) {
                    paused = true;
                    cancelIme();
                    com.stardust.autojs.runtime.api.HostedPopup.closeAll(plane);
                    EditText old = editor;
                    editor = null;
                    if (old != null && old.isAttachedToWindow()) {
                        InputMethodManager imm = old.getContext().getSystemService(InputMethodManager.class);
                        if (imm != null && imm.isActive(old))
                            imm.hideSoftInputFromWindow(old.getWindowToken(), 0);
                    }
                    parkEditor(plane);
                } else if (paused) {
                    // A dialog may also have acquired focus while off-tab.
                    parkEditor(plane);
                    paused = false;
                }
                syncInput();
                return true;
            }
            if (event.what != BACK || paused || !requested || !plane.isAttachedToWindow()
                    || !plane.hasWindowFocus()) return true;
            cancelIme();
            if (event.arg1 == 1) {
                EditText field = editor;
                if (field != null && field.isFocused() && field.isShown()) {
                    InputMethodManager imm = field.getContext().getSystemService(InputMethodManager.class);
                    if (imm != null) imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
                }
                return true;
            }
            if (modal && plane.getChildCount() > 0) {
                View top = plane.getChildAt(plane.getChildCount() - 1);
                if (isModalLayer(top) && top.isShown()) {
                    top.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
                    if (top.getParent() == plane)
                        top.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
                }
            }
            return true;
        }

        private void showKeyboard(EditText field) {
            cancelIme();
            awaitingFocus = true;
            pendingIme = () -> {
                pendingIme = null;
                if (paused || s != active || s.panel != this || editor != field || !field.isAttachedToWindow()
                        || !field.isFocused() || !field.hasWindowFocus() || !field.isShown()
                        || !field.isEnabled() || !field.getShowSoftInputOnFocus()) return;
                awaitingFocus = false;
                try {
                    InputMethodManager imm = field.getContext().getSystemService(InputMethodManager.class);
                    if ((imm == null || !imm.showSoftInput(field, 0)) && field.getWindowInsetsController() != null)
                        field.getWindowInsetsController().show(WindowInsets.Type.ime());
                } catch (RuntimeException e) {
                    Log.w(TAG, "Cannot show Node editor keyboard", e);
                }
            };
            plane.post(pendingIme);
        }

        void publish(Endpoint destination) {
            SurfaceControlViewHost.SurfacePackage pkg = surface.getSurfacePackage();
            if (pkg == null) throw new IllegalStateException("Node 内容表面尚未就绪");
            try {
                Message message = Message.obtain();
                Bundle data = new Bundle();
                data.putParcelable("vhSurface", pkg);
                message.replyTo = new Messenger(new Handler(Looper.getMainLooper(), this::handleInput));
                data.putInt("vhWidth", nw);
                data.putInt("vhHeight", nh);
                message.setData(data);
                destination.client.send(message);
            } catch (RemoteException e) {
                throw new IllegalStateException("Node 托管窗口已关闭", e);
            } finally {
                // The remote SurfaceView owns its parceled copy. This is only
                // the sender's handle, not the SurfaceControlViewHost itself.
                pkg.release();
            }
        }

        @Override void release() {
            ViewTreeObserver observer = plane.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnGlobalFocusChangeListener(this);
                observer.removeOnWindowFocusChangeListener(this);
            }
            cancelIme();
            modal = false;
            editor = null;
            syncInput();
            SurfaceControlViewHost old = surface;
            if (old != null) old.release();
            surface = null;
        }
    }

    private static boolean isModalLayer(View view) {
        return view instanceof NodeHostedDialogLayer || view instanceof HostedSpinnerDialog
                || view instanceof com.stardust.autojs.runtime.api.HostedAlertDialog;
    }

    static void parkEditor(FrameLayout plane) {
        if (!(plane.findFocus() instanceof EditText)) return;
        View top = plane.getChildAt(plane.getChildCount() - 1);
        if (isModalLayer(top) && top.requestFocus()) return;
        plane.setFocusableInTouchMode(true);
        plane.requestFocus();
    }

    private static final class LegacyPanel extends Panel {
        final WindowManager wm;
        final WindowManager.LayoutParams lp;
        final LinearLayout frame;
        final int bar;
        boolean added, movePending;
        int nextX, nextY;
        final Runnable applyMove = () -> {
            movePending = false;
            if (s == active && s.panel == this && added) move(nextX, nextY);
        };

        LegacyPanel(Session session) {
            super(session);
            if (Build.VERSION.SDK_INT < 26 || Build.VERSION.SDK_INT >= 30)
                throw new IllegalStateException("独立窗口仅供 Android 8 至 10 使用");
            Context ctx = owner.getApplicationContext();
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            bar = dp(36);
            lp = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.setTitle("AI.js Pro · Node ViewHost");
            frame = new LinearLayout(owner);
            frame.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable base = new GradientDrawable();
            base.setCornerRadius(dp(12));
            base.setColor(Color.rgb(33,42,46));
            frame.setBackground(base);
            frame.setClipToOutline(true);
            frame.setElevation(dp(4));
            copyViewTreeOwners(frame);
            frame.addView(toolbar(), new LinearLayout.LayoutParams(-1, bar));
            FrameLayout clip = new FrameLayout(owner);
            clip.setBackgroundColor(pageColor);
            plane.setPivotX(0);
            plane.setPivotY(0);
            clip.addView(plane, new FrameLayout.LayoutParams(nw, nh, Gravity.LEFT | Gravity.TOP));
            frame.addView(clip, new LinearLayout.LayoutParams(-1,0,1));
        }

        int dp(int n) { return Math.round(metrics.density * n); }

        @Override void mount() {
            resize(s.width > 0 ? s.width : Math.max(dp(164), metrics.widthPixels * 2 / 5), s.height, s.mode);
            wm.addView(frame, lp);
            added = true;
        }

        @Override void release() {
            cancelMove();
            if (added || frame.isAttachedToWindow()) {
                wm.removeViewImmediate(frame);
                added = false;
            }
        }

        @Override void modal(boolean active) {
            if (!added) return;
            // Only the legacy overlay owns window flags; give its EditText a
            // focusable window for the duration of the modal stack.
            if (active) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            wm.updateViewLayout(frame, lp);
        }

        @Override void resize(int width, int height, String mode) {
            cancelMove();
            int[] size = bounds(nw,nh,metrics.widthPixels,Math.max(1,metrics.heightPixels-bar-dp(48)),width,height,mode);
            w = size[0]; h = size[1];
            lp.width = Math.min(metrics.widthPixels, Math.max(dp(160),w));
            lp.height = h + bar;
            plane.setScaleX((float)w / nw);
            plane.setScaleY((float)h / nh);
            plane.setTranslationX((lp.width - w) / 2f);
            s.width = width;
            s.height = height;
            s.mode = mode;
            move(s.positioned ? s.x : metrics.widthPixels - lp.width - dp(12),
                    s.positioned ? s.y : dp(72));
        }

        void cancelMove() {
            if (movePending) frame.removeCallbacks(applyMove);
            movePending = false;
        }

        void queueMove(int x, int y) {
            nextX = x;
            nextY = y;
            if (movePending) return;
            movePending = true;
            frame.postOnAnimation(applyMove);
        }

        void move(int x, int y) {
            s.positioned = true;
            lp.x = s.x = Math.max(0, Math.min(x,metrics.widthPixels-lp.width));
            lp.y = s.y = Math.max(0, Math.min(y,metrics.heightPixels-lp.height-dp(24)));
            if (added) wm.updateViewLayout(frame,lp);
        }

        TextView tool(String text, String label, Runnable onClick) {
            TextView control = new TextView(owner);
            control.setText(text);
            control.setTextSize(19);
            control.setContentDescription(label);
            control.setGravity(Gravity.CENTER);
            control.setTextColor(Color.WHITE);
            if (onClick != null) control.setOnClickListener(v -> {
                if (s != active || s.panel != this) return;
                try { onClick.run(); }
                catch (RuntimeException e) { Log.w(TAG, "Node overlay control failed",e); }
            });
            return control;
        }

        LinearLayout toolbar() {
            LinearLayout row = new LinearLayout(owner);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView handle = tool("⠿", "拖动 Node 窗口", null);
            handle.setTextColor(Color.rgb(128,224,217));
            handle.setOnTouchListener(new View.OnTouchListener() {
                float dx, dy;
                boolean moving, dragged;
                @Override public boolean onTouch(View v, MotionEvent event) {
                    if (s != active || s.panel != LegacyPanel.this || !added) return false;
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        moving = true;
                        dragged = false;
                        dx = event.getRawX() - lp.x; dy = event.getRawY() - lp.y;
                    } else if (!moving) return false;
                    else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                        dragged = true;
                        queueMove(Math.round(event.getRawX()-dx), Math.round(event.getRawY()-dy));
                    } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL ||
                            event.getActionMasked() == MotionEvent.ACTION_UP) {
                        moving = false;
                        cancelMove();
                        if (dragged && event.getActionMasked() == MotionEvent.ACTION_UP)
                            move(Math.round(event.getRawX()-dx), Math.round(event.getRawY()-dy));
                        if (!dragged && event.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                    }
                    return true;
                }
            });
            row.addView(handle,new LinearLayout.LayoutParams(0,bar,1));
            row.addView(tool("−", "缩小", () -> resize(Math.max(dp(80),w*4/5),0,s.mode)),dp(32),bar);
            row.addView(tool("+", "放大", () -> resize(w*5/4,0,s.mode)),dp(32),bar);
            row.addView(tool("↩", "还原到脚本窗口", s::restore),dp(32),bar);
            row.addView(tool("×", "关闭脚本界面", () -> { s.restore(); owner.finish(); }),dp(32),bar);
            return row;
        }
    }
}
