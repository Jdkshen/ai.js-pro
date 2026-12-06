package com.jdkshen.aijspro.ui.floating.layoutinspector;

final class HierarchyPullGesture {
    private HierarchyPullGesture() {}

    static boolean reached(float dx, float dy, int distance, boolean pullsDown) {
        float vertical = pullsDown ? dy : -dy;
        return vertical >= distance && vertical >= 1.25f * Math.abs(dx);
    }
}
