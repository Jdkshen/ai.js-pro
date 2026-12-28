package com.stardust.autojs.runtime.api;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.stardust.autojs.execution.HostedSpinnerDialog;
import com.stardust.autojs.execution.ViewHostActivityOwner;

/** Only explicit ViewHost child activities lack an ActivityTaskManager token.
 * Reuse the regular dialog layer and retain the platform instance and callbacks. */
public final class HostedAlertDialog extends HostedDialogLayer.Modal
        implements HostedSpinnerDialog.Host, View.OnAttachStateChangeListener {
    public interface Owner {
        FrameLayout alertPlane();
        default void alertChanged() {}
    }

    public static boolean supports(Object target) {
        // Only intercept plain framework Dialog and the known alert types.
        // Custom subclasses (including dialogs.build) own their own lifecycle.
        return target instanceof android.app.AlertDialog.Builder
                || target instanceof androidx.appcompat.app.AlertDialog.Builder
                || target != null && target.getClass() == Dialog.class
                || target instanceof android.app.AlertDialog
                || target instanceof androidx.appcompat.app.AlertDialog;
    }

    // null tells the bridge to dispatch the original method, including all
    // ordinary full-screen dialogs, external hosting and unrelated show() calls.
    public static Dialog tryShow(Object target) {
        if (!supports(target)) return null;
        Context context = target instanceof Dialog ? ((Dialog) target).getContext()
                : target instanceof android.app.AlertDialog.Builder
                ? ((android.app.AlertDialog.Builder) target).getContext()
                : ((androidx.appcompat.app.AlertDialog.Builder) target).getContext();
        for (int i = 0; i < 32 && context instanceof ContextWrapper && !(context instanceof Activity); i++)
            context = ((ContextWrapper) context).getBaseContext();
        if (!(context instanceof Owner) || !(context instanceof Activity)
                || !(((Activity) context).getParent() instanceof ViewHostActivityOwner)) return null;
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("请在 UI 线程显示托管弹窗");
        Owner owner = (Owner) context;
        FrameLayout plane = owner.alertPlane();
        if (plane == null || ((Activity) context).isFinishing() || ((Activity) context).isDestroyed())
            throw new IllegalStateException("托管页面已关闭或尚未就绪");
        Dialog dialog = target instanceof Dialog ? (Dialog) target
                : target instanceof android.app.AlertDialog.Builder
                ? ((android.app.AlertDialog.Builder) target).create()
                : ((androidx.appcompat.app.AlertDialog.Builder) target).create();
        if (dialog.isShowing()) {
            dialog.show();
            return dialog;
        }
        Window window = dialog.getWindow();
        if (window == null) throw new IllegalStateException("弹窗没有 Window");
        // AppCompat supplies its own title inside the alert. In an embedded
        // Activity it can inherit a platform action bar with no DecorToolbar,
        // making Dialog.show() crash inside WindowDecorActionBar.
        if (dialog instanceof androidx.appcompat.app.AlertDialog && window.hasFeature(Window.FEATURE_ACTION_BAR))
            window.requestFeature(Window.FEATURE_NO_TITLE);
        dialog.create();
        View decor = window.getDecorView();
        View content = decor.findViewById(android.R.id.content);
        if (content == null || content.getParent() == null)
            throw new IllegalStateException("未找到托管弹窗内容");
        HostedAlertDialog layer = new HostedAlertDialog(dialog, window, decor, content, owner, plane);
        try {
            // Like dialogs.*, the original window stays alive but invisible
            // from its first frame. Only the page-local layer handles touches.
            HostedSpinnerDialog.dismiss(plane);
            layer.mute();
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            attrs.token = null;
            window.setAttributes(attrs);
            decor.addOnAttachStateChangeListener(layer);
            dialog.show();
            if (owner.alertPlane() != plane) throw new IllegalStateException("托管页面已切换");
            layer.mount(plane);
            owner.alertChanged();
            return dialog;
        } catch (RuntimeException | Error failure) {
            android.util.Log.e("HostedAlert", "Cannot mount native dialog", failure);
            layer.close();
            throw failure;
        }
    }

    public static View top(FrameLayout plane) {
        if (plane == null) return null;
        for (int i = plane.getChildCount() - 1; i >= 0; i--) {
            View child = plane.getChildAt(i);
            if (child.getVisibility() != VISIBLE) continue;
            return child instanceof HostedAlertDialog ? child : null;
        }
        return null;
    }

    public static void closeAll(FrameLayout plane) {
        if (plane == null) return;
        for (int i = plane.getChildCount() - 1; i >= 0; i--) {
            View child = plane.getChildAt(i);
            if (child instanceof HostedAlertDialog) ((HostedAlertDialog) child).close();
        }
    }

    private final Dialog alert;
    private final Window original;
    private final View decorView;
    private final int type;
    private final android.os.IBinder token;
    private final Owner owner;
    private final FrameLayout plane;
    private boolean released;

    private HostedAlertDialog(Dialog dialog, Window window, View decor, View content, Owner owner, FrameLayout plane) {
        super(dialog, window, decor, content);
        this.alert = dialog;
        this.original = window;
        this.decorView = decor;
        this.owner = owner;
        this.plane = plane;
        type = window.getAttributes().type;
        token = window.getAttributes().token;
    }

    @Override public boolean showHostedSpinner(android.widget.Spinner spinner) {
        return top(plane) == this && HostedSpinnerDialog.show(spinner, plane, null);
    }

    @Override public void onViewAttachedToWindow(View v) {}
    @Override public void onViewDetachedFromWindow(View v) { release(); }

    private void close() {
        try {
            if (alert.isShowing()) alert.dismiss();
        } finally {
            release();
        }
    }

    private void release() {
        if (released) return;
        released = true;
        decorView.removeOnAttachStateChangeListener(this);
        HostedSpinnerDialog.dismissFor(plane, this);
        try {
            restore(true);
        } finally {
            original.getAttributes().type = type;
            original.getAttributes().token = token;
            if (owner.alertPlane() == plane) owner.alertChanged();
        }
    }
}
