package com.jdkshen.aijspro.ui.floating.layoutinspector;

/** Keeps the menu adjacent to the selected node and inside the visible screen. */
final class InspectorNodeMenuPlacement {
    final int top;
    final int height;
    final boolean below;

    private InspectorNodeMenuPlacement(int top, int height, boolean below) {
        this.top = top;
        this.height = height;
        this.below = below;
    }

    static InspectorNodeMenuPlacement fit(int visibleTop, int visibleBottom,
                                          int nodeTop, int nodeBottom, int touchY,
                                          int preferredHeight, int minimumHeight, int gap) {
        int upperEnd = clamp(nodeTop - gap, visibleTop, visibleBottom);
        int lowerStart = clamp(nodeBottom + gap, visibleTop, visibleBottom);
        if (Math.max(upperEnd - visibleTop, visibleBottom - lowerStart) < minimumHeight) {
            // A large parent can occupy the whole screen. Point to the touch within it.
            upperEnd = clamp(touchY - gap, visibleTop, visibleBottom);
            lowerStart = clamp(touchY + gap, visibleTop, visibleBottom);
        }
        int above = upperEnd - visibleTop;
        int below = visibleBottom - lowerStart;
        boolean placeBelow = below >= preferredHeight || (above < preferredHeight && below >= above);
        int height = Math.max(1, Math.min(preferredHeight, placeBelow ? below : above));
        return new InspectorNodeMenuPlacement(
                clamp(placeBelow ? lowerStart : upperEnd - height, visibleTop, visibleBottom - height),
                height, placeBelow);
    }

    static int clamp(int value, int lower, int upper) {
        return Math.max(lower, Math.min(upper, value));
    }
}
