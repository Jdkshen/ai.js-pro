package com.stardust.autojs.execution;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.DataSetObserver;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.SpinnerAdapter;
import android.widget.TextView;

import com.stardust.autojs.core.ui.widget.JsSpinner;

/** A local Activity has no task token. Keep the spinner's choice list in its
 * own page instead of asking AppCompat to show an independent Window. */
public final class HostedSpinnerDialog extends FrameLayout {
    public interface Host {
        boolean showHostedSpinner(Spinner spinner);
        default boolean hasExternalSpinnerHost(Spinner spinner) { return false; }
    }

    private static Activity hostedOwner(Spinner spinner) {
        Context context = spinner.getContext();
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        if (!(context instanceof Activity)) return null;
        Activity owner = (Activity) context;
        if (!(owner.getParent() instanceof ViewHostActivityOwner)
                && !(owner instanceof Host && ((Host) owner).hasExternalSpinnerHost(spinner))) return null;
        return owner;
    }

    // A Node customView can have an application-themed Context. An enclosing
    // modal owns these controls even when no Activity is reachable via it.
    private static Host modalHost(Spinner spinner) {
        for (ViewParent p = spinner.getParent(); p != null; p = p.getParent())
            if (p instanceof Host) return (Host) p;
        return null;
    }

    public static boolean hasHost(Spinner spinner) {
        return modalHost(spinner) != null || hostedOwner(spinner) != null;
    }

    /** null means this is an ordinary spinner and AppCompat should handle it. */
    public static Boolean performClick(Spinner spinner) {
        Host modal = modalHost(spinner);
        if (modal != null) return modal.showHostedSpinner(spinner);
        Activity owner = hostedOwner(spinner);
        if (owner == null) return null;
        return owner instanceof Host && !owner.isFinishing() && !owner.isDestroyed()
                && ((Host) owner).showHostedSpinner(spinner);
    }

    public static HostedSpinnerDialog top(FrameLayout plane) {
        if (plane == null || plane.getChildCount() == 0) return null;
        View child = plane.getChildAt(plane.getChildCount() - 1);
        return child instanceof HostedSpinnerDialog ? (HostedSpinnerDialog) child : null;
    }

    public static void dismiss(FrameLayout plane) {
        HostedSpinnerDialog popup = top(plane);
        if (popup != null) popup.dismiss();
    }

    public static void dismissFor(FrameLayout plane, Host modal) {
        HostedSpinnerDialog popup = top(plane);
        if (popup != null && popup.modal == modal) popup.dismiss();
    }

    public static boolean show(Spinner spinner, FrameLayout plane, Runnable onDismiss) {
        if (plane == null || !plane.isShown() || !spinner.isShown() || !spinner.isEnabled()
                || !plane.isAttachedToWindow() || spinner.getRootView() != plane.getRootView()) return false;
        HostedSpinnerDialog current = top(plane);
        if (current != null) return current.spinner == spinner;
        SpinnerAdapter adapter = spinner.getAdapter();
        if (adapter == null || adapter.isEmpty()) return false;
        HostedSpinnerDialog popup = new HostedSpinnerDialog(spinner, adapter, onDismiss);
        plane.addView(popup, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        popup.requestFocus();
        return true;
    }

    private final Spinner spinner;
    private final Host modal;
    private final boolean dropdown;
    private final LinearLayout card;
    private HostedSpinnerBounds bounds;
    private final SpinnerAdapter entries;
    private final Runnable onDismiss;
    private final HostedDialogBack back = new HostedDialogBack();
    // A script can replace the entire adapter or remove the control without
    // sending a change through the old adapter. Do not retain a stale modal.
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener checkOwner = this::checkOwner;

    private void checkOwner() {
        if (spinner.getAdapter() != entries || !spinner.isAttachedToWindow() || modalHost(spinner) != modal
                || spinner.getRootView() != getRootView()) dismiss();
    }

    private final DataSetObserver observer = new DataSetObserver() {
        @Override public void onChanged() { dismiss(); }
        @Override public void onInvalidated() { dismiss(); }
    };

    private HostedSpinnerDialog(Spinner spinner, SpinnerAdapter adapter, Runnable onDismiss) {
        super(spinner.getContext());
        this.spinner = spinner;
        this.modal = modalHost(spinner);
        dropdown = spinner instanceof JsSpinner && !((JsSpinner) spinner).usesDialogMode();
        this.entries = adapter;
        this.onDismiss = onDismiss;
        setBackgroundColor(dropdown ? 0x1a000000 : 0x66000000);
        setFocusableInTouchMode(true);
        setOnClickListener(v -> dismiss());

        card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setClipToOutline(true);
        card.setElevation(dp(6));
        GradientDrawable bg = new GradientDrawable();
        android.content.res.TypedArray colors = getContext().obtainStyledAttributes(
                new int[] {android.R.attr.colorBackground});
        try { bg.setColor(colors.getColor(0, 0xfffafafa)); } finally { colors.recycle(); }
        bg.setCornerRadius(dp(16));
        card.setBackground(bg);
        card.setPadding(0, dp(8), 0, dp(8));
        CharSequence title = dropdown ? null : spinner.getPrompt();
        if (title != null && title.length() != 0) {
            TextView prompt = new TextView(getContext());
            prompt.setText(title);
            prompt.setMaxLines(2);
            prompt.setEllipsize(TextUtils.TruncateAt.END);
            prompt.setTextSize(18);
            prompt.setPadding(dp(20), dp(12), dp(20), dp(8));
            card.addView(prompt);
        }
        ListView list = new ListView(getContext());
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setAdapter(new Choices());
        int selected = spinner.getSelectedItemPosition();
        if (selected >= 0 && selected < adapter.getCount()) {
            list.setItemChecked(selected, true);
            list.setSelection(selected);
        }
        list.setOnItemClickListener((parent, row, position, id) -> {
            boolean valid = getParent() instanceof FrameLayout && top((FrameLayout) getParent()) == this
                    && isShown() && spinner.isShown() && spinner.isEnabled()
                    && spinner.getAdapter() == entries && modalHost(spinner) == modal
                    && position >= 0 && position < entries.getCount()
                    && enabled(position) && entries.getItemId(position) == id;
            dismiss();
            if (!valid) return;
            spinner.setSelection(position);
            if (spinner.getOnItemClickListener() != null) spinner.performItemClick(null, position, id);
        });
        card.addView(list, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        addView(card, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        if (dropdown) {
            int height = MeasureSpec.getSize(h);
            // The page and its dialog layer are separately transformed siblings.
            // Screen coordinates cannot be used directly at 60% or in stretch mode.
            RectF anchor = new RectF(0, 0, spinner.getWidth(), spinner.getHeight());
            Matrix toPage = new Matrix();
            if (toRoot(this).invert(toPage)) {
                toRoot(spinner).mapRect(anchor);
                toPage.mapRect(anchor);
            }
            int wanted = spinner.getDropDownWidth();
            if (wanted == LayoutParams.MATCH_PARENT) wanted = spinner.getWidth();
            else if (wanted < 0) wanted = Math.max(spinner.getWidth(), dp(200));
            bounds = new HostedSpinnerBounds(width, height, dp(8), Math.round(anchor.left),
                    Math.round(anchor.top), Math.round(anchor.right), Math.round(anchor.bottom),
                    spinner.getLayoutDirection() == LAYOUT_DIRECTION_RTL, wanted,
                    spinner.getDropDownHorizontalOffset(), spinner.getDropDownVerticalOffset(), dp(336));
            card.measure(MeasureSpec.makeMeasureSpec(bounds.width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(bounds.maxHeight, MeasureSpec.AT_MOST));
            setMeasuredDimension(width, height);
            return;
        }
        int x = Math.max((width - dp(560)) / 2, Math.min(width / 8, dp(20)));
        int y = Math.min(MeasureSpec.getSize(h) / 8, dp(16));
        setPadding(x, y, x, y);
        super.onMeasure(w, h);
    }

    private static Matrix toRoot(View view) {
        Matrix result = new Matrix();
        while (view.getParent() instanceof View) {
            View parent = (View) view.getParent();
            result.postConcat(view.getMatrix());
            result.postTranslate(view.getLeft() - parent.getScrollX(), view.getTop() - parent.getScrollY());
            view = parent;
        }
        return result;
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (!dropdown) {
            super.onLayout(changed, left, top, right, bottom);
            return;
        }
        int height = card.getMeasuredHeight();
        int y = bounds.top(height);
        card.layout(bounds.left, y, bounds.left + bounds.width, y + height);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        entries.registerDataSetObserver(observer);
        getViewTreeObserver().addOnGlobalLayoutListener(checkOwner);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(checkOwner);
        entries.unregisterDataSetObserver(observer);
        super.onDetachedFromWindow();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
        if (back.consume(this, event)) return true;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) dismiss();
        return true;
    }

    private void dismiss() {
        if (!(getParent() instanceof FrameLayout)) return;
        HostedDialogBack.beforeDetach(this);
        ((FrameLayout) getParent()).removeView(this);
        if (onDismiss != null) onDismiss.run();
    }

    private boolean enabled(int position) {
        return !(entries instanceof ListAdapter) || ((ListAdapter) entries).isEnabled(position);
    }

    /** Use the real adapter's entry layout, colors and disabled state. */
    private final class Choices extends BaseAdapter {
        @Override public int getCount() { return entries.getCount(); }
        @Override public Object getItem(int pos) { return entries.getItem(pos); }
        @Override public long getItemId(int pos) { return entries.getItemId(pos); }
        @Override public boolean areAllItemsEnabled() {
            return !(entries instanceof ListAdapter) || ((ListAdapter) entries).areAllItemsEnabled();
        }
        @Override public boolean isEnabled(int pos) { return enabled(pos); }
        @Override public View getView(int pos, View recycled, ViewGroup parent) {
            return entries.getDropDownView(pos, recycled, parent);
        }
    }
}
