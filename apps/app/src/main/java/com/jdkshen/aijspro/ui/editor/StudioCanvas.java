package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Single live view hierarchy on a pan/zoom plane. No bitmap snapshots or remote content. */
final class StudioCanvas extends FrameLayout {
    static final class Position {
        float x, y, zoom;
        void reset() { zoom = 0; }
    }

    private final float density;
    private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] gridPoints = new float[4096];
    private final View plane;
    private final TextView percent;
    private final Position pos;
    private final ScaleGestureDetector pinch;
    private final int slop;
    private float lastX, lastY;
    private boolean moved, scaling;
    interface Tool {
        boolean start(float x, float y, float factor);
        void drag(float x, float y);
        void finish(boolean moved, boolean cancel);
    }
    Tool tool;
    boolean interactive;
    private boolean drawing;
    private float downX, downY;
    private int[] pendingFocus;

    StudioCanvas(Context context, View plane, int width, TextView percent, Position pos, boolean dark) {
        super(context);
        this.plane = plane;
        this.percent = percent;
        this.pos = pos;
        density = getResources().getDisplayMetrics().density;
        dots.setColor(dark ? 0x557f93ac : 0x5678879d);
        dots.setStrokeCap(Paint.Cap.ROUND);
        dots.setStrokeWidth(1.7f * density);
        setWillNotDraw(false);
        setClipToOutline(true);
        setClickable(true);
        plane.setPivotX(0);
        plane.setPivotY(0);
        addView(plane, new LayoutParams(width, LayoutParams.WRAP_CONTENT));
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
        plane.measure(MeasureSpec.makeMeasureSpec(plane.getLayoutParams().width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        plane.layout(0, 0, plane.getMeasuredWidth(), plane.getMeasuredHeight());
        if (pendingFocus != null) {
            int[] r = pendingFocus;
            pendingFocus = null;
            focus(r[0],r[1],r[2],r[3]);
        } else if (pos.zoom == 0) fit(false);
        else sync();
    }

    void focus(int x, int y, int width, int height) {
        if (getWidth() == 0 || plane.getWidth() == 0) {
            pendingFocus = new int[]{x,y,width,height};
            return;
        }
        pos.zoom = Math.max(.12f, Math.min(1f, Math.min((getWidth()-32*density)/width,(getHeight()-22*density)/height)));
        pos.x = getWidth()*.5f - (x+width*.5f)*pos.zoom;
        pos.y = getHeight()*.5f - (y+height*.5f)*pos.zoom;
        sync();
    }

    void fit(boolean entire) {
        float w = (getWidth() - 32*density) / Math.max(1,plane.getWidth());
        float h = (getHeight() - 32*density) / Math.max(1,plane.getHeight());
        pos.zoom = Math.max(.12f, Math.min(1f, entire ? Math.min(w,h) : Math.min(w,Math.max(.78f,h))));
        pos.x = (getWidth() - plane.getWidth()*pos.zoom)/2;
        pos.y = Math.max(16*density, (getHeight() - plane.getHeight()*pos.zoom)/2);
        sync();
    }

    void zoom(float factor) { zoom(factor, getWidth()/2f, getHeight()/2f); }

    private void zoom(float factor, float x, float y) {
        if (pos.zoom <= 0) return;
        float next = Math.max(.12f, Math.min(2.5f,pos.zoom * factor));
        pos.x = x + (pos.x - x) * next/pos.zoom;
        pos.y = y + (pos.y - y) * next/pos.zoom;
        pos.zoom = next;
        sync();
    }

    void reveal(View child) {
        int top = child.getTop();
        for (View v = child; v.getParent() instanceof View && v.getParent() != plane;) {
            v = (View) v.getParent();
            top += v.getTop();
        }
        pos.y = getHeight()/2f - (top + child.getHeight()/2f)*pos.zoom;
        sync();
    }

    private float bound(float offset, int extent, int content) {
        return StudioDesign.offset(offset,extent,content*pos.zoom,16*density,tool!=null);
    }

    private void sync() {
        pos.x = bound(pos.x,getWidth(),plane.getWidth());
        pos.y = bound(pos.y,getHeight(),plane.getHeight());
        plane.setTranslationX(pos.x);
        plane.setTranslationY(pos.y);
        plane.setScaleX(pos.zoom);
        plane.setScaleY(pos.zoom);
        String label = Math.round(pos.zoom * 100) + "%";
        if (!label.contentEquals(percent.getText())) percent.setText(label);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float step = 16 * density * Math.max(.12f,pos.zoom);
        while (step < 11*density) step *= 2;
        while (step > 23*density) step /= 2;
        // Batch the original round dots without allocating during pinch/pan.
        int count = 0;
        float firstY = pos.y % step;
        for (float x = pos.x % step; x < getWidth(); x += step) {
            for (float y = firstY; y < getHeight(); y += step) {
                gridPoints[count++] = x;
                gridPoints[count++] = y;
                if (count == gridPoints.length) {
                    canvas.drawPoints(gridPoints, 0, count, dots);
                    count = 0;
                }
            }
        }
        if (count > 0) canvas.drawPoints(gridPoints, 0, count, dots);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = lastX = x;
            downY = lastY = y;
            moved = scaling = false;
            drawing = tool != null && pos.zoom > 0 &&
                    tool.start((x-pos.x)/pos.zoom,(y-pos.y)/pos.zoom,pos.zoom);
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (event.getPointerCount() > 1) {
            if (drawing) tool.finish(moved,true);
            drawing = false;
            scaling = moved = true;
        }
        pinch.onTouchEvent(event);
        if (drawing) {
            // A fast stroke may have no MOVE event at its final coordinates.
            if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)
                    && (moved || Math.hypot(x-downX,y-downY) > slop)) {
                moved = true;
                tool.drag((x-downX)/pos.zoom, (y-downY)/pos.zoom);
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                drawing = false;
                getParent().requestDisallowInterceptTouchEvent(false);
                tool.finish(moved,action == MotionEvent.ACTION_CANCEL);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && !scaling && !interactive) {
            float dx = x-lastX, dy = y-lastY;
            if (moved || dx*dx+dy*dy > slop*slop) {
                moved = true;
                float oldY = pos.y;
                pos.x += dx;
                pos.y += dy;
                sync();
                // At a vertical edge hand the gesture back to the inspector's ScrollView.
                if (Math.abs(dy) > Math.abs(dx) && Math.abs(oldY-pos.y) < .1f)
                    getParent().requestDisallowInterceptTouchEvent(false);
                lastX = x;
                lastY = y;
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
            getParent().requestDisallowInterceptTouchEvent(false);
        if (tool != null) return true;
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) { return moved; }
}
