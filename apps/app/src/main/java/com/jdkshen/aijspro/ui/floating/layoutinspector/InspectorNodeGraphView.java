package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;

import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;

import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.view.accessibility.NodeInfo;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Displays a captured node tree as movable cards without modifying the snapshot. */
final class InspectorNodeGraphView extends View {
    private static final float CARD_WIDTH = 190;
    private static final float CARD_HEIGHT = 64;
    private static final float TOGGLE_WIDTH = 44;
    private static final float MARGIN = 12;
    private static final float MIN_ZOOM = 0.25f;
    private static final float MAX_ZOOM = 2f;

    private final InspectorNodeGraph<NodeInfo> graph;
    private final AppThemePalette palette;
    private final int selectedBackground;
    private final int selectedTitleColor;
    private final int selectedDetailColor;
    private final float density;
    private final float slop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint detailPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path edge = new Path();
    private final RectF graphBounds = new RectF();
    private final CardAccessibility accessibility;
    private final ScaleGestureDetector scaleDetector;

    private NodeInfo root;
    private Consumer<NodeInfo> nodeClick;
    private BiConsumer<NodeInfo, Rect> nodeLongClick;
    private Runnable onZoomChanged;
    private float zoom = 1f;
    private float panX;
    private float panY;
    private boolean frameRootOnLayout;
    private boolean fitWidthOnLayout;
    private boolean revealAfterLayout;
    private InspectorNodeGraph.Card<NodeInfo> raised;

    private InspectorNodeGraph.Card<NodeInfo> pressed;
    private float downX;
    private float downY;
    private float fromX;
    private float fromY;
    private boolean togglePressed;
    private boolean moved;
    private boolean consumed;
    private final Runnable longPress = this::performNodeLongPress;

    InspectorNodeGraphView(Context context, InspectorNodeGraph<NodeInfo> graph) {
        super(context);
        this.graph = graph;
        palette = FloatingUiStyle.palette(context);
        selectedBackground = ColorUtils.compositeColors(
                palette.accentMuted, palette.surfaceElevated | 0xff000000);
        selectedTitleColor = FloatingUiStyle.textAccent(palette.accent, selectedBackground);
        selectedDetailColor = FloatingUiStyle.textAccent(palette.textSecondary, selectedBackground);
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop() / density;
        float textScale = getResources().getDisplayMetrics().scaledDensity / density;
        titlePaint.setTextSize(14 * textScale);
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        detailPaint.setTextSize(12 * textScale);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        accessibility = new CardAccessibility();
        ViewCompat.setAccessibilityDelegate(this, accessibility);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private float previousFocusX;
            private float previousFocusY;

            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                previousFocusX = detector.getFocusX() / density;
                previousFocusY = detector.getFocusY() / density;
                return !graphBounds.isEmpty();
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float focusX = detector.getFocusX() / density;
                float focusY = detector.getFocusY() / density;
                zoomAt(detector.getScaleFactor(), previousFocusX, previousFocusY, focusX, focusY);
                previousFocusX = focusX;
                previousFocusY = focusY;
                postInvalidateOnAnimation();
                return true;
            }
        });
        scaleDetector.setQuickScaleEnabled(false);
        if (Build.VERSION.SDK_INT >= 23) scaleDetector.setStylusScaleEnabled(false);
    }

    void setSnapshot(NodeInfo root, NodeInfo selected) {
        if (this.root != root) {
            this.root = root;
            resetViewport(true);
        }
        graph.setRoot(root, selected);
        refreshGeometry(true);
    }

    void setFilter(InspectorHierarchyFilter<NodeInfo> filter) {
        graph.setFilter(filter);
        refreshGeometry(true);
    }

    void setSelection(NodeInfo selected) {
        if (graph.selection() == selected) return;
        graph.select(selected);
        refreshGeometry(true);
    }

    void resetPositions() {
        graph.resetPositions();
        resetViewport(false);
        refreshGeometry(true);
    }

    private void resetViewport(boolean fitWidth) {
        float previousZoom = zoom;
        zoom = 1f;
        panX = panY = 0;
        frameRootOnLayout = true;
        fitWidthOnLayout = fitWidth;
        raised = null;
        notifyZoomChanged(previousZoom);
    }

    void zoomBy(float factor) {
        float centerX = getWidth() / (2 * density);
        float centerY = getHeight() / (2 * density);
        zoomAt(factor, centerX, centerY, centerX, centerY);
        finishDrawing();
    }

    void setOnZoomChanged(Runnable listener) {
        onZoomChanged = listener;
    }

    int getZoomPercent() {
        return Math.round(zoom * 100);
    }

    boolean canZoomIn() {
        return zoom < MAX_ZOOM;
    }

    boolean canZoomOut() {
        return zoom > MIN_ZOOM;
    }

    private void zoomAt(float factor, float fromX, float fromY, float toX, float toY) {
        if (!(factor > 0) || Float.isInfinite(factor)) return;
        float previousZoom = zoom;
        zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * factor));
        float ratio = zoom / previousZoom;
        // Keep the graph point beneath the gesture center as the fingers move.
        panX = toX - (fromX - panX) * ratio;
        panY = toY - (fromY - panY) * ratio;
        clampPan();
        notifyZoomChanged(previousZoom);
    }

    private void notifyZoomChanged(float previousZoom) {
        if (zoom != previousZoom && onZoomChanged != null) onZoomChanged.run();
    }

    void setOnNodeClick(Consumer<NodeInfo> callback) {
        nodeClick = callback;
    }

    void setOnNodeLongClick(BiConsumer<NodeInfo, Rect> callback) {
        nodeLongClick = callback;
    }

    private void refreshGeometry(boolean revealSelection) {
        updateGraphBounds();
        if (frameRootOnLayout && getWidth() > 0 && getHeight() > 0) frameRoot();
        if (revealSelection) {
            if (getWidth() > 0 && getHeight() > 0) revealSelection();
            else revealAfterLayout = true;
        }
        clampPan();
        finishDrawing();
    }

    private void frameRoot() {
        frameRootOnLayout = false;
        InspectorNodeGraph.Card<NodeInfo> rootCard = graph.card(root);
        if (rootCard == null || !rootCard.visible()) return;
        float viewportWidth = getWidth() / density;
        float availableWidth = viewportWidth - 2 * MARGIN;
        if (fitWidthOnLayout && graphBounds.width() > availableWidth) {
            float previousZoom = zoom;
            zoom = Math.max(MIN_ZOOM, availableWidth / graphBounds.width());
            notifyZoomChanged(previousZoom);
        }
        float left = graphBounds.width() * zoom <= availableWidth ? graphBounds.left : rootCard.x();
        panX = MARGIN - left * zoom;
        panY = MARGIN - graphBounds.top * zoom;
        clampPan();
    }

    private void updateGraphBounds() {
        graphBounds.setEmpty();
        for (InspectorNodeGraph.Card<NodeInfo> card : graph.cards()) {
            graphBounds.union(card.x(), card.y(), card.x() + CARD_WIDTH, card.y() + CARD_HEIGHT);
        }
    }

    private void revealSelection() {
        InspectorNodeGraph.Card<NodeInfo> selected = graph.card(graph.selection());
        if (selected == null || !selected.visible() || isVisible(selected)) return;
        panX = getWidth() / (2 * density) - (selected.x() + CARD_WIDTH / 2) * zoom;
        panY = getHeight() / (2 * density) - (selected.y() + CARD_HEIGHT / 2) * zoom;
    }

    private void clampPan() {
        if (graphBounds.isEmpty() || getWidth() == 0 || getHeight() == 0) return;
        panX = clampBetween(panX, MARGIN - graphBounds.left * zoom,
                getWidth() / density - MARGIN - graphBounds.right * zoom);
        panY = clampBetween(panY, MARGIN - graphBounds.top * zoom,
                getHeight() / density - MARGIN - graphBounds.bottom * zoom);
    }

    private static float clampBetween(float value, float one, float other) {
        return Math.max(Math.min(one, other), Math.min(Math.max(one, other), value));
    }

    private void finishDrawing() {
        invalidate();
        accessibility.invalidateRoot();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (frameRootOnLayout && width > 0 && height > 0) frameRoot();
        if (revealAfterLayout) {
            revealAfterLayout = false;
            revealSelection();
        }
        clampPan();
        finishDrawing();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int layer = canvas.save();
        canvas.scale(density, density);
        List<InspectorNodeGraph.Card<NodeInfo>> cards = graph.cards();
        if (cards.isEmpty()) {
            detailPaint.setColor(palette.textSecondary);
            canvas.drawText("没有匹配的节点", MARGIN, 26, detailPaint);
            canvas.restoreToCount(layer);
            return;
        }

        canvas.translate(panX, panY);
        canvas.scale(zoom, zoom);
        for (InspectorNodeGraph.Card<NodeInfo> card : cards) {
            if (card.parent != null && isLinkVisible(card.parent, card)) drawLink(canvas, card.parent, card);
        }
        for (InspectorNodeGraph.Card<NodeInfo> card : cards) {
            if (card != raised && isVisible(card)) drawCard(canvas, card);
        }
        if (raised != null && raised.visible() && isVisible(raised)) drawCard(canvas, raised);
        canvas.restoreToCount(layer);
    }

    private boolean isLinkVisible(InspectorNodeGraph.Card<NodeInfo> parent,
                                  InspectorNodeGraph.Card<NodeInfo> child) {
        return intersectsView(Math.min(parent.x(), child.x()), Math.min(parent.y(), child.y()),
                Math.max(parent.x(), child.x()) + CARD_WIDTH, Math.max(parent.y(), child.y()) + CARD_HEIGHT);
    }

    private void drawLink(Canvas canvas, InspectorNodeGraph.Card<NodeInfo> parent,
                          InspectorNodeGraph.Card<NodeInfo> child) {
        float fromX = parent.x() + CARD_WIDTH / 2;
        float fromY = parent.y() + CARD_HEIGHT / 2;
        float toX = child.x() + CARD_WIDTH / 2;
        float toY = child.y() + CARD_HEIGHT / 2;
        edge.reset();
        float deltaX = Math.abs(toX - fromX);
        float deltaY = Math.abs(toY - fromY);
        if (deltaX >= CARD_WIDTH || (deltaY < CARD_HEIGHT && deltaX > deltaY)) {
            float side = toX >= fromX ? CARD_WIDTH / 2 : -CARD_WIDTH / 2;
            fromX += side;
            toX -= side;
            float middle = (fromX + toX) / 2;
            edge.moveTo(fromX, fromY);
            edge.cubicTo(middle, fromY, middle, toY, toX, toY);
        } else {
            float side = toY >= fromY ? CARD_HEIGHT / 2 : -CARD_HEIGHT / 2;
            fromY += side;
            toY -= side;
            float middle = (fromY + toY) / 2;
            edge.moveTo(fromX, fromY);
            edge.cubicTo(fromX, middle, toX, middle, toX, toY);
        }
        int opacity = parent.node == graph.selection() || child.node == graph.selection() ? 255 : 146;
        paint.setColor(ColorUtils.setAlphaComponent(palette.accent, opacity));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        canvas.drawPath(edge, paint);
    }

    private void drawCard(Canvas canvas, InspectorNodeGraph.Card<NodeInfo> card) {
        float left = card.x();
        float top = card.y();
        boolean selected = card.node == graph.selection();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(selected ? selectedBackground : palette.surfaceElevated);
        canvas.drawRoundRect(left, top, left + CARD_WIDTH, top + CARD_HEIGHT, 12, 12, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(selected ? 1.5f : 1f);
        paint.setColor(selected ? palette.accent : palette.divider);
        canvas.drawRoundRect(left, top, left + CARD_WIDTH, top + CARD_HEIGHT, 12, 12, paint);
        paint.setStyle(Paint.Style.FILL);

        float textWidth = CARD_WIDTH - 24 - (card.hasChildren() ? TOGGLE_WIDTH - 6 : 0);
        String name = nodeClass(card.node);
        if (titlePaint.measureText(name) > textWidth) name = name.substring(name.lastIndexOf('.') + 1);
        titlePaint.setColor(selected ? selectedTitleColor : palette.textPrimary);
        drawText(canvas, name, left + 12, top + 26, textWidth, titlePaint);
        detailPaint.setColor(selected ? selectedDetailColor : palette.textSecondary);
        String detail = nodeSummary(card.node);
        if (detail.isEmpty()) detail = "第 " + card.depth + " 层";
        drawText(canvas, detail, left + 12, top + 46, textWidth, detailPaint);

        if (card.hasChildren()) drawToggle(canvas, left + CARD_WIDTH - TOGGLE_WIDTH / 2,
                top + CARD_HEIGHT / 2, card.expanded());
    }

    private static void drawText(Canvas canvas, String value, float x, float baseline, float width, TextPaint text) {
        CharSequence fitted = TextUtils.ellipsize(value, text, width, TextUtils.TruncateAt.END);
        canvas.drawText(fitted.toString(), x, baseline, text);
    }

    private void drawToggle(Canvas canvas, float centerX, float centerY, boolean expanded) {
        paint.setColor(palette.surfaceSecondary);
        canvas.drawCircle(centerX, centerY, 13, paint);
        paint.setColor(palette.iconPrimary);
        paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(centerX - 4, centerY, centerX + 4, centerY, paint);
        if (!expanded) canvas.drawLine(centerX, centerY - 4, centerX, centerY + 4, paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    private boolean isVisible(InspectorNodeGraph.Card<NodeInfo> card) {
        return intersectsView(card.x(), card.y(), card.x() + CARD_WIDTH, card.y() + CARD_HEIGHT);
    }

    private boolean intersectsView(float left, float top, float right, float bottom) {
        return right * zoom + panX > 0 && left * zoom + panX < getWidth() / density
                && bottom * zoom + panY > 0 && top * zoom + panY < getHeight() / density;
    }

    private InspectorNodeGraph.Card<NodeInfo> cardAt(float x, float y) {
        x = (x - panX) / zoom;
        y = (y - panY) / zoom;
        if (raised != null && raised.visible() && contains(raised, x, y)) return raised;
        List<InspectorNodeGraph.Card<NodeInfo>> cards = graph.cards();
        for (int i = cards.size() - 1; i >= 0; i--) {
            InspectorNodeGraph.Card<NodeInfo> candidate = cards.get(i);
            if (contains(candidate, x, y)) return candidate;
        }
        return null;
    }

    private boolean contains(InspectorNodeGraph.Card<NodeInfo> card, float x, float y) {
        return x >= card.x() && x < card.x() + CARD_WIDTH
                && y >= card.y() && y < card.y() + CARD_HEIGHT;
    }

    private boolean isToggle(InspectorNodeGraph.Card<NodeInfo> card, float x) {
        return card.hasChildren() && (x - panX) / zoom >= card.x() + CARD_WIDTH - TOGGLE_WIDTH;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        float x = event.getX() / density;
        float y = event.getY() / density;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                pressed = cardAt(x, y);
                fromX = pressed == null ? panX : pressed.x();
                fromY = pressed == null ? panY : pressed.y();
                togglePressed = pressed != null && isToggle(pressed, x);
                moved = consumed = false;
                if (pressed != null && !togglePressed) postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!consumed) dragTo(x, y);
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (!consumed && !moved && pressed != null && pressed == cardAt(x, y)) {
                    performClick();
                    if (togglePressed && isToggle(pressed, x)) toggleCard(pressed);
                    else if (!togglePressed) activateCard(pressed);
                }
                endGesture();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                if (moved && pressed != null && !togglePressed) updateGraphBounds();
                consumed = true;
                return true;
            case MotionEvent.ACTION_CANCEL:
                endGesture();
                return true;
            default:
                return true;
        }
    }

    private void dragTo(float x, float y) {
        float dx = x - downX;
        float dy = y - downY;
        if (!moved && dx * dx + dy * dy < slop * slop) return;
        moved = true;
        removeCallbacks(longPress);
        if (pressed == null) {
            panX = fromX + dx;
            panY = fromY + dy;
            clampPan();
        } else if (!togglePressed) {
            raised = pressed;
            float cardX = clampBetween(fromX + dx / zoom, (MARGIN - panX) / zoom - CARD_WIDTH,
                    (getWidth() / density - MARGIN - panX) / zoom);
            float cardY = clampBetween(fromY + dy / zoom, (MARGIN - panY) / zoom - CARD_HEIGHT,
                    (getHeight() / density - MARGIN - panY) / zoom);
            graph.move(pressed, cardX, cardY);
        }
        postInvalidateOnAnimation();
    }

    private void endGesture() {
        removeCallbacks(longPress);
        if (moved && pressed != null && !togglePressed) updateGraphBounds();
        pressed = null;
        finishDrawing();
    }

    private void performNodeLongPress() {
        if (pressed == null || moved || consumed || nodeLongClick == null) return;
        consumed = true;
        openCardMenu(pressed);
    }

    private void activateCard(InspectorNodeGraph.Card<NodeInfo> card) {
        setSelection(card.node);
        if (nodeClick != null) nodeClick.accept(card.node);
    }

    private void openCardMenu(InspectorNodeGraph.Card<NodeInfo> card) {
        if (nodeLongClick == null) return;
        Rect bounds = new Rect();
        if (!visibleBounds(card, false, bounds)) return;
        int[] origin = new int[2];
        getLocationOnScreen(origin);
        bounds.offset(origin[0], origin[1]);
        setSelection(card.node);
        nodeLongClick.accept(card.node, bounds);
    }

    private void toggleCard(InspectorNodeGraph.Card<NodeInfo> card) {
        graph.toggle(card);
        refreshGeometry(false);
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public boolean dispatchHoverEvent(MotionEvent event) {
        return accessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return accessibility.dispatchKeyEvent(event) || super.dispatchKeyEvent(event);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        int direction = action == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD ? -1
                : action == AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD ? 1 : 0;
        if (direction == 0 || graphBounds.height() * zoom <= getHeight() / density) {
            return super.performAccessibilityAction(action, arguments);
        }
        float before = panY;
        panY += .75f * direction * getHeight() / density;
        clampPan();
        if (before == panY) return false;
        finishDrawing();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(longPress);
        pressed = null;
        super.onDetachedFromWindow();
    }

    private boolean visibleBounds(InspectorNodeGraph.Card<NodeInfo> card, boolean toggle, Rect result) {
        float left = card.x() + (toggle ? CARD_WIDTH - TOGGLE_WIDTH : 0);
        float top = card.y() * zoom + panY;
        left = left * zoom + panX;
        result.set(Math.round(left * density), Math.round(top * density),
                Math.round(((card.x() + CARD_WIDTH) * zoom + panX) * density),
                Math.round((top + CARD_HEIGHT * zoom) * density));
        return result.intersect(0, 0, getWidth(), getHeight());
    }

    private static String nodeClass(NodeInfo node) {
        String name = node.getClassName();
        return TextUtils.isEmpty(name) ? "控件" : name;
    }

    private static String nodeSummary(NodeInfo node) {
        String value = node.getText();
        if (TextUtils.isEmpty(value)) value = node.getDesc();
        if (TextUtils.isEmpty(value)) value = node.getId();
        if (TextUtils.isEmpty(value)) return "";
        return value.substring(0, Math.min(200, value.length())).replace('\n', ' ').replace('\r', ' ');
    }

    private final class CardAccessibility extends ExploreByTouchHelper {
        private CardAccessibility() {
            super(InspectorNodeGraphView.this);
        }

        @Override protected int getVirtualViewAt(float x, float y) {
            InspectorNodeGraph.Card<NodeInfo> card = cardAt(x / density, y / density);
            return card == null ? INVALID_ID : card.id * 2 + (isToggle(card, x / density) ? 1 : 0);
        }

        @Override protected void getVisibleVirtualViews(List<Integer> virtualViewIds) {
            Rect bounds = new Rect();
            for (InspectorNodeGraph.Card<NodeInfo> card : graph.cards()) {
                if (visibleBounds(card, false, bounds)) {
                    virtualViewIds.add(card.id * 2);
                    if (card.hasChildren() && visibleBounds(card, true, bounds)) virtualViewIds.add(card.id * 2 + 1);
                }
            }
        }

        @Override protected void onPopulateNodeForHost(AccessibilityNodeInfoCompat info) {
            if (graphBounds.height() * zoom > getHeight() / density) {
                info.setScrollable(true);
                info.addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD);
                info.addAction(AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD);
            }
        }

        @Override protected void onPopulateNodeForVirtualView(int virtualId, AccessibilityNodeInfoCompat info) {
            InspectorNodeGraph.Card<NodeInfo> card = graph.cardById(virtualId / 2);
            boolean toggle = virtualId % 2 != 0;
            Rect bounds = new Rect();
            if (card == null || !card.visible() || !visibleBounds(card, toggle, bounds)) {
                info.setContentDescription("节点卡片");
                info.setBoundsInParent(new Rect());
                return;
            }
            info.setBoundsInParent(bounds);
            String name = nodeClass(card.node);
            String summary = nodeSummary(card.node);
            info.setContentDescription(toggle ? (card.expanded() ? "收起子节点 " : "展开子节点 ") + name
                    : "节点卡片 " + name + (summary.isEmpty() ? "" : "，" + summary));
            info.setClassName(Button.class.getName());
            info.setClickable(true);
            info.setFocusable(true);
            info.setSelected(!toggle && card.node == graph.selection());
            info.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK);
            if (!toggle && nodeLongClick != null) {
                info.setLongClickable(true);
                info.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK);
            }
        }

        @Override protected boolean onPerformActionForVirtualView(int virtualId, int action, Bundle arguments) {
            InspectorNodeGraph.Card<NodeInfo> card = graph.cardById(virtualId / 2);
            if (card == null || !card.visible()) return false;
            boolean toggle = virtualId % 2 != 0;
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                if (toggle) toggleCard(card);
                else activateCard(card);
                return true;
            }
            if (!toggle && action == AccessibilityNodeInfoCompat.ACTION_LONG_CLICK && nodeLongClick != null) {
                openCardMenu(card);
                return true;
            }
            return false;
        }
    }
}
