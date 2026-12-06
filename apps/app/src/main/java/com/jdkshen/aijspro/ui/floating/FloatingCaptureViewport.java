package com.jdkshen.aijspro.ui.floating;

/** Coordinate conversion for a full-resolution capture fitted into its preview. */
final class FloatingCaptureViewport {
    final float left;
    final float top;
    final float right;
    final float bottom;
    private final float scale;
    private final int width;
    private final int height;

    FloatingCaptureViewport(int frameWidth, int frameHeight, int viewWidth, int viewHeight) {
        width = frameWidth;
        height = frameHeight;
        scale = Math.min((float) viewWidth / width, (float) viewHeight / height);
        left = (viewWidth - width * scale) / 2;
        top = (viewHeight - height * scale) / 2;
        right = left + width * scale;
        bottom = top + height * scale;
    }

    boolean contains(float x, float y) {
        return x >= left && x <= right && y >= top && y <= bottom;
    }

    int imageX(float x) {
        return Math.max(0, Math.min(width - 1, (int) ((x - left) / scale)));
    }

    int imageY(float y) {
        return Math.max(0, Math.min(height - 1, (int) ((y - top) / scale)));
    }

    float viewX(float x) { return left + x * scale; }

    float viewY(float y) { return top + y * scale; }
}
