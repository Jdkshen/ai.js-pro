package com.stardust.autojs.core.image;

import android.graphics.Bitmap;

import org.opencv.core.Point;
import org.opencv.core.Rect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * images.findColors 的唯一实现（task-141 / 报告 §3 P0-2-4）。
 *
 * <p>报告 §2.5 指出：「findMultiColors 只返回首个 Point，没有『多点全部结果』接口」；
 * §3 P0-2-4 要求「补 findColors（返回全部命中点数组）—— 现在两个引擎都没有」。
 *
 * <p>本类提供的是<b>单一 Java 实现</b>：三引擎的 images.findColors 都应指向它
 * （Rhino 直接调 Images 的同名包装；QuickJS 由 native 侧调；
 * Node24 由 imageModule.findColors 调），因此三引擎语义/默认值/越界行为天然一致。
 *
 * <p>为什么不在每个引擎里各写一份：报告 §2.3 的 7 + 14 项漂移就是这么来的。
 *
 * <p>语义（与既有 API 的关系）：
 * <ul>
 *   <li>findColors(img, color[, options]) = 全命中点数组，等价于
 *       findAllPointsForColor 的统一形态；未命中返回<b>空数组</b>（不是 null，避免脚本踩空）；</li>
 *   <li>区域命中点按 {@link ColorFinder} 既有约定换算（rect 非空时加偏移并按屏幕度量缩放），
 *       与 findAllPointsForColor(img, color, options) 逐点一致；</li>
 *   <li><b>不</b>替代多色全命中：那需要 native 一次扫完（报告 P1-1
 *       nativeFindMultiColorsAllByBuffer），本类不假装能做。</li>
 * </ul>
 */
public final class ImageColorScan {

    /** 与 __images__.js 的 defaultColorThreshold 一致（报告 §2.3 / Rhino 现状）。 */
    public static final int DEFAULT_THRESHOLD = 4;

    private ImageColorScan() {
    }

    /** 全图找全部命中点，默认阈值 4。 */
    public static List<Point> findColors(ImageWrapper image, int color) {
        return findColors(image, color, DEFAULT_THRESHOLD, null, null);
    }

    /** 全图找全部命中点。 */
    public static List<Point> findColors(ImageWrapper image, int color, int threshold) {
        return findColors(image, color, threshold, null, null);
    }

    /** 区域内找全部命中点，默认阈值 4。传 region == null 等价全图。 */
    public static List<Point> findColors(ImageWrapper image, int color, Rect region) {
        return findColors(image, color, DEFAULT_THRESHOLD, region, null);
    }

    /**
     * 区域内找全部命中点（完整签名，三引擎应统一走这个）。
     *
     * @param image     图片（ImageWrapper）
     * @param color     ARGB 颜色
     * @param threshold 颜色容差 0..255（&lt;0 按 0，&gt;255 按 255，不抛）
     * @param region    区域，null 表示全图；非空时命中点会加区域偏移（并沿用 ColorFinder 的度量换算）
     * @param finder    可选的 images.colorFinder；非空 ROI 时用于保持脚本端 ScreenMetrics 坐标。
     *                  不传时返回绝对图像坐标，区域偏移始终由共享扫描器计算。
     * @return 全部命中点（新列表；可能是空列表，<b>不会是 null</b>）
     */
    public static List<Point> findColors(ImageWrapper image, int color, int threshold, Rect region, ColorFinder finder) {
        if (image == null) {
            throw new IllegalArgumentException("findColors: image 不能为 null");
        }
        int safeThreshold = clampThreshold(threshold);
        Rect effectiveRegion = region == null ? null : normalizeRegion(image, region);
        int[] packed = findMultiColorsPacked(image, color, safeThreshold, effectiveRegion, new int[0], Integer.MAX_VALUE / 2);
        List<Point> points = new ArrayList<Point>(packed.length / 2);
        for (int i = 0; i < packed.length; i += 2) {
            Point point = new Point(packed[i], packed[i + 1]);
            if (effectiveRegion != null && finder != null) finder.scalePoint(point);
            points.add(point);
        }
        return points;
    }

    /**
     * 扁平形态 [x0, y0, x1, y1, …]：给 QuickJS/Node24 这类「不想为每个点分配 JS 对象」的引擎用
     * （QuickJS 的 findAllPointsForColor 就是 int 对数组，这里保持同一形状）。
     */
    public static int[] findColorsPacked(ImageWrapper image, int color, int threshold, Rect region, ColorFinder finder) {
        int[] packed = findMultiColorsPacked(image, color, threshold, region, new int[0], Integer.MAX_VALUE / 2);
        if (region != null && finder != null) {
            Point point = new Point();
            for (int i = 0; i < packed.length; i += 2) {
                point.x = packed[i]; point.y = packed[i + 1]; finder.scalePoint(point);
                packed[i] = (int) point.x; packed[i + 1] = (int) point.y;
            }
        }
        return packed;
    }

    /** 扁平形态，全图 + 默认阈值。 */
    public static int[] findColorsPacked(ImageWrapper image, int color) {
        return findColorsPacked(image, color, DEFAULT_THRESHOLD, null, null);
    }

    /** Raw absolute image coordinates. Offsets are [dx,dy,argb,...], alpha is ignored. */
    public static int[] findMultiColorsPacked(ImageWrapper image, int color, int threshold,
                                             Rect region, int[] offsets, int max) {
        image.ensureNotRecycled();
        Rect roi = region == null ? new Rect(0, 0, image.getWidth(), image.getHeight()) : normalizeRegion(image, region);
        int fw = image.getWidth(), fh = image.getHeight();
        if (image.isCaptureFrame()) {
            return image.findCaptureColors(color, offsets, threshold, roi.x, roi.y, roi.width, roi.height, max);
        }
        if (image.isZeroCopy()) {
            PixelBuffer view = image.getPixelBuffer(0, 0, fw, fh);
            try {
                return NativeColorSearch.findRgba(view.getBuffer(), fw, fh, view.getRowStride(), view.getPixelStride(),
                        color, offsets, threshold, roi.x, roi.y, roi.width, roi.height, max);
            } finally { view.release(); }
        }
        Bitmap bitmap = image.getBitmap();
        if (bitmap == null) throw new IllegalStateException("image has no readable pixel backend");
        return BitmapColorSearch.find(bitmap, color, offsets, threshold,
                roi.x, roi.y, roi.width, roi.height, max);
    }

    /** Script-facing legacy coordinate policy: only an explicit ROI uses ScreenMetrics. */
    public static int[] findMultiColorsPacked(ImageWrapper image, int color, int threshold,
                                             Rect region, int[] offsets, int max, ColorFinder finder) {
        int[] packed = findMultiColorsPacked(image, color, threshold, region, offsets, max);
        if (region != null && finder != null) {
            Point point = new Point();
            for (int i = 0; i < packed.length; i += 2) {
                point.x = packed[i]; point.y = packed[i + 1]; finder.scalePoint(point);
                packed[i] = (int) point.x; packed[i + 1] = (int) point.y;
            }
        }
        return packed;
    }

    /**
     * options.region 的宽松解析：允许「只给起点」或「给到边」的写法
     * （[x, y] / [x, y, 0, 0] 都表示到图片边缘），与 Rhino __images__.js 的 buildRegion 口径一致（越界会点名抛错）。
     */
    public static Rect normalizeRegion(ImageWrapper image, Rect region) {
        if (image == null || region == null) {
            return null;
        }
        image.ensureNotRecycled();
        int imageWidth = image.getWidth();
        int imageHeight = image.getHeight();
        int x = (int) region.x;
        int y = (int) region.y;
        int width = (int) region.width;
        int height = (int) region.height;
        if (width <= 0) {
            width = imageWidth - x;
        }
        if (height <= 0) {
            height = imageHeight - y;
        }
        if (x < 0 || y < 0 || width <= 0 || height <= 0
                || x + width > imageWidth || y + height > imageHeight) {
            throw new IllegalArgumentException("findColors: 区域越界 region=["
                    + x + ", " + y + ", " + width + ", " + height + "]，图片尺寸=[" + imageWidth + ", " + imageHeight + "]");
        }
        return new Rect(x, y, width, height);
    }

    private static int clampThreshold(int threshold) {
        if (threshold < 0) {
            return 0;
        }
        return threshold > 255 ? 255 : threshold;
    }

    /** 空列表常量（给引擎侧少一次分配用）。 */
    public static List<Point> emptyPoints() {
        return Collections.emptyList();
    }
}
