package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/** The inspector keeps its full-size controls when the window needs a second row. */
final class InspectorControlsRow extends LinearLayout {
    private final View leading;
    private final HorizontalScrollView trailing;
    private final int minimumLeading;
    private final int trailingWidth;
    private final int rowHeight;
    private final int stackedLeadingHeight;

    InspectorControlsRow(Context context, View leading, View actions,
                         int minimumLeading, int trailingWidth, int rowHeight, int stackedLeadingHeight) {
        super(context);
        this.leading = leading;
        this.minimumLeading = minimumLeading;
        this.trailingWidth = trailingWidth;
        this.rowHeight = rowHeight;
        this.stackedLeadingHeight = stackedLeadingHeight;
        setGravity(Gravity.CENTER_VERTICAL);
        addView(leading, new LayoutParams(0, rowHeight, 1));

        trailing = new HorizontalScrollView(context);
        trailing.setHorizontalScrollBarEnabled(false);
        trailing.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        trailing.addView(actions, new FrameLayout.LayoutParams(trailingWidth, rowHeight));
        addView(trailing, new LayoutParams(trailingWidth, rowHeight));
    }

    void setActionsVisible(boolean visible) {
        trailing.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int available = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? minimumLeading + trailingWidth : MeasureSpec.getSize(widthMeasureSpec);
        boolean needsStack = trailing.getVisibility() == View.VISIBLE && available < minimumLeading + trailingWidth;
        int orientation = needsStack ? VERTICAL : HORIZONTAL;
        if (getOrientation() != orientation) setOrientation(orientation);

        LayoutParams leadingParams = (LayoutParams) leading.getLayoutParams();
        leadingParams.width = needsStack ? LayoutParams.MATCH_PARENT : 0;
        leadingParams.height = needsStack ? stackedLeadingHeight : rowHeight;
        leadingParams.weight = needsStack ? 0 : 1;
        LayoutParams trailingParams = (LayoutParams) trailing.getLayoutParams();
        trailingParams.width = Math.min(available, trailingWidth);
        trailingParams.gravity = needsStack ? Gravity.END : Gravity.CENTER_VERTICAL;
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
