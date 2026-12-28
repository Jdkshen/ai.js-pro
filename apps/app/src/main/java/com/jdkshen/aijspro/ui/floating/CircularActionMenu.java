package com.jdkshen.aijspro.ui.floating;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import com.jdkshen.aijspro.R;

/** One attached layer for the fan, its connectors, and its icon buttons. */
public class CircularActionMenu extends FrameLayout {
    private static final long DURATION_MS = 150L;
    private static final float MAX_FADE_STAGGER = 0.12f;
    private static final int CONNECTOR_COLOR = 0xFF83B6CF;
    private static final int STOP_CONNECTOR_COLOR = 0xFFCB827C;
    private final Paint connector = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float connectorGap;
    private final float radius;
    private final double arc;
    private RadialMenuGeometry geometry;
    private ValueAnimator animator;
    private Runnable onOutsideTouch = () -> { };
    private Runnable onExpanded = () -> { };
    private Runnable onCollapsed = () -> { };
    private float mainVisualRadius;
    private float progress;
    private boolean opening;

    public CircularActionMenu(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        connectorGap = 0.2f * density;
        TypedArray attributes = context.obtainStyledAttributes(attrs, R.styleable.CircularActionMenu);
        try {
            radius = attributes.getDimension(R.styleable.CircularActionMenu_cam_radius, 98.4f * density);
            arc = Math.toRadians(attributes.getInt(R.styleable.CircularActionMenu_cam_angle, 165));
        } finally {
            attributes.recycle();
        }
        connector.setStrokeWidth(density);
        connector.setStrokeCap(Paint.Cap.ROUND);
        setClipChildren(false);
        setVisibility(INVISIBLE);
    }

    void setOnOutsideTouch(Runnable callback) { onOutsideTouch = callback; }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch.run();
            return false;
        }
        return super.dispatchTouchEvent(event);
    }

    float getRadius() { return radius; }

    double getArc() { return arc; }

    void setTransitionListeners(Runnable expanded, Runnable collapsed) {
        onExpanded = expanded;
        onCollapsed = collapsed;
    }

    void expand(RadialMenuGeometry newGeometry, int mainBallSize) {
        geometry = newGeometry;
        mainVisualRadius = mainBallSize / 2f;
        opening = true;
        setItemsEnabled(false);
        requestLayout();
        updateProgress(progress);
        setVisibility(VISIBLE);
        animateTo(1f);
    }

    void collapse() {
        if (!opening) return;
        opening = false;
        setItemsEnabled(false);
        animateTo(0f);
    }

    void collapseImmediately() {
        cancelAnimation();
        opening = false;
        setItemsEnabled(false);
        updateProgress(0f);
        setVisibility(INVISIBLE);
    }

    boolean isExpanded() { return opening; }

    boolean isShowingFan() { return getVisibility() == VISIBLE; }

    private void animateTo(float target) {
        cancelAnimation();
        if (progress == target || !ValueAnimator.areAnimatorsEnabled()) {
            finishTransition(target);
            return;
        }
        animator = ValueAnimator.ofFloat(progress, target);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.setDuration(Math.max(1, Math.round(DURATION_MS * Math.abs(target - progress))));
        animator.addUpdateListener(value -> updateProgress((float) value.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                animator = null;
                finishTransition(target);
            }
        });
        animator.start();
    }

    private void finishTransition(float target) {
        updateProgress(target);
        if (target == 1f) {
            setItemsEnabled(true);
            onExpanded.run();
        } else {
            setVisibility(INVISIBLE);
            onCollapsed.run();
        }
    }

    private void updateProgress(float value) {
        progress = value;
        if (geometry == null) return;
        int count = getChildCount();
        for (int index = 0; index < count; index++) {
            getChildAt(index).setAlpha(fadeAlpha(value, index, count));
        }
        invalidate();
    }

    private static float fadeAlpha(float value, int index, int count) {
        if (value == 0f || value == 1f || count <= 1) return value;
        float delay = MAX_FADE_STAGGER * index / (count - 1);
        return Math.max(0f, Math.min(1f, (value - delay) / (1f - MAX_FADE_STAGGER)));
    }

    private void setItemsEnabled(boolean enabled) {
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setEnabled(enabled);
    }

    private void cancelAnimation() {
        if (animator == null) return;
        animator.removeAllListeners();
        animator.removeAllUpdateListeners();
        animator.cancel();
        animator = null;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        if (geometry == null) {
            setMeasuredDimension(1, 1);
            return;
        }
        int itemSpec = MeasureSpec.makeMeasureSpec(geometry.itemSize, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(itemSpec, itemSpec);
        setMeasuredDimension(geometry.width, geometry.height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (geometry == null) return;
        for (int i = 0; i < getChildCount(); i++) {
            int x = geometry.itemX[i];
            int y = geometry.itemY[i];
            getChildAt(i).layout(x, y, x + geometry.itemSize, y + geometry.itemSize);
        }
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (geometry != null && progress > 0f) {
            float half = geometry.itemSize / 2f;
            float startRadius = mainVisualRadius + connectorGap;
            float targetRadius = half + connectorGap;
            for (int i = 0; i < getChildCount(); i++) {
                View item = getChildAt(i);
                float alpha = item.getAlpha();
                if (alpha <= 0f) continue;
                float dx = geometry.itemX[i] + half - geometry.anchorX;
                float dy = geometry.itemY[i] + half - geometry.anchorY;
                float distance = (float) Math.hypot(dx, dy);
                if (distance <= startRadius + targetRadius) continue;
                connector.setColor(item.getId() == R.id.floating_stop_all
                        ? STOP_CONNECTOR_COLOR : CONNECTOR_COLOR);
                connector.setAlpha(Math.round(184 * alpha));
                float start = startRadius / distance;
                float end = 1 - targetRadius / distance;
                canvas.drawLine(geometry.anchorX + dx * start, geometry.anchorY + dy * start,
                        geometry.anchorX + dx * end, geometry.anchorY + dy * end, connector);
            }
        }
        super.dispatchDraw(canvas);
    }

    @Override protected void onDetachedFromWindow() {
        collapseImmediately();
        super.onDetachedFromWindow();
    }
}
