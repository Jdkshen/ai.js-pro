package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.widget.FrameLayout;

import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;

/** The tail and rounded card share one fill and border, with no seam between them. */
final class InspectorNodeMenuSurface extends FrameLayout {
    private final Path shape = new Path();
    private final Path tail = new Path();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] colors;
    private final int corner;
    private final int tailHalfWidth;
    private int tailHeight;
    private int tip;
    private boolean tailOnTop;

    InspectorNodeMenuSurface(Context context, AppThemePalette palette) {
        super(context);
        setWillNotDraw(false);
        colors = FloatingUiStyle.glassPanelColors(palette);
        corner = FloatingUiStyle.dp(context, FloatingUiStyle.INSPECTOR_PANEL_RADIUS_DP);
        tailHalfWidth = FloatingUiStyle.dp(context, 8);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(FloatingUiStyle.dp(context, 1));
        stroke.setColor(FloatingUiStyle.glassPanelBorderColor(palette));
    }

    void setTail(int height, int x, boolean onTop) {
        tailHeight = height;
        tip = x;
        tailOnTop = onTop;
        setPadding(0, onTop ? height : 0, 0, onTop ? 0 : height);
        updateShape(getWidth(), getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int width, int height, int previousWidth, int previousHeight) {
        super.onSizeChanged(width, height, previousWidth, previousHeight);
        updateShape(width, height);
    }

    private void updateShape(int width, int height) {
        shape.reset();
        float inset = stroke.getStrokeWidth() / 2f;
        float left = inset, right = width - inset;
        float top = inset + (tailOnTop ? tailHeight : 0);
        float bottom = height - inset - (tailOnTop ? 0 : tailHeight);
        if (right <= left || bottom <= top) return;
        float radius = Math.min(corner, Math.min(right - left, bottom - top) / 2);
        shape.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW);
        if (tailHeight > 0) {
            float halfWidth = Math.min(tailHalfWidth, (right - left) / 4);
            float cornerLimit = Math.min(radius + halfWidth, (right - left) / 2);
            float baseX = Math.max(left + cornerLimit, Math.min(right - cornerLimit, tip));
            float tipX = Math.max(left, Math.min(right, tip));
            float baseY = tailOnTop ? top + inset : bottom - inset;
            float tipY = tailOnTop ? inset : height - inset;
            tail.reset();
            tail.moveTo(tipX, tipY);
            tail.lineTo(baseX + halfWidth, baseY);
            tail.lineTo(baseX - halfWidth, baseY);
            tail.close();
            shape.op(tail, Path.Op.UNION);
        }
        fill.setShader(new LinearGradient(0, 0, width, height, colors, null, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawPath(shape, fill);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int saved = canvas.save();
        canvas.clipPath(shape);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(saved);
        canvas.drawPath(shape, stroke);
    }
}
