package com.stardust.autojs.runtime.api;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.PopupWindow;

import com.stardust.autojs.execution.ViewHostActivityOwner;

import java.util.ArrayList;

/** Tracks successful calls from a script, not every window in the process.
 * Never replace the script's dismiss listener or modify the window token. */
public final class HostedPopup implements View.OnAttachStateChangeListener,
        ViewTreeObserver.OnGlobalLayoutListener {
    private static final ArrayList<HostedPopup> open = new ArrayList<>();
    private final PopupWindow popup;
    private final View anchor, decor;
    private final FrameLayout plane;
    private final ViewTreeObserver observer;

    private HostedPopup(PopupWindow popup, View anchor, FrameLayout plane) {
        this.popup = popup;
        this.anchor = anchor;
        this.plane = plane;
        this.decor = popup.getContentView().getRootView();
        observer = plane.getViewTreeObserver();
    }

    // Capture before invoking: showAsDropDown on a popup that is already
    // showing is a no-op and must never transfer ownership to another page.
    public static View before(PopupWindow popup, String method, Object[] args) {
        if (Looper.myLooper() != Looper.getMainLooper() || args == null || args.length == 0
                || !("showAsDropDown".equals(method) || "showAtLocation".equals(method))
                || !(args[0] instanceof View) || popup.isShowing()) return null;
        return (View) args[0];
    }

    public static void shown(PopupWindow popup, View anchor) {
        if (anchor == null || !popup.isShowing() || popup.getContentView() == null) return;
        Context context = anchor.getContext();
        for (int i=0; i<32 && context instanceof ContextWrapper && !(context instanceof Activity); i++)
            context = ((ContextWrapper) context).getBaseContext();
        if (!(context instanceof Activity) || !(context instanceof HostedAlertDialog.Owner)
                || !(((Activity) context).getParent() instanceof ViewHostActivityOwner)) return;
        FrameLayout plane = ((HostedAlertDialog.Owner) context).alertPlane();
        if (plane == null || !plane.isAttachedToWindow() || plane.getWindowToken() == null
                || plane.getWindowToken() != anchor.getWindowToken()) return;
        // Tabs share an overlay token; also require the anchor to live inside
        // this particular page (content and dialog layer are siblings).
        View v = anchor;
        while (v != null && v != plane && v.getParent() != plane.getParent())
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        if (v == null) return;
        HostedPopup entry = new HostedPopup(popup, anchor, plane);
        open.add(entry);
        entry.decor.addOnAttachStateChangeListener(entry);
        anchor.addOnAttachStateChangeListener(entry);
        plane.addOnAttachStateChangeListener(entry);
        entry.observer.addOnGlobalLayoutListener(entry);
        entry.onGlobalLayout();
    }

    public static View top(FrameLayout plane) {
        if (plane != null) for (int i=open.size()-1; i>=0; i--) {
            HostedPopup entry = open.get(i);
            if (entry.plane == plane && entry.popup.isShowing()) return entry.decor;
        }
        return null;
    }

    public static void closeAll(FrameLayout plane) {
        if (plane != null && !open.isEmpty()) for (HostedPopup entry : new ArrayList<>(open))
            if (entry.plane == plane) entry.release(true);
    }

    @Override public void onGlobalLayout() {
        if (!popup.isShowing() || popup.getContentView() == null ||
                popup.getContentView().getRootView() != decor) release(false);
        else if (!anchor.isShown() || !plane.isShown()) release(true);
    }

    @Override public void onViewAttachedToWindow(View v) {}
    @Override public void onViewDetachedFromWindow(View v) { release(v != decor); }

    private void release(boolean dismiss) {
        if (!open.remove(this)) return;
        if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
        decor.removeOnAttachStateChangeListener(this);
        anchor.removeOnAttachStateChangeListener(this);
        plane.removeOnAttachStateChangeListener(this);
        if (dismiss && popup.isShowing() && popup.getContentView() != null
                && popup.getContentView().getRootView() == decor) popup.dismiss();
    }
}
