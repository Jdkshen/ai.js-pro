package com.stardust.autojs.core.ui;

import android.graphics.Paint;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Keep;
import androidx.cardview.widget.CardView;

import com.google.android.material.button.MaterialButton;
import com.makeramen.roundedimageview.RoundedImageView;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/**
 * Fit a single mounted Studio component to its content area. Width mode
 * measures each parent. Proportional mode has one scale for the entire page.
 * No callbacks into a script during layout, even when the engine is busy.
 */
@Keep
public final class StudioComponentSizing implements View.OnLayoutChangeListener {
    private final IdentityHashMap<View, ArrayList<Child>> groups = new IdentityHashMap<>();
    private View page;
    private ArrayList<DesignBox> boxes;
    private double designPixels;
    private int lastWidth;

    private StudioComponentSizing() {}

    public static StudioComponentSizing create() {
        return new StudioComponentSizing();
    }

    /**
     * The component root is a full-width frame or scroll viewport. Leave its
     * LayoutParams alone: it may belong to a caller-owned weighted container
     * or be moved from a staging parent into the project's real layout.
     */
    public void watchProportional(ViewGroup root, int designWidth, double initialWidthDp) {
        if (root == null || designWidth < 1 || page != null || !groups.isEmpty())
            throw new IllegalArgumentException("无效的等比组件或重复挂载");
        double density = root.getResources().getDisplayMetrics().density;
        designPixels = designWidth * density;
        boxes = new ArrayList<>();
        capture(root, 0);
        page = root;
        root.addOnLayoutChangeListener(this);
        int measured = root.getWidth();
        if (measured <= 0 && initialWidthDp > 0 && initialWidthDp <= 4096)
            measured = (int) Math.round(initialWidthDp * density);
        fitPage(measured);
    }

    private void capture(ViewGroup parent, int parentContentHeight) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            DesignBox box = new DesignBox(child, parentContentHeight);
            boxes.add(box);
            if (child instanceof ViewGroup) capture((ViewGroup) child, box.contentHeight);
        }
    }

    private void fitPage(int available) {
        if (available <= 0 || available == lastWidth) return;
        lastWidth = available;
        double scale = available / designPixels;
        for (DesignBox box : boxes) box.fit(scale);
    }

    public void watch(View control, boolean wrapped, int base, int x, int width) {
        View item = wrapped ? (View) control.getParent() : control;
        ViewParent parent = item.getParent();
        if (!(parent instanceof ViewGroup) || !(item.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)
                || base < 1) throw new IllegalArgumentException("组件缺少可调整的父布局");
        View box = (View) parent;
        ArrayList<Child> children = groups.get(box);
        if (children == null) {
            children = new ArrayList<>();
            groups.put(box, children);
            box.addOnLayoutChangeListener(this);
        }
        Child child = new Child(item, base, x, width);
        children.add(child);
        child.fit(box.getWidth() - box.getPaddingLeft() - box.getPaddingRight());
    }

    @Override
    public void onLayoutChange(View box, int left, int top, int right, int bottom,
                               int oldLeft, int oldTop, int oldRight, int oldBottom) {
        if (box == page) {
            fitPage(right - left);
            return;
        }
        ArrayList<Child> children = groups.get(box);
        if (children == null) return;
        int available = right - left - box.getPaddingLeft() - box.getPaddingRight();
        for (Child child : children) child.fit(available);
    }

    public void dispose() {
        if (page != null) {
            page.removeOnLayoutChangeListener(this);
            page = null;
            boxes.clear();
            lastWidth = 0;
        }
        for (View box : groups.keySet()) box.removeOnLayoutChangeListener(this);
        groups.clear();
    }

    /** Snapshot only dimensions, never strings, listeners, values or scroll position. */
    private static final class DesignBox {
        final View view;
        final int width, height, left, top, right, bottom;
        final int padLeft, padTop, padRight, padBottom, contentHeight, maxLines;
        final float textPx, radius;

        DesignBox(View view, int parentHeight) {
            this.view = view;
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            width = lp.width;
            height = lp.height;
            ViewGroup.MarginLayoutParams margins = lp instanceof ViewGroup.MarginLayoutParams
                    ? (ViewGroup.MarginLayoutParams) lp : null;
            left = margins == null ? 0 : margins.leftMargin;
            top = margins == null ? 0 : margins.topMargin;
            right = margins == null ? 0 : margins.rightMargin;
            bottom = margins == null ? 0 : margins.bottomMargin;
            padLeft = view.getPaddingLeft();
            padTop = view.getPaddingTop();
            padRight = view.getPaddingRight();
            padBottom = view.getPaddingBottom();
            // A rounded button/text has MATCH_PARENT inside the fixed card.
            // A wrap-content text, including a long update, must stay unlimited.
            int fixed = height == ViewGroup.LayoutParams.MATCH_PARENT ? parentHeight - top - bottom : height;
            contentHeight = Math.max(0, fixed - padTop - padBottom);
            textPx = view instanceof TextView ? ((TextView) view).getTextSize() : 0;
            maxLines = view instanceof TextView && !(view instanceof EditText)
                    ? ((TextView) view).getMaxLines() : 0;
            if (view instanceof CardView) radius = ((CardView) view).getRadius();
            else if (view instanceof MaterialButton) radius = ((MaterialButton) view).getCornerRadius();
            else if (view instanceof RoundedImageView) radius = ((RoundedImageView) view).getMaxCornerRadius();
            else radius = 0;
        }

        // Keep -1/-2 (match/wrap) and 0 (weight); round opposite edges to
        // avoid opening a seam between adjacent design rectangles.
        static int extent(int offset, int size, double scale) {
            if (size <= 0) return size;
            return Math.max(1, (int) (Math.round((offset + (double) size) * scale) - Math.round(offset * scale)));
        }

        void fit(double scale) {
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            int w = extent(left, width, scale), h = extent(top, height, scale);
            boolean changed = lp.width != w || lp.height != h;
            lp.width = w;
            lp.height = h;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                int l = (int) Math.round(left * scale), t = (int) Math.round(top * scale);
                int r = (int) Math.round(right * scale), b = (int) Math.round(bottom * scale);
                if (m.leftMargin != l || m.rightMargin != r || m.topMargin != t || m.bottomMargin != b) {
                    m.setMargins(l, t, r, b);
                    changed = true;
                }
            }
            if (changed) view.setLayoutParams(lp);
            if (radius > 0) {
                float px = (float) (radius * scale);
                if (view instanceof CardView) ((CardView) view).setRadius(px);
                else if (view instanceof MaterialButton) ((MaterialButton) view).setCornerRadius(Math.round(px));
                else if (view instanceof RoundedImageView) ((RoundedImageView) view).setCornerRadius(px);
            }
            if (!(view instanceof CardView)) {
                view.setPadding((int) Math.round(padLeft * scale), (int) Math.round(padTop * scale),
                        (int) Math.round(padRight * scale), (int) Math.round(padBottom * scale));
            }
            if (textPx > 0) {
                TextView text = (TextView) view;
                text.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(1f, (float) (textPx * scale)));
                if (contentHeight > 0 && maxLines > 1) {
                    int room = h > 0 ? h - text.getPaddingTop() - text.getPaddingBottom()
                            : (int) Math.round(contentHeight * scale);
                    Paint.FontMetricsInt font = text.getPaint().getFontMetricsInt();
                    if (text.getIncludeFontPadding()) room -= font.ascent - font.top + font.bottom - font.descent;
                    int rows = Math.max(1, room / Math.max(1, text.getLineHeight()));
                    int cap = Math.min(rows, maxLines);
                    if (text.getMaxLines() != cap) text.setMaxLines(cap);
                }
            }
        }
    }

    private static final class Child {
        final View view;
        final int base, x, width;

        Child(View view, int base, int x, int width) {
            this.view = view;
            this.base = base;
            this.x = x;
            this.width = width;
        }

        void fit(int available) {
            if (available <= 0) return;
            // Derive both edges from the original draft on every resize. Repeated
            // narrowing and widening must not accumulate rounding error.
            int left = (int) Math.round(x * (double) available / base);
            int right = width < 0 ? available : (int) Math.round((x + width) * (double) available / base);
            int size = Math.max(1, right - left);
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            if (lp.leftMargin == left && lp.width == size) return;
            lp.leftMargin = left;
            lp.width = size;
            view.setLayoutParams(lp);
        }
    }
}
