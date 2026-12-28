package com.stardust.autojs.engine.node24;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import com.stardust.autojs.execution.HostedDialogBack;
import com.stardust.autojs.execution.HostedSpinnerDialog;

/** A modal surface inside a single Node panel. Only content is moved: a DecorView
 * would still dispatch keys to the unshown Dialog and assume a top-level window. */
final class NodeHostedDialogLayer extends FrameLayout implements HostedSpinnerDialog.Host {
    final FrameLayout card;
    private final AlertDialog dialog;
    private final DialogInterface.OnKeyListener keys;
    private final boolean cancelable;
    private final Runnable cancel;
    private final HostedDialogBack back = new HostedDialogBack();

    NodeHostedDialogLayer(AlertDialog dialog, boolean cancelable, boolean outside,
                          DialogInterface.OnKeyListener keys, Runnable cancel) {
        super(dialog.getContext());
        this.dialog = dialog;
        this.keys = keys;
        this.cancelable = cancelable;
        this.cancel = cancel;
        View content = dialog.findViewById(android.R.id.content);
        if (content == null || !(content.getParent() instanceof ViewGroup))
            throw new IllegalStateException("无法取得 Node 对话框内容");
        ((ViewGroup) content.getParent()).removeView(content);
        setBackgroundColor(0x66000000);
        setFocusableInTouchMode(true);
        setClickable(true);
        if (outside) setOnClickListener(v -> cancel.run());
        card = new FrameLayout(getContext());
        // Consume taps in the gaps around the controls as well as on the controls.
        card.setClickable(true);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE); // NodeHostedDialogs uses Theme_Material_Light.
        background.setCornerRadius(dp(12));
        card.setBackground(background);
        card.setClipToOutline(true);
        card.setElevation(dp(6));
        card.addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(card, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        int x = Math.min(width / 8, dp(20));
        x = Math.max(x, (width - dp(560)) / 2);
        int y = Math.min(height / 8, dp(16));
        setPadding(x, y, x, y);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (back.consume(this, event)) return true;
        int key = event.getKeyCode();
        if (keys != null && keys.onKey(dialog, key, event)) return true;
        if (key != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
        if (cancelable && event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) cancel.run();
        return true;
    }

    void attachTo(FrameLayout plane) {
        if (getParent() == plane) return;
        if (getParent() != null) throw new IllegalStateException("Node 弹窗已绑定到其他托管窗口");
        plane.addView(this, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        requestFocus();
    }

    @Override public boolean showHostedSpinner(android.widget.Spinner spinner) {
        if (!(getParent() instanceof FrameLayout)) return false;
        FrameLayout plane = (FrameLayout) getParent();
        // Only the top dialog may create a choice layer. Keep the outer
        // dialog's modal state while the choice layer handles Back.
        if (plane.getChildAt(plane.getChildCount() - 1) != this) return false;
        View focused = findFocus();
        boolean shown = HostedSpinnerDialog.show(spinner, plane, () -> {
            if (getParent() == plane && plane.getChildAt(plane.getChildCount() - 1) == this && isShown())
                requestFocus();
        });
        if (shown) hideKeyboard(focused);
        return shown;
    }

    void detach() {
        if (!(getParent() instanceof FrameLayout)) return;
        FrameLayout plane = (FrameLayout) getParent();
        HostedSpinnerDialog.dismissFor(plane, this);
        hideKeyboard(findFocus());
        HostedDialogBack.beforeDetach(this);
        plane.removeView(this);
    }

    private void hideKeyboard(View focused) {
        if (focused != null && focused.onCheckIsTextEditor() && isAttachedToWindow()) {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && imm.isActive(focused)) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }
}
