package com.stardust.autojs.engine.node24;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.widget.AdapterView;
import android.widget.TextView;

import androidx.annotation.Keep;

import com.stardust.autojs.execution.ScriptExecuteActivity;

import org.json.JSONObject;

/** One native delivery path for :script and Node slots. Never retain a JS Runnable or wait for a listener. */
public final class ViewHostTap {
    private ViewHostTap() {}

    interface Guard { boolean current(); }

    /** Called from the embedded Rhino service on the main thread, not from the target script. */
    @Keep
    public static String postLocal(View root, Activity owner, View decor, String paramsJson,
                                   String sessionId, String engineId, String generation, long deadlineMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + (deadlineMs - System.currentTimeMillis());
        return post(root, owner, new JSONObject(paramsJson), deadline, () ->
                (decor == null || decor.isAttachedToWindow()) && ownsSession(sessionId, engineId, generation)).toString();
    }

    static boolean ownsSession(String sessionId, String engineId, String generation) {
        try {
            JSONObject index = new JSONObject(System.getProperty("aijs.viewhost.v1.active", "{}"));
            return sessionId.equals(index.optString("sessionId")) && engineId.equals(index.optString("engineId"))
                    && generation != null && !generation.isEmpty() && generation.equals(index.optString("generation"))
                    && "READY".equals(index.optString("lifecycle", "READY"))
                    && "ready".equals(index.optString("status")) && index.optBoolean("active");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static JSONObject error(String code, String message) throws Exception {
        return new JSONObject().put("code", code).put("message", message);
    }

    static JSONObject post(View root, Activity owner, JSONObject params, long deadline, Guard guard) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("ViewHost tap must be prepared on the owning UI thread");
        if (SystemClock.elapsedRealtime() >= deadline) return error("REQUEST_EXPIRED", "点击请求已过期");
        if (!guard.current() || !alive(owner) || !root.isAttachedToWindow() || !root.isShown())
            return error("TARGET_GONE", "托管界面已关闭或已切换");
        // The page can stay attached behind a modal. Pin the top dialog too,
        // including the absence of one, across the queued main-thread turn.
        final View dialog = dialogRoot(owner);
        if (dialog != null && dialog != root)
            return error("TARGET_GONE", "当前托管弹窗已切换，请重新查询");
        final int x, y;
        final View label;
        if (params.has("text") || params.has("id")) {
            String search = params.has("text") ? params.getString("text") : null;
            Object id = params.opt("id");
            int occurrence = params.optInt("occurrence", 0);
            if ((search != null && (search.isEmpty() || id != null)) || params.has("x") || params.has("y")
                    || (params.has("occurrence") && (occurrence <= 0 || occurrence > ViewHostSelection.MAX_SCAN)))
                return error("INVALID_ARGUMENT", "请选择文字、控件 id 或坐标，序号从 1 开始");
            ViewHostSelection<View> found = new ViewHostSelection<>();
            NodeHostedActions.Cursor cursor = new NodeHostedActions.Cursor(root);
            for (NodeHostedActions.Entry entry; (entry = cursor.next()) != null; ) {
                View view = entry.v;
                boolean exact = true;
                if (search != null) {
                    if (!(view instanceof TextView) || NodeHostedActions.password(view)) continue;
                    CharSequence raw = ((TextView) view).getText();
                    if (raw == null) continue;
                    String value = raw.toString();
                    exact = value.equals(search);
                    if (!exact && !value.contains(search)) continue;
                } else if (!NodeHostedActions.matchesId(view, id)) continue;
                View action = clickable(root, view);
                found.add(view, exact, search != null && view.isClickable(),
                        NodeHostedActions.visibleBounds(root, view, new Rect()),
                        view.isEnabled() && (action == null || action.isEnabled()));
            }
            // A partial traversal cannot prove uniqueness. In particular never
            // substitute the first of two matching buttons on an oversized page.
            String reason = cursor.truncated ? "NODE_SCAN_LIMIT" : found.error(occurrence);
            if (reason != null) return NodeHostedActions.selectorError(reason, found.matches, root);
            label = found.matches.get(Math.max(0, occurrence - 1));
            Rect hit = new Rect();
            if (!NodeHostedActions.visibleBounds(root,label,hit))
                return error("NODE_NOT_VISIBLE", "控件不在当前可见区域");
            x = hit.centerX();
            y = hit.centerY();
        } else {
            label = null;
            if (params.has("occurrence")) return error("INVALID_ARGUMENT", "坐标点击不能指定序号");
            x = params.getInt("x");
            y = params.getInt("y");
        }
        if (x < 0 || y < 0 || x >= root.getWidth() || y >= root.getHeight())
            return error("INVALID_ARGUMENT", "坐标超出托管内容");
        if (label == null && !inViewport(root, x, y))
            return error("NODE_NOT_VISIBLE", "坐标不在当前可见区域");
        // Pin this attachment. A restore, root replacement or recycled row must not receive a late tap.
        IBinder token = root.getWindowToken();
        ViewParent parent = root.getParent();
        View receiver = clickable(root, label);
        if (label != null) {
            if (receiver == null) return error("NODE_NOT_CLICKABLE", "控件及其托管范围内的祖先均不可点击");
            View top = ViewHostHitTest.resolveTouchTarget(root, x, y);
            if (top != receiver) {
                return error("NODE_OCCLUDED", "目标被遮挡，请重新查询")
                        .put("topmost", top == null ? JSONObject.NULL : NodeHostedActions.hitSummary(root, top));
            }
        }
        // ListView owns the row gesture. Only ordinary click listeners use performClick.
        View click = receiver != null && !(receiver instanceof AdapterView<?>)
                && (receiver.isClickable() || receiver.hasOnClickListeners()) ? receiver : null;
        int viewId = label == null ? View.NO_ID : label.getId();
        ViewParent labelParent = label == null ? null : label.getParent();
        String text = label instanceof TextView && !NodeHostedActions.password(label)
                ? ((TextView)label).getText().toString() : null;
        if (SystemClock.elapsedRealtime() >= deadline) return error("REQUEST_EXPIRED", "点击请求已过期");
        boolean queued = new Handler(Looper.getMainLooper()).post(() -> {
            try {
                if (SystemClock.elapsedRealtime() >= deadline || !guard.current() || !alive(owner)
                        || dialogRoot(owner) != dialog
                        || !root.isAttachedToWindow() || root.getWindowToken() != token
                        || root.getParent() != parent || !root.isShown()
                        || x >= root.getWidth() || y >= root.getHeight()
                        || (label == null && !inViewport(root, x, y))) return;
                if (label != null) {
                    Rect visible = new Rect();
                    if (!label.isEnabled() || label.getId() != viewId || label.getParent() != labelParent
                            || (text != null && (NodeHostedActions.password(label)
                            || !text.contentEquals(((TextView)label).getText())))
                            || !belongsTo(label, root) || clickable(root, label) != receiver
                            || !NodeHostedActions.visibleBounds(root, label, visible)
                            || !visible.contains(x, y)
                            || ViewHostHitTest.resolveTouchTarget(root, x, y) != receiver) return;
                }
                if (SystemClock.elapsedRealtime() >= deadline) return;
                if (click != null) {
                    if (click.isEnabled()) click.performClick();
                } else {
                    // Preserve coordinate and touch-only controls, including custom gesture handlers.
                    dispatch(root, x, y);
                }
            } catch (RuntimeException e) {
                // A listener may outlive its script by one queue turn. Never retry an ambiguous tap.
                Log.w("ViewHostTap", "Tap callback failed: " + e.getClass().getSimpleName());
            }
        });
        if (!queued) return error("TARGET_GONE", "托管主线程不可用");
        return new JSONObject().put("queued", true).put("dispatch", click == null ? "touch" : "performClick")
                .put("coordinateSpace", "natural_view_pixels").put("x", x).put("y", y);
    }

    private static boolean inViewport(View root, int x, int y) {
        Rect bounds = new Rect();
        return NodeHostedActions.visibleBounds(root, root, bounds) && bounds.contains(x, y);
    }

    private static View dialogRoot(Activity owner) {
        return owner instanceof ScriptExecuteActivity
                ? ((ScriptExecuteActivity) owner).getHostedDialogRoot() : null;
    }

    private static boolean alive(Activity owner) {
        if (owner == null) return true;
        if (owner.isDestroyed() || owner.isFinishing()) return false;
        return !(owner instanceof ScriptExecuteActivity)
                || ((ScriptExecuteActivity) owner).isScriptInteractionAllowed();
    }

    private static View parent(View child) {
        ViewParent p = child.getParent();
        return p instanceof View ? (View) p : null;
    }

    private static boolean belongsTo(View label, View root) {
        for (View v = label; v != null; v = parent(v)) if (v == root) return true;
        return false;
    }

    private static View clickable(View root, View label) {
        for (View v = label; v != null; v = parent(v)) {
            if (ViewHostHitTest.receivesTouch(v)) return v;
            if (v == root) break;
        }
        return null;
    }

    private static void dispatch(View root, int x, int y) {
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(time, time, MotionEvent.ACTION_UP, x, y, 0);
        try {
            if (root.dispatchTouchEvent(down)) root.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }
}
