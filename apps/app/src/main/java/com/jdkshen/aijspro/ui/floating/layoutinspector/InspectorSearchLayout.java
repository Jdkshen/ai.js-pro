package com.jdkshen.aijspro.ui.floating.layoutinspector;

/** Vertical search panel placement in the inspector content's coordinates. */
final class InspectorSearchLayout {
    final boolean compact;
    final int height;
    private final int minTop;
    private final int maxTop;

    private InspectorSearchLayout(boolean compact, int height, int minTop, int maxTop) {
        this.compact = compact;
        this.height = height;
        this.minTop = minTop;
        this.maxTop = maxTop;
    }

    static InspectorSearchLayout fit(int visibleTop, int visibleBottom, int toolbarBottom,
                                     int gap, int rowHeight, int preferredHeight, int minFullHeight) {
        int belowToolbar = Math.max(visibleTop, toolbarBottom + gap);
        int fullHeight = visibleBottom - gap - belowToolbar;
        if (fullHeight >= minFullHeight) {
            int height = Math.max(1, Math.min(preferredHeight, fullHeight));
            return new InspectorSearchLayout(false, height, belowToolbar, visibleBottom - gap - height);
        }

        // Keep the toolbar clear whenever one complete input row fits below it.
        int compactTop = visibleBottom - belowToolbar >= rowHeight ? belowToolbar : visibleTop;
        int height = Math.max(1, Math.min(rowHeight, visibleBottom - compactTop));
        return new InspectorSearchLayout(true, height, compactTop, compactTop);
    }

    float clampY(float anchor) {
        return Math.max(minTop, Math.min(maxTop, anchor));
    }
}
