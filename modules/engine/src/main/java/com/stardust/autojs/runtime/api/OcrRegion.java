package com.stardust.autojs.runtime.api;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;

/** Bounds in source pixels. Padding never widens the caller's selection. */
final class OcrRegion {
    final int x, y, width, height;

    OcrRegion(int imageWidth, int imageHeight, int[] region) {
        boolean cropped = region != null && region.length >= 2;
        x = cropped ? Math.max(0, Math.min(region[0], imageWidth - 1)) : 0;
        y = cropped ? Math.max(0, Math.min(region[1], imageHeight - 1)) : 0;
        width = cropped && region.length >= 4
                ? Math.max(1, Math.min(region[2], imageWidth - x)) : imageWidth - x;
        height = cropped && region.length >= 4
                ? Math.max(1, Math.min(region[3], imageHeight - y)) : imageHeight - y;
    }

    // Older PP-OCR components reject 90-degree boxes when their long side exceeds
    // 1.5 times the short edge of the input. Bound the workaround on panoramas.
    int legacyMinSide() {
        int longSide = Math.max(width, height);
        if (longSide > 1536 || longSide * 2 <= Math.min(width, height) * 3) return 0;
        return (longSide * 2 + 2) / 3;
    }

    /** Always returns a separately owned bitmap, including for immutable full images. */
    Bitmap copy(Bitmap source) {
        Bitmap input = Bitmap.createBitmap(source, x, y, width, height);
        if (input == source) input = source.copy(Bitmap.Config.ARGB_8888, false);
        if (input == null) throw new IllegalStateException("无法复制识别图片");
        return input;
    }

    int insetX(int minSide) { return Math.max(0, minSide - width) / 2; }
    int insetY(int minSide) { return Math.max(0, minSide - height) / 2; }

    /** Fill outside the selection with its corner color, never neighboring text. */
    Bitmap padded(Bitmap source, int minSide) {
        Bitmap input = Bitmap.createBitmap(Math.max(width, minSide), Math.max(height, minSide),
                Bitmap.Config.ARGB_8888);
        try {
            input.eraseColor(source.getPixel(x, y));
            int dx = insetX(minSide), dy = insetY(minSide);
            new Canvas(input).drawBitmap(source, new Rect(x, y, x + width, y + height),
                    new Rect(dx, dy, dx + width, dy + height), null);
            return input;
        } catch (Throwable failure) {
            input.recycle();
            throw failure;
        }
    }

    boolean translateAndClip(Rect bounds, int minSide) {
        bounds.offset(x - insetX(minSide), y - insetY(minSide));
        return bounds.intersect(x, y, x + width, y + height);
    }
}
