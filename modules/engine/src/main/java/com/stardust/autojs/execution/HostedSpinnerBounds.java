package com.stardust.autojs.execution;

/** Local, unscaled page coordinates for a Spinner dropdown. */
final class HostedSpinnerBounds {
    final int left, width, minY, maxY, below, above, maxHeight;

    HostedSpinnerBounds(int pageW, int pageH, int inset, int anchorLeft, int anchorTop,
                        int anchorRight, int anchorBottom, boolean rtl, int desiredWidth,
                        int offsetX, int offsetY, int heightCap) {
        int mx = Math.min(inset, pageW / 8);
        minY = Math.min(inset, pageH / 8);
        maxY = pageH - minY;
        width = Math.min(desiredWidth, pageW - 2 * mx);
        int start = rtl ? anchorRight - width - offsetX : anchorLeft + offsetX;
        left = Math.max(mx, Math.min(start, pageW - mx - width));
        above = Math.max(minY, Math.min(maxY, anchorTop + offsetY));
        below = Math.max(minY, Math.min(maxY, anchorBottom + offsetY));
        int available = Math.max(above - minY, maxY - below);
        // A very tall anchor can occupy the entire panel. Keep choices usable
        // by covering part of the anchor instead of clipping the only row.
        maxHeight = Math.min(heightCap, available < 8 * inset ? maxY - minY : available);
    }

    int top(int height) {
        if (below + height <= maxY) return below;
        if (above - height >= minY) return above - height;
        return Math.max(minY, maxY - height);
    }
}
