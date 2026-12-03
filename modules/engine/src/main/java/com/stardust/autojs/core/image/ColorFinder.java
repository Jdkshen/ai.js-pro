package com.stardust.autojs.core.image;

import android.os.Build;
import androidx.annotation.RequiresApi;

import com.stardust.util.ScreenMetrics;

import org.opencv.core.Point;
import org.opencv.core.Rect;

/**
 * Created by Stardust on 2017/5/18.
 */

@RequiresApi(api = Build.VERSION_CODES.KITKAT)
public class ColorFinder {

    private ScreenMetrics mScreenMetrics;

    public ColorFinder(ScreenMetrics screenMetrics) {
        mScreenMetrics = screenMetrics;
    }

    public Point findColorEquals(ImageWrapper imageWrapper, int color) {
        return findColorEquals(imageWrapper, color, null);
    }

    public Point findColorEquals(ImageWrapper imageWrapper, int color, Rect region) {
        return findColor(imageWrapper, color, 0, region);
    }

    public Point findColor(ImageWrapper imageWrapper, int color, int threshold) {
        return findColor(imageWrapper, color, threshold, null);
    }

    public Point findColor(ImageWrapper image, int color, int threshold, Rect rect) {
        return findMultiColors(image, color, threshold, rect, new int[0]);
    }

    public Point[] findAllPointsForColor(ImageWrapper image, int color, int threshold, Rect rect) {
        java.util.List<Point> points = ImageColorScan.findColors(image, color, threshold, rect, this);
        return points.toArray(new Point[0]);
    }

    /**
     * PDF §2.18.2 `images.detectsMultiColors(img, x, y, firstColor, colors, options)`：
     * 只判断「指定点开始的那一组颜色」是否成立，不做全图搜索。
     *
     * @param points 展平成 [x, y, color, …] 的相对偏移与颜色
     */
    public boolean detectsMultiColors(ImageWrapper image, int x, int y, int firstColor,
                                      int threshold, int[] points) {
        if (x < 0 || y < 0 || x >= image.getWidth() || y >= image.getHeight()) return false;
        return ImageColorScan.findMultiColorsPacked(image, firstColor, threshold,
                new Rect(x, y, 1, 1), points, 1).length != 0;
    }

    public Point findMultiColors(ImageWrapper image, int firstColor, int threshold, Rect rect, int[] points) {
        int[] match = ImageColorScan.findMultiColorsPacked(image, firstColor, threshold, rect, points, 1);
        if (match.length == 0) return null;
        Point point = new Point(match[0], match[1]);
        if (rect != null) scalePoint(point);
        return point;
    }

    void scalePoint(Point point) {
        if (mScreenMetrics != null) {
            point.x = mScreenMetrics.scaleX((int) point.x);
            point.y = mScreenMetrics.scaleY((int) point.y);
        }
    }

}
