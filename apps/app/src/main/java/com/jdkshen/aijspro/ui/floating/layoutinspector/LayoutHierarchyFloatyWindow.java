package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.FrameLayout;
import com.stardust.view.accessibility.NodeInfo;
import java.util.concurrent.Future;

public class LayoutHierarchyFloatyWindow extends InspectorFloatyWindow {
    private LayoutHierarchyView tree;
    private HorizontalScrollView scroll;
    private Future<?> widthTask;
    private long widthGeneration;
    public LayoutHierarchyFloatyWindow(NodeInfo root) { super(root, true); }
    LayoutHierarchyFloatyWindow(InspectorSession session) { super(session, true); }
    @Override View createInspectorView() {
        tree = new LayoutHierarchyView(context);
        tree.setBackgroundColor(palette.surfacePrimary);
        tree.setShowClickedNodeBounds(true);
        tree.setClickedColor(palette.accentMuted);
        tree.getBoundsPaint().setStrokeWidth(3);
        tree.getBoundsPaint().setColor(palette.accent);
        tree.setOnNodeSelectedListener(this::selectionChanged);
        tree.setOnItemLongClickListener((view, node) -> {
            tree.setSelectedNode(node);
            selectedByTouch(node, view);
        });
        scroll = new HorizontalScrollView(context);
        scroll.setFillViewport(true);
        // Show the first frame at viewport width; wide rows are measured off the UI thread.
        int width = context.getResources().getDisplayMetrics().widthPixels;
        tree.setMinimumWidth(width);
        tree.setViewportWidth(width);
        tree.setOnWidthMeasurementRequested(this::measureTreeWidth);
        scroll.addView(tree, new FrameLayout.LayoutParams(width, -1));
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> tree.invalidate());
        scroll.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)
                -> tree.setViewportWidth(right - left));
        return scroll;
    }

    private void measureTreeWidth(LayoutHierarchyView.TreeWidthSpec spec) {
        final long generation = ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        int cached = tree.cachedTreeWidth(spec);
        if (cached > 0) {
            // This callback may originate in onMeasure; defer layout changes to the next turn.
            postInspectorUi(() -> {
                if (generation == widthGeneration && tree.isCurrentWidthSpec(spec)) applyTreeWidth(cached);
            });
            return;
        }
        widthTask = submitInspectorIo(() -> {
            int measured = spec.measure();
            if (measured < 0 || Thread.currentThread().isInterrupted()) return;
            postInspectorUi(() -> {
                if (generation != widthGeneration || !tree.cacheTreeWidth(spec, measured)) return;
                applyTreeWidth(measured);
            });
        });
    }

    private void applyTreeWidth(int width) {
        tree.setMinimumWidth(width);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) tree.getLayoutParams();
        if (params.width == width) return;
        params.width = width;
        tree.setLayoutParams(params);
    }
    @Override void renderRoot() {
        ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        int viewport = scroll.getWidth() > 0 ? scroll.getWidth()
                : context.getResources().getDisplayMetrics().widthPixels;
        tree.setViewportWidth(viewport);
        applyTreeWidth(viewport);
        tree.setRootNode(session.root); if (session.selected != null) tree.setSelectedNode(session.selected);
    }
    @Override void renderSelection(NodeInfo node) { tree.setSelectedNode(node); }

    @Override public void close() {
        ++widthGeneration;
        if (widthTask != null) widthTask.cancel(true);
        if (tree != null) tree.setOnWidthMeasurementRequested(null);
        super.close();
    }
}
