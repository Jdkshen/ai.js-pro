package com.stardust.autojs.engine.node24;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import com.stardust.autojs.execution.HostedSpinnerDialog;
import com.stardust.autojs.runtime.api.HostedAlertDialog;
import com.stardust.autojs.runtime.api.HostedPopup;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Per-ticket modal stack. A script may open a dialog immediately after
 * Activity creation, before the script-side host has sent its SurfacePackage. */
final class NodeHostedDialogs {
    interface Owner { Activity current(); }
    interface Focus { void modal(boolean active); }
    private final ArrayList<NodeDialogSurface> stack = new ArrayList<>();
    private FrameLayout plane;
    private Focus focus;

    void mount(FrameLayout parent, Focus listener) {
        plane = parent;
        focus = listener;
        for (NodeDialogSurface dialog : stack) dialog.attachTo(plane);
        if (!stack.isEmpty()) focus.modal(true);
    }

    // Access the stack only from the main looper. A pending modal must never
    // redirect a tap to the underlying page while its decor is being measured.
    View surface(View page) {
        View top = HostedPopup.top(plane);
        if (top == null) top = HostedSpinnerDialog.top(plane);
        if (top == null) top = HostedAlertDialog.top(plane);
        if (top == null) {
            if (stack.isEmpty()) return page;
            top = stack.get(stack.size() - 1).root();
        }
        if (top == null || !top.isAttachedToWindow() || !top.isShown()
                || top.getWidth() <= 0 || top.getHeight() <= 0)
            throw new IllegalStateException("Node 对话框尚未完成布局");
        return top;
    }

    boolean current(View page, View expected) {
        View spinner = HostedPopup.top(plane);
        if (spinner == null) spinner = HostedSpinnerDialog.top(plane);
        if (spinner == null) spinner = HostedAlertDialog.top(plane);
        if (spinner != null) return spinner == expected;
        return stack.isEmpty() ? expected == page : stack.get(stack.size() - 1).root() == expected;
    }

    boolean showSpinner(android.widget.Spinner spinner) {
        if (!stack.isEmpty()) return false;
        boolean shown = HostedSpinnerDialog.show(spinner, plane, () -> {
            if (focus != null && stack.isEmpty()) focus.modal(false);
        });
        if (shown && focus != null) focus.modal(true);
        return shown;
    }

    void syncFocus() {
        if (focus != null) focus.modal(!stack.isEmpty() || HostedAlertDialog.top(plane) != null
                || HostedSpinnerDialog.top(plane) != null);
    }

    void closeAll() {
        HostedPopup.closeAll(plane);
        HostedSpinnerDialog.dismiss(plane);
        HostedAlertDialog.closeAll(plane);
        plane = null;
        focus = null;
        while (!stack.isEmpty()) stack.remove(stack.size() - 1).close();
    }

    JSONObject show(JSONObject request, Owner owner) throws Exception {
        boolean mainThread = Looper.myLooper() == Looper.getMainLooper();
        if (mainThread && !request.optBoolean("async"))
            throw new IllegalStateException("不能在主线程等待对话框结果，请使用 dialogs.showDialog");
        Handler main = new Handler(Looper.getMainLooper());
        Pending pending = new Pending();
        Runnable open = () -> pending.open(request, owner);
        try {
            if (mainThread) open.run();
            else if (!main.post(open) || !pending.opened.await(3, TimeUnit.SECONDS))
                throw new IllegalStateException("等待 Node 托管弹窗显示超时");
            if (pending.failure != null) throw pending.failure;
            if (pending.result == null && (mainThread || !pending.replied.await(120, TimeUnit.SECONDS)))
                throw new IllegalStateException("Node 托管对话框等待超时");
            return new JSONObject(pending.result);
        } catch (Exception error) {
            pending.cancelled = true;
            main.removeCallbacks(open);
            if (mainThread) pending.finish(); else main.post(pending::finish);
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            throw error;
        }
    }

    private final class Pending {
        final CountDownLatch opened = new CountDownLatch(1);
        final CountDownLatch replied = new CountDownLatch(1);
        volatile String result;
        volatile boolean cancelled;
        Exception failure;
        NodeDialogSurface dialog;

        void open(JSONObject request, Owner owner) {
            try {
                if (cancelled) return;
                Activity activity = owner.current();
                if (activity == null || activity.isFinishing() || activity.isDestroyed())
                    throw new IllegalStateException("Node 托管界面已关闭或尚未就绪");
                ContextThemeWrapper theme = new ContextThemeWrapper(activity.getApplicationContext(),
                        android.R.style.Theme_Material_Light_NoActionBar);
                dialog = new NodeDialogSurface(theme, json -> {
                    result = json;
                    replied.countDown();
                }, this::finish, (d, key, event) -> key == KeyEvent.KEYCODE_VOLUME_UP
                        && activity.dispatchKeyEvent(event));
                HostedSpinnerDialog.dismiss(plane);
                stack.add(dialog);
                dialog.openHosted(request, plane);
                if (focus != null && stack.size() == 1) focus.modal(true);
                if (cancelled) finish();
            } catch (Exception e) {
                failure = e;
                finish();
            } finally {
                opened.countDown();
            }
        }

        void finish() {
            if (dialog != null && stack.remove(dialog)) {
                dialog.close();
                syncFocus();
            }
        }
    }
}
