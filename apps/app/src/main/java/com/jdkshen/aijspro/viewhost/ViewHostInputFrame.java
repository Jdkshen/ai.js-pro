package com.jdkshen.aijspro.viewhost;

import android.content.Context;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.annotation.Keep;

/** A local page owns only its frame. Never install listeners or tags on the
 * script's views. All input state and pending work live on the UI thread. */
@Keep
public final class ViewHostInputFrame extends FrameLayout implements
        ViewTreeObserver.OnGlobalFocusChangeListener, ViewGroup.OnHierarchyChangeListener {
    private final Rect visible = new Rect();
    private final int[] origin = new int[2];
    private View.OnFocusChangeListener relay;
    private ViewGroup dialogs;
    private EditText editor;
    private boolean requested, parkOnReturn, awaitingFocus;
    private int attempts;
    private final Runnable show = this::showInput;

    public ViewHostInputFrame(Context context) { super(context); }

    public void observeInput(ViewGroup layer, View.OnFocusChangeListener listener) {
        releaseInput();
        dialogs = layer;
        relay = listener;
        if (dialogs != null) dialogs.setOnHierarchyChangeListener(this);
        if (isAttachedToWindow()) refresh();
    }

    public void releaseInput() {
        parkOnReturn = false;
        select(null, false);
        if (dialogs != null) dialogs.setOnHierarchyChangeListener(null);
        relay = null;
        dialogs = null;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalFocusChangeListener(this);
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        select(null, false);
        ViewTreeObserver observer = getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnGlobalFocusChangeListener(this);
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (relay == null) return;
        if (!isShown()) {
            parkOnReturn |= editor != null || findFocus() instanceof EditText;
            select(null, false);
        } else {
            // GONE on an ancestor can retain a focused descendant. Park on a
            // host-owned view, so the next real tap reselects the editor.
            if (parkOnReturn) {
                parkOnReturn = false;
                View modal = topDialog();
                if (modal != null) modal.requestFocus();
                else if (findFocus() instanceof EditText) {
                    setFocusableInTouchMode(true);
                    requestFocus();
                }
            }
            refresh();
        }
    }

    @Override public void onGlobalFocusChanged(View oldFocus, View newFocus) {
        if (relay != null && (requested || hasFocus())) refresh();
    }

    @Override public void onChildViewAdded(View parent, View child) { refresh(); }
    @Override public void onChildViewRemoved(View parent, View child) { refresh(); }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && awaitingFocus && editor != null) scheduleShow();
        else if (!focused) removeCallbacks(show);
    }

    private View topDialog() {
        if (dialogs != null) for (int i = dialogs.getChildCount()-1; i >= 0; i--) {
            View child = dialogs.getChildAt(i);
            if (child.isShown()) return child;
        }
        return null;
    }

    private static boolean inside(View child, View ancestor) {
        for (ViewParent parent = child.getParent(); parent != null; parent = parent.getParent())
            if (parent == ancestor) return true;
        return false;
    }

    private void refresh() {
        if (relay == null || parkOnReturn || !isShown()) return;
        View field = findFocus(), modal = topDialog();
        EditText next = field instanceof EditText ? (EditText) field : null;
        if (next != null && (!next.isShown() || !next.isEnabled() || !next.onCheckIsTextEditor()
                || !next.getShowSoftInputOnFocus() || (modal != null && !inside(next, modal)))) next = null;
        select(next, modal != null);
    }

    private void select(EditText next, boolean modal) {
        boolean changed = editor != next;
        if (changed) {
            removeCallbacks(show);
            awaitingFocus = false;
            if (editor != null && next == null && isAttachedToWindow()) {
                InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
                if (ime != null && ime.isActive(editor)) ime.hideSoftInputFromWindow(getWindowToken(), 0);
            }
            editor = next;
        }
        boolean wanted = editor != null || modal;
        if (wanted != requested) {
            requested = wanted;
            if (relay != null) relay.onFocusChange(this, wanted);
        }
        if (changed && editor != null) scheduleShow();
    }

    private void scheduleShow() {
        removeCallbacks(show);
        awaitingFocus = true;
        attempts = 0;
        post(show);
    }

    private void showInput() {
        EditText field = editor;
        if (field == null || !isAttachedToWindow() || !isShown() || !field.isFocused()
                || !field.isShown() || !field.isEnabled() || !field.hasWindowFocus()
                || !inside(field, this) || !field.getShowSoftInputOnFocus()) return;
        awaitingFocus = false;
        View modal = topDialog();
        if (modal != null && !inside(field, modal)) return;
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        if (ime != null && !ime.showSoftInput(field, 0) && ++attempts < 3)
            postDelayed(show, 100);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        // Leave the original event, pointer IDs and return value to FrameLayout.
        // Only inspect the focused field, including its scaled and clipped bounds.
        if (relay != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            View field = findFocus();
            if (field instanceof EditText) {
                getRootView().getLocationOnScreen(origin);
                if (field.getGlobalVisibleRect(visible) && visible.contains(
                        (int) (event.getRawX() - origin[0]), (int) (event.getRawY() - origin[1]))) {
                    if (editor == null) refresh();
                } else select(null, topDialog() != null);
            }
        }
        return super.dispatchTouchEvent(event);
    }
}
