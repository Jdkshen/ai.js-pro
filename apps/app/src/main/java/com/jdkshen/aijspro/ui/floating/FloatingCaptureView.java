package com.jdkshen.aijspro.ui.floating;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Shows one captured frame; all sampled pixels and selection bounds use the original frame. */
final class FloatingCaptureView extends View {
    private static final String PIXEL_PREVIEW_DESCRIPTION = "截图预览，点按取色";
    private static final String LOUPE_PREVIEW_DESCRIPTION = "截图预览，点按取色，也可在放大镜中选点";
    private static final int LOUPE_PIXEL_SIZE = 9;

    private final Paint drawing = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF displayRect = new RectF();
    private final Rect selection = new Rect();
    private final Rect previousSelection = new Rect();
    private final Rect loupeSource = new Rect();
    private final RectF loupeFrame = new RectF();
    private final int selectionColor;
    private final Runnable changed;
    private Bitmap frame;
    private FloatingCaptureViewport viewport;
    private boolean choosingRegion;
    private boolean showingSelectionPreview;
    private boolean choosingFromLoupe;
    private int activePointer = -1;
    private int startX, startY;
    private int pixelX = -1, pixelY = -1;

    FloatingCaptureView(Context context, int backgroundColor, int selectionColor, Runnable changed) {
        super(context);
        this.selectionColor = selectionColor;
        this.changed = changed;
        setBackgroundColor(backgroundColor);
        setContentDescription(PIXEL_PREVIEW_DESCRIPTION);
        setClickable(true);
    }

    void setFrame(Bitmap frame) {
        this.frame = frame;
        selection.setEmpty();
        pixelX = pixelY = -1;
        setShowingSelectionPreview(false);
    }

    void setChoosingRegion(boolean choosingRegion) {
        this.choosingRegion = choosingRegion;
        setShowingSelectionPreview(false);
    }

    void setShowingSelectionPreview(boolean showing) {
        showingSelectionPreview = showing && choosingRegion && !selection.isEmpty();
        activePointer = -1;
        choosingFromLoupe = false;
        if (showingSelectionPreview) setContentDescription("所选区域的截图预览");
        else if (choosingRegion) setContentDescription("截图预览，拖动选择截图区域");
        else setContentDescription(hasPixel() ? LOUPE_PREVIEW_DESCRIPTION : PIXEL_PREVIEW_DESCRIPTION);
        updateViewport();
        invalidate();
    }

    Bitmap frame() { return frame; }
    boolean hasPixel() { return pixelX >= 0; }
    int pixelX() { return pixelX; }
    int pixelY() { return pixelY; }
    int pixelColor() { return frame.getPixel(pixelX, pixelY); }
    Rect copySelection() { return new Rect(selection); }
    boolean isShowingSelectionPreview() { return showingSelectionPreview; }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        updateViewport();
    }

    private void updateViewport() {
        loupeFrame.setEmpty();
        if (frame == null || getWidth() == 0 || getHeight() == 0) {
            viewport = null;
            return;
        }
        int sourceWidth = showingSelectionPreview ? selection.width() : frame.getWidth();
        int sourceHeight = showingSelectionPreview ? selection.height() : frame.getHeight();
        viewport = new FloatingCaptureViewport(sourceWidth, sourceHeight, getWidth(), getHeight());
        displayRect.set(viewport.left, viewport.top, viewport.right, viewport.bottom);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (viewport == null) return;
        drawing.setStyle(Paint.Style.FILL);
        drawing.setColor(Color.WHITE);
        canvas.drawBitmap(frame, showingSelectionPreview ? selection : null, displayRect, drawing);
        if (showingSelectionPreview) return;
        canvas.save();
        canvas.clipRect(displayRect);
        if (choosingRegion && !selection.isEmpty()) {
            drawSelection(canvas);
        } else if (!choosingRegion && hasPixel()) {
            drawCrosshair(canvas);
        }
        canvas.restore();
        if (!choosingRegion && hasPixel()) drawLoupe(canvas);
    }

    private void drawSelection(Canvas canvas) {
        float left = viewport.viewX(selection.left), top = viewport.viewY(selection.top);
        float right = viewport.viewX(selection.right), bottom = viewport.viewY(selection.bottom);
        drawing.setColor(0x99000000);
        canvas.drawRect(viewport.left, viewport.top, viewport.right, top, drawing);
        canvas.drawRect(viewport.left, bottom, viewport.right, viewport.bottom, drawing);
        canvas.drawRect(viewport.left, top, left, bottom, drawing);
        canvas.drawRect(right, top, viewport.right, bottom, drawing);
        drawing.setStyle(Paint.Style.STROKE);
        drawing.setColor(selectionColor);
        drawing.setStrokeWidth(FloatingUiStyle.dp(getContext(), 2));
        canvas.drawRect(left, top, right, bottom, drawing);
    }

    private void drawCrosshair(Canvas canvas) {
        float x = viewport.viewX(pixelX + .5f), y = viewport.viewY(pixelY + .5f);
        int radius = FloatingUiStyle.dp(getContext(), 8);
        drawing.setStyle(Paint.Style.STROKE);
        drawing.setColor(Color.BLACK);
        drawing.setStrokeWidth(FloatingUiStyle.dp(getContext(), 3));
        canvas.drawCircle(x, y, radius, drawing);
        drawing.setColor(Color.WHITE);
        drawing.setStrokeWidth(FloatingUiStyle.dp(getContext(), 1));
        canvas.drawCircle(x, y, radius, drawing);
        canvas.drawLine(x - radius, y, x + radius, y, drawing);
        canvas.drawLine(x, y - radius, x, y + radius, drawing);
    }

    private void drawLoupe(Canvas canvas) {
        int margin = FloatingUiStyle.dp(getContext(), 8);
        int size = Math.min(FloatingUiStyle.dp(getContext(), 110),
                Math.min(getWidth(), getHeight()) - 2 * margin);
        if (size < FloatingUiStyle.dp(getContext(), 48)) {
            loupeFrame.setEmpty();
            return;
        }
        float x = viewport.viewX(pixelX + .5f) < getWidth() / 2f ? getWidth() - size - margin : margin;
        float y = viewport.viewY(pixelY + .5f) < getHeight() / 2f ? getHeight() - size - margin : margin;
        loupeFrame.set(x, y, x + size, y + size);

        int sourceWidth = Math.min(LOUPE_PIXEL_SIZE, frame.getWidth());
        int sourceHeight = Math.min(LOUPE_PIXEL_SIZE, frame.getHeight());
        int left = Math.max(0, Math.min(pixelX - sourceWidth / 2, frame.getWidth() - sourceWidth));
        int top = Math.max(0, Math.min(pixelY - sourceHeight / 2, frame.getHeight() - sourceHeight));
        loupeSource.set(left, top, left + sourceWidth, top + sourceHeight);
        drawing.setFilterBitmap(false);
        drawing.setStyle(Paint.Style.FILL);
        canvas.drawBitmap(frame, loupeSource, loupeFrame, drawing);
        drawing.setFilterBitmap(true);

        float cellWidth = loupeFrame.width() / sourceWidth;
        float cellHeight = loupeFrame.height() / sourceHeight;
        float cellX = loupeFrame.left + (pixelX - left) * cellWidth;
        float cellY = loupeFrame.top + (pixelY - top) * cellHeight;
        drawing.setStyle(Paint.Style.STROKE);
        drawing.setStrokeWidth(FloatingUiStyle.dp(getContext(), 3));
        drawing.setColor(Color.BLACK);
        canvas.drawRect(loupeFrame, drawing);
        canvas.drawRect(cellX, cellY, cellX + cellWidth, cellY + cellHeight, drawing);
        drawing.setStrokeWidth(FloatingUiStyle.dp(getContext(), 1));
        drawing.setColor(Color.WHITE);
        canvas.drawRect(loupeFrame, drawing);
        canvas.drawRect(cellX, cellY, cellX + cellWidth, cellY + cellHeight, drawing);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || viewport == null || showingSelectionPreview) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!choosingRegion && hasPixel() && loupeFrame.contains(event.getX(), event.getY())) {
                activePointer = event.getPointerId(0);
                choosingFromLoupe = true;
                pixelX = loupeSource.left + Math.min(loupeSource.width() - 1,
                        (int) ((event.getX() - loupeFrame.left) * loupeSource.width() / loupeFrame.width()));
                pixelY = loupeSource.top + Math.min(loupeSource.height() - 1,
                        (int) ((event.getY() - loupeFrame.top) * loupeSource.height() / loupeFrame.height()));
                changed.run();
                invalidate();
                return true;
            }
            if (!viewport.contains(event.getX(), event.getY())) return false;
            activePointer = event.getPointerId(0);
            choosingFromLoupe = false;
            startX = viewport.imageX(event.getX());
            startY = viewport.imageY(event.getY());
            if (choosingRegion) previousSelection.set(selection);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            if (choosingRegion && activePointer >= 0 && !selection.equals(previousSelection)) {
                selection.set(previousSelection);
                changed.run();
                invalidate();
            }
            activePointer = -1;
            choosingFromLoupe = false;
            return true;
        }
        int pointer = event.findPointerIndex(activePointer);
        if (pointer < 0) return false;
        if (!choosingFromLoupe) {
            int x = viewport.imageX(event.getX(pointer)), y = viewport.imageY(event.getY(pointer));
            if (choosingRegion) {
                if (x == startX && y == startY && !previousSelection.isEmpty()) selection.set(previousSelection);
                else selection.set(Math.min(x, startX), Math.min(y, startY),
                        Math.max(x, startX) + 1, Math.max(y, startY) + 1);
            } else {
                if (!hasPixel()) setContentDescription(LOUPE_PREVIEW_DESCRIPTION);
                pixelX = x;
                pixelY = y;
            }
            changed.run();
            invalidate();
        }
        if (action == MotionEvent.ACTION_UP
                || (action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == pointer)) {
            activePointer = -1;
            choosingFromLoupe = false;
            performClick();
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
