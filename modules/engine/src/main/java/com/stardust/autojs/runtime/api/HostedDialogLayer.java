package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import com.afollestad.materialdialogs.MaterialDialog;
import com.stardust.autojs.execution.HostedDialogBack;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;

/**
 * Main-thread only. Each runtime owns one layer, even when several scripts are
 * in the same process. Only the dialog's content moves. Its original Window
 * stays alive so show/dismiss, button handlers and awaiters keep working.
 */
final class HostedDialogLayer {
    private static final String TAG = "HostedDialogLayer";
    private final IdentityHashMap<MaterialDialog, Modal> mounted = new IdentityHashMap<>();
    private FrameLayout container;

    private boolean external;

    void bind(FrameLayout next, List<MaterialDialog> visible, boolean external) {
        if (container != next || this.external != external) {
            this.external = external;
            container = null;
            for (Modal modal : new ArrayList<>(mounted.values())) modal.restore(false);
            mounted.clear();
            container = next;
        }
        if (next != null) for (MaterialDialog dialog : visible) attach(dialog);
    }

    /** WindowManager must receive the muted parameters in the very first addView.
     * An attach listener alone runs too late to prevent the platform dim/enter frame. */
    void show(MaterialDialog dialog, Runnable show) {
        Modal prepared = null;
        if (container != null && !mounted.containsKey(dialog) && !dialog.isShowing()) {
            Window window = dialog.getWindow();
            View decor = window == null ? null : window.peekDecorView();
            if (decor != null && !decor.isAttachedToWindow()) prepared = prepare(dialog, window, decor);
        }
        try {
            show.run();
        } catch (RuntimeException | Error failure) {
            if (prepared != null && mounted.get(dialog) == prepared) {
                mounted.remove(dialog);
                prepared.restore(!prepared.decor.isAttachedToWindow());
            }
            throw failure;
        }
    }

    private Modal prepare(MaterialDialog dialog, Window window, View decor) {
        View content = dialog.getView();
        if (content == null || !(content.getParent() instanceof ViewGroup)
                || content.getRootView() != decor) return null;
        Modal modal;
        try {
            modal = new Modal(dialog, window, decor, content);
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot create dialog layer", error);
            return null;
        }
        mounted.put(dialog, modal);
        try {
            modal.mute();
            return modal;
        } catch (RuntimeException error) {
            mounted.remove(dialog);
            modal.restore(!decor.isAttachedToWindow());
            Log.w(TAG, "Cannot prepare dialog window", error);
            return null;
        }
    }

    boolean owns(View decor) {
        if (decor == null || Looper.myLooper() != Looper.getMainLooper()) return false;
        for (Modal modal : mounted.values()) if (modal.decor == decor) return true;
        return false;
    }

    void attach(MaterialDialog dialog) {
        if (Looper.myLooper() != Looper.getMainLooper() || container == null) return;
        Window window = dialog.getWindow();
        View decor = window == null ? null : window.peekDecorView();
        if (decor == null || !decor.isAttachedToWindow()) return;
        Modal modal = mounted.get(dialog);
        if (modal == null && !external) modal = prepare(dialog, window, decor);
        if (modal == null || modal.getParent() != null) return;
        try {
            com.stardust.autojs.execution.HostedSpinnerDialog.dismiss(container);
            modal.mount(container);
        } catch (RuntimeException e) {
            mounted.remove(dialog);
            modal.restore(false);
            Log.w(TAG, "Restored dialog after failed host attachment", e);
        }
    }

    void detach(MaterialDialog dialog) {
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        Modal modal = mounted.remove(dialog);
        if (modal != null) modal.restore(true);
    }

    View root(MaterialDialog dialog, View decor) {
        Modal modal = mounted.get(dialog);
        return modal == null ? (external ? null : decor) : modal.card;
    }

    static class Modal extends FrameLayout implements ViewTreeObserver.OnGlobalLayoutListener {
        private static final int MUTED = FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE;
        private final android.app.Dialog dialog;
        private final Window window;
        private final View decor;
        private final ViewGroup parent;
        private final int index;
        private final View content;
        private final ViewGroup.LayoutParams original;
        private final int flags;
        private final float alpha, dimAmount;
        private final int animations;
        private final FrameLayout card;
        private final HostedDialogBack back = new HostedDialogBack();

        Modal(android.app.Dialog dialog, Window window, View decor, View content) {
            super(content.getContext());
            this.dialog = dialog;
            this.window = window;
            this.decor = decor;
            this.content = content;
            parent = (ViewGroup) content.getParent();
            index = parent.indexOfChild(content);
            original = content.getLayoutParams();
            WindowManager.LayoutParams attrs = window.getAttributes();
            flags = attrs.flags;
            alpha = attrs.alpha;
            dimAmount = attrs.dimAmount;
            animations = attrs.windowAnimations;
            if ((flags & FLAG_DIM_BEHIND) != 0)
                setBackgroundColor(Color.argb(Math.round(255 * attrs.dimAmount), 0, 0, 0));
            setFocusableInTouchMode(true);
            setOnClickListener(ignored -> outsideTap());
            card = new FrameLayout(getContext());
            card.setClickable(true);
            // MaterialDialogs sets the backdrop on Window, not on MDRootLayout.
            Drawable background = decor.getBackground();
            Drawable.ConstantState state = background == null ? null : background.getConstantState();
            if (state == null) card.setBackgroundColor(Color.WHITE);
            else card.setBackground(state.newDrawable(getResources()).mutate());
            card.setClipToOutline(true);
            card.setElevation(6 * getResources().getDisplayMetrics().density);
            addView(card, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int h = MeasureSpec.getSize(heightSpec);
            int dialogWidth = window.getAttributes().width;
            int margin = Math.round(16 * getResources().getDisplayMetrics().density);
            int x = dialogWidth == MATCH_PARENT ? 0 : Math.min(w / 8, margin);
            if (dialogWidth > 0) x = Math.max(x, (w - dialogWidth) / 2);
            int y = Math.min(h / 8, margin);
            setPadding(x, y, x, y);
            super.onMeasure(widthSpec, heightSpec);
        }

        void mute() {
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.flags = (attrs.flags | MUTED) & ~FLAG_DIM_BEHIND;
            attrs.alpha = 0;
            attrs.windowAnimations = 0;
            window.setAttributes(attrs);
        }

        void mount(FrameLayout plane) {
            if (content.getParent() != parent || content.getRootView() != decor)
                throw new IllegalStateException("Dialog content changed before attach");
            parent.removeView(content);
            card.addView(content, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            // hide() / show() can change visibility without detaching the Window.
            onGlobalLayout();
            decor.getViewTreeObserver().addOnGlobalLayoutListener(this);
            plane.addView(this, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
            if (isShown()) {
                View input = dialog instanceof MaterialDialog ? ((MaterialDialog) dialog).getInputEditText() : null;
                if (input != null) input.requestFocus();
                else requestFocus();
            }
        }

        @Override public void onGlobalLayout() {
            setVisibility(decor.getVisibility());
        }

        void restore(boolean detached) {
            try {
                restoreContent();
            } finally {
                restoreWindow(detached);
            }
        }

        private void restoreContent() {
            ViewTreeObserver observer = decor.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
            View focused = findFocus();
            if (focused != null && focused.onCheckIsTextEditor() && isAttachedToWindow()) {
                InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && imm.isActive(focused)) imm.hideSoftInputFromWindow(getWindowToken(), 0);
            }
            HostedDialogBack.beforeDetach(this);
            if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
            if (content.getParent() == card) card.removeView(content);
            if (content.getParent() == null)
                parent.addView(content, Math.min(index, parent.getChildCount()), original);
        }

        private void restoreWindow(boolean detached) {
            WindowManager.LayoutParams attrs = window.getAttributes();
            int mask = MUTED | FLAG_DIM_BEHIND;
            attrs.flags = (attrs.flags & ~mask) | (flags & mask);
            attrs.alpha = alpha;
            attrs.dimAmount = dimAmount;
            attrs.windowAnimations = animations;
            // Dialog.dismiss() removes the decor before clearing mShowing.
            // Updating WindowManager there would target an already detached view.
            if (!detached && (decor.isAttachedToWindow() || decor.getParent() != null))
                window.setAttributes(attrs);
        }

        private void outsideTap() {
            // The scrim received a complete click. Window.shouldCloseOnTouch
            // checks DOWN on older releases and UP on newer ones. Leave both
            // cancelable and canceledOnTouchOutside to the original Dialog.
            if (!dialog.isShowing() || !isAttachedToWindow()) return;
            long now = SystemClock.uptimeMillis();
            MotionEvent outside = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, -10000f, -10000f, 0);
            try {
                if (!dialog.onTouchEvent(outside) && dialog.isShowing()) {
                    outside.setAction(MotionEvent.ACTION_UP);
                    dialog.onTouchEvent(outside);
                }
            } finally {
                outside.recycle();
            }
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (back.consume(this, event)) return true;
            return event.getKeyCode() == KeyEvent.KEYCODE_BACK
                    ? dialog.dispatchKeyEvent(event) : super.dispatchKeyEvent(event);
        }
    }
}
