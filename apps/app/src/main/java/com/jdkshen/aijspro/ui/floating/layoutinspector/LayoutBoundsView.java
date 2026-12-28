package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import androidx.annotation.Nullable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.stardust.view.accessibility.NodeInfo;
import com.stardust.util.ViewUtil;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.function.Consumer;

/**
 * Created by Stardust on 2017/3/10.
 */

public class LayoutBoundsView extends View {

    private NodeInfo mTouchedNode;
    private InspectorSession session;
    void setInspectorSession(InspectorSession value) { session = value; }

    private Rect displayBounds(NodeInfo node) {
        return session == null ? node.getBoundsInScreen() : session.bounds(node);
    }
    private Paint mBoundsPaint;
    private Paint mFillingPaint;
    private OnNodeInfoSelectListener mOnNodeInfoSelectListener;
    private Consumer<Point> mOnEmptyTapListener;
    private int mTouchedNodeBoundsColor;
    private int mNormalNodeBoundsColor;
    private final RectF mTouchedNodeBounds = new RectF();
    private final Path mBoundsPath = new Path();
    private final IdentityHashMap<NodeInfo, InspectorHitIndex.Item<NodeInfo>> mGeometry = new IdentityHashMap<>();
    private InspectorHitIndex<NodeInfo> mHitIndex = new InspectorHitIndex<>(Collections.emptyList());
    private InspectorHitIndex.Item<NodeInfo> mTouchedGeometry;
    private boolean mTrackingTouch;
    private boolean mMovedBeyondTap;
    private int mTouchSlop;
    private float mTouchStartX, mTouchStartY;
    private Point mSelectionTouch;

    private final int[] mBoundsInScreen = new int[2];
    private int mWindowLeft;
    protected int mStatusBarHeight;

    public LayoutBoundsView(Context context) {
        super(context);
        init();
    }

    public LayoutBoundsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LayoutBoundsView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    public LayoutBoundsView(Context context, @Nullable AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        init();
    }


    public void setOnNodeInfoSelectListener(OnNodeInfoSelectListener onNodeInfoSelectListener) {
        mOnNodeInfoSelectListener = onNodeInfoSelectListener;
    }

    void setOnEmptyTapListener(Consumer<Point> listener) {
        mOnEmptyTapListener = listener;
    }

    public void setRootNode(NodeInfo rootNode) {
        mTouchedNode = null;
        mTouchedGeometry = null;
        mTouchedNodeBounds.setEmpty();
        mTrackingTouch = false;
        mGeometry.clear(); mBoundsPath.rewind();
        ArrayList<InspectorHitIndex.Item<NodeInfo>> entries = new ArrayList<>();
        ArrayDeque<NodeInfo> pending = new ArrayDeque<>();
        if (rootNode != null) pending.add(rootNode);
        while (!pending.isEmpty()) {
            NodeInfo node = pending.removeFirst();
            if (mGeometry.containsKey(node)) continue;
            Rect bounds = displayBounds(node);
            InspectorHitIndex.Item<NodeInfo> item = new InspectorHitIndex.Item<>(node,
                    bounds.left, bounds.top, bounds.right, bounds.bottom);
            mGeometry.put(node, item); entries.add(item);
            if (item.isValid()) mBoundsPath.addRect(item.left, item.top, item.right, item.bottom, Path.Direction.CW);
            for (NodeInfo child : node.getChildren()) if (child != null) pending.add(child);
        }
        mHitIndex = new InspectorHitIndex<>(entries);
        invalidate();
    }


    private void init() {
        mTouchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        AppThemePalette palette = FloatingUiStyle.palette(getContext());
        mTouchedNodeBoundsColor = palette.accent;
        mNormalNodeBoundsColor = androidx.core.graphics.ColorUtils.setAlphaComponent(palette.accent, 160);
        mBoundsPaint = new Paint();
        mBoundsPaint.setAntiAlias(true);
        mBoundsPaint.setStyle(Paint.Style.STROKE);
        mFillingPaint = new Paint();
        mFillingPaint.setStyle(Paint.Style.FILL);
        mFillingPaint.setColor(palette.scrim);
        setWillNotDraw(false);
        mStatusBarHeight = ViewUtil.getStatusBarHeight(getContext());
    }


    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        updateWindowOrigin();
        if (mTouchedGeometry != null) {
            canvas.save();
            canvas.clipRect(mTouchedNodeBounds, Region.Op.DIFFERENCE);
        }
        canvas.drawRect(0, 0, getWidth(), getHeight(), mFillingPaint);
        if (mTouchedGeometry != null) {
            canvas.restore();
        }
        canvas.save(); canvas.translate(-mWindowLeft, -mStatusBarHeight);
        mBoundsPaint.setColor(mNormalNodeBoundsColor);
        canvas.drawPath(mBoundsPath, mBoundsPaint);
        if (mTouchedGeometry != null) {
            float normalWidth = mBoundsPaint.getStrokeWidth();
            // A contrasting halo keeps the themed selection visible on an arbitrary captured screen.
            mBoundsPaint.setStrokeWidth(normalWidth + FloatingUiStyle.dp(getContext(), 3));
            mBoundsPaint.setColor(FloatingUiStyle.onColor(mTouchedNodeBoundsColor));
            canvas.drawRect(mTouchedGeometry.left, mTouchedGeometry.top,
                    mTouchedGeometry.right, mTouchedGeometry.bottom, mBoundsPaint);
            mBoundsPaint.setStrokeWidth(normalWidth + FloatingUiStyle.dp(getContext(), 1));
            mBoundsPaint.setColor(mTouchedNodeBoundsColor);
            canvas.drawRect(mTouchedGeometry.left, mTouchedGeometry.top,
                    mTouchedGeometry.right, mTouchedGeometry.bottom, mBoundsPaint);
            mBoundsPaint.setStrokeWidth(normalWidth);
        }
        canvas.restore();
    }

    public Paint getBoundsPaint() {
        return mBoundsPaint;
    }

    public Paint getFillingPaint() {
        return mFillingPaint;
    }

    public void setTouchedNodeBoundsColor(int touchedNodeBoundsColor) {
        if (mTouchedNodeBoundsColor == touchedNodeBoundsColor) return;
        mTouchedNodeBoundsColor = touchedNodeBoundsColor;
        invalidate();
    }

    public void setNormalNodeBoundsColor(int normalNodeBoundsColor) {
        if (mNormalNodeBoundsColor == normalNodeBoundsColor) return;
        mNormalNodeBoundsColor = normalNodeBoundsColor;
        invalidate();
    }

    static void drawRect(Canvas canvas, Rect rect, int statusBarHeight, Paint paint) {
        canvas.drawRect(rect.left, (float) rect.top - statusBarHeight,
                rect.right, (float) rect.bottom - statusBarHeight, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { mTrackingTouch = false; return true; }
        if (action == MotionEvent.ACTION_DOWN) {
            mTrackingTouch = true;
            mMovedBeyondTap = false;
            mTouchStartX = event.getRawX();
            mTouchStartY = event.getRawY();
        }
        if (!mTrackingTouch) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN) mMovedBeyondTap = true;
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (!mMovedBeyondTap && action != MotionEvent.ACTION_DOWN) {
                mMovedBeyondTap = Math.abs(event.getRawX() - mTouchStartX) > mTouchSlop
                        || Math.abs(event.getRawY() - mTouchStartY) > mTouchSlop;
            }
            setSelectedNode(mHitIndex.find((int) event.getRawX(), (int) event.getRawY()));
        }
        if (action == MotionEvent.ACTION_UP) {
            mTrackingTouch = false;
            mSelectionTouch = new Point(Math.round(event.getRawX()), Math.round(event.getRawY()));
            try { performClick(); }
            finally { mSelectionTouch = null; }
        }
        return true;
    }

    @Nullable Point getSelectionTouch() { return mSelectionTouch; }

    @Override public boolean performClick() {
        super.performClick();
        if (mTouchedNode != null && mOnNodeInfoSelectListener != null)
            mOnNodeInfoSelectListener.onNodeSelect(mTouchedNode);
        else if (mTouchedNode == null && !mMovedBeyondTap && mSelectionTouch != null && mOnEmptyTapListener != null)
            mOnEmptyTapListener.accept(mSelectionTouch);
        return true;
    }

    public void setSelectedNode(NodeInfo selectedNode) {
        if (mTouchedNode == selectedNode) return;
        mTouchedNode = selectedNode;
        mTouchedGeometry = mGeometry.get(selectedNode);
        if (selectedNode != null && mTouchedGeometry == null) {
            Rect bounds = displayBounds(selectedNode);
            mTouchedGeometry = new InspectorHitIndex.Item<>(selectedNode,
                    bounds.left, bounds.top, bounds.right, bounds.bottom);
        }
        updateSelectedBounds();
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (updateWindowOrigin()) invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        mTrackingTouch = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (updateWindowOrigin()) invalidate();
    }

    private boolean updateWindowOrigin() {
        getLocationOnScreen(mBoundsInScreen);
        if (mWindowLeft == mBoundsInScreen[0] && mStatusBarHeight == mBoundsInScreen[1]) return false;
        mWindowLeft = mBoundsInScreen[0]; mStatusBarHeight = mBoundsInScreen[1]; updateSelectedBounds();
        return true;
    }

    private void updateSelectedBounds() {
        if (mTouchedGeometry == null) { mTouchedNodeBounds.setEmpty(); return; }
        mTouchedNodeBounds.set((float) mTouchedGeometry.left - mWindowLeft, (float) mTouchedGeometry.top - mStatusBarHeight,
                (float) mTouchedGeometry.right - mWindowLeft, (float) mTouchedGeometry.bottom - mStatusBarHeight);
    }

    public int getStatusBarHeight() {
        return mStatusBarHeight;
    }
}
