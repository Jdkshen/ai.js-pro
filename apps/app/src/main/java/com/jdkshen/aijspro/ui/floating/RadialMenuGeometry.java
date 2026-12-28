package com.jdkshen.aijspro.ui.floating;

/** Screen coordinates of a fan around a docked or freely positioned ball. */
final class RadialMenuGeometry {
    final int left;
    final int top;
    final int width;
    final int height;
    final int anchorX;
    final int anchorY;
    final int itemSize;
    final int[] itemX;
    final int[] itemY;

    private RadialMenuGeometry(int left, int top, int width, int height, int anchorX,
                               int anchorY, int itemSize, int[] itemX, int[] itemY) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.itemSize = itemSize;
        this.itemX = itemX;
        this.itemY = itemY;
    }

    /** Compare the free space either side without rounding odd pixel widths. */
    static boolean nearestEdgeIsRight(int screenWidth, int ballWidth, int x) {
        return x >= screenWidth - ballWidth - x;
    }

    static int dockX(int screenWidth, int ballWidth, boolean right, boolean hidden) {
        return right ? screenWidth - ballWidth + (hidden ? ballWidth / 2 : 0)
                : hidden ? -ballWidth / 2 : 0;
    }

    static RadialMenuGeometry fit(int screenWidth, int safeTop, int safeBottom, int ballX,
                                  int ballY, boolean rightward, int itemSize, float preferredRadius,
                                  double arc, int itemCount) {
        int size = Math.max(1, Math.min(itemSize, Math.min(screenWidth, safeBottom - safeTop)));
        double half = size / 2.0;
        double room = rightward ? screenWidth - ballX : ballX;
        double maxRadius = Math.max(1, room - half);
        double radius = Math.max(1, Math.min(preferredRadius, maxRadius));
        double low;
        double high;
        double spacing;
        while (true) {
            low = Math.max(-arc / 2, Math.asin(unitClamp((safeTop + half - ballY) / radius)));
            high = Math.min(arc / 2, Math.asin(unitClamp((safeBottom - half - ballY) / radius)));
            double step = Math.max(0, high - low) / Math.max(1, itemCount - 1);
            spacing = 2 * radius * Math.sin(step / 2);
            if (spacing >= size || radius >= maxRadius || itemCount <= 1) break;
            radius = Math.min(maxRadius, radius * 1.16 + 1);
        }
        if (itemCount > 1) size = Math.max(1, Math.min(size, (int) spacing));

        int[] centersX = new int[itemCount];
        int[] centersY = new int[itemCount];
        int left = ballX;
        int right = ballX + 1;
        int top = ballY;
        int bottom = ballY + 1;
        for (int i = 0; i < itemCount; i++) {
            double angle = itemCount <= 1 ? (low + high) / 2 : low + i * (high - low) / (itemCount - 1);
            int x = (int) Math.round(ballX + (rightward ? 1 : -1) * radius * Math.cos(angle));
            int y = (int) Math.round(ballY + radius * Math.sin(angle));
            centersX[i] = Math.max(0, Math.min(screenWidth - size, x - size / 2));
            centersY[i] = Math.max(safeTop, Math.min(safeBottom - size, y - size / 2));
            left = Math.min(left, centersX[i]);
            top = Math.min(top, centersY[i]);
            right = Math.max(right, centersX[i] + size);
            bottom = Math.max(bottom, centersY[i] + size);
        }
        for (int i = 0; i < itemCount; i++) {
            centersX[i] -= left;
            centersY[i] -= top;
        }
        return new RadialMenuGeometry(left, top, right - left, bottom - top,
                ballX - left, ballY - top, size, centersX, centersY);
    }

    private static double unitClamp(double value) {
        return Math.max(-1, Math.min(1, value));
    }
}
