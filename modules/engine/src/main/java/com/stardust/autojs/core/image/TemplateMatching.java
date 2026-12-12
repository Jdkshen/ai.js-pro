package com.stardust.autojs.core.image;

import com.stardust.autojs.core.opencv.OpenCVHelper;
import com.stardust.util.Nath;

import org.opencv.core.Core;
import org.opencv.core.CvType;

import com.stardust.autojs.core.opencv.Mat;

import org.opencv.core.Point;
import org.opencv.core.Range;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;


/**
 * Created by Stardust on 2017/11/25.
 */

public class TemplateMatching {

    public static class Match {
        public final Point point;
        public final double similarity;

        public Match(Point point, double similarity) {
            this.point = point;
            this.similarity = similarity;
        }

        @Override
        public String toString() {
            return "Match{" +
                    "point=" + point +
                    ", similarity=" + similarity +
                    '}';
        }
    }

    public static final int MAX_LEVEL_AUTO = -1;
    public static final int MATCHING_METHOD_DEFAULT = Imgproc.TM_CCOEFF_NORMED;

    public static List<Match> matchImages(ImageWrapper image, ImageWrapper template, Rect region,
                                         float weakThreshold, float strictThreshold, int maxLevel,
                                         int limit, boolean useTransparentMask) {
        // Resolve an independent template before acquiring the source lease. Different
        // callers may use the same two wrappers in opposite roles.
        boolean sameImage = image == template;
        Mat templateMat = sameImage ? null : retainTemplate(template);
        try {
            return image.withMatchingMat(imageMat -> {
                Mat source = region == null ? imageMat : new Mat(imageMat, region);
                try {
                    FrameMatches cache = !sameImage && limit == 1 ? image.frameMatchCache() : null;
                    if (cache != null && FrameMatches.canReuse(templateMat)) {
                        return cache.match(source, templateMat, region, weakThreshold,
                                strictThreshold, maxLevel, useTransparentMask);
                    }
                    return fastTemplateMatching(source, sameImage ? imageMat : templateMat,
                            MATCHING_METHOD_DEFAULT, weakThreshold, strictThreshold, maxLevel, limit,
                            useTransparentMask);
                } finally {
                    if (source != imageMat) OpenCVHelper.release(source);
                }
            });
        } finally {
            OpenCVHelper.release(templateMat);
        }
    }

    private static Mat retainTemplate(ImageWrapper template) {
        synchronized (template) {
            return new Mat(template.getMat(), Range.all());
        }
    }

    /** Per borrowed frame. Callers hold the source wrapper and frame lease while matching. */
    static final class FrameMatches {
        private static final int MAX_TEMPLATE_BYTES = 64 * 1024;
        private final Entry[] entries = new Entry[4];
        private byte[] pixels;
        private int nextEntry;

        static boolean canReuse(Mat template) {
            return template.dims() == 2 && template.depth() == CvType.CV_8U
                    && template.isContinuous() && !template.isSubmatrix() && !template.empty()
                    && template.total() <= MAX_TEMPLATE_BYTES / template.channels();
        }

        List<Match> match(Mat source, Mat template, Rect region, float weakThreshold,
                          float strictThreshold, int level, boolean useMask) {
            int bytes = (int) template.total() * template.channels();
            if (pixels == null || pixels.length != bytes) {
                pixels = new byte[bytes];
            }
            if (template.get(0, 0, pixels) != bytes) {
                return fastTemplateMatching(source, template, MATCHING_METHOD_DEFAULT,
                        weakThreshold, strictThreshold, level, 1, useMask);
            }
            int rows = template.rows();
            int cols = template.cols();
            int type = template.type();
            for (Entry entry : entries) {
                if (entry != null && rows == entry.rows && cols == entry.cols && type == entry.type
                        && Objects.equals(region, entry.region) && level == entry.level
                        && useMask == entry.useMask && Float.compare(weakThreshold, entry.weak) == 0
                        && Float.compare(strictThreshold, entry.strict) == 0
                        && Arrays.equals(pixels, entry.pixels)) {
                    List<Match> result = new ArrayList<>(1);
                    if (entry.best != null) result.add(copy(entry.best));
                    return result;
                }
            }

            // Match exactly the bytes used for the lookup, even if a client edits its Mat.
            Mat snapshot = new Mat(rows, cols, type);
            try {
                if (snapshot.put(0, 0, pixels) != bytes) {
                    return fastTemplateMatching(source, template, MATCHING_METHOD_DEFAULT,
                            weakThreshold, strictThreshold, level, 1, useMask);
                }
                List<Match> result = fastTemplateMatching(source, snapshot, MATCHING_METHOD_DEFAULT,
                        weakThreshold, strictThreshold, level, 1, useMask);
                entries[nextEntry] = new Entry(rows, cols, type, region, weakThreshold,
                        strictThreshold, level, useMask, pixels, result);
                nextEntry = (nextEntry + 1) % entries.length;
                return result;
            } finally {
                OpenCVHelper.release(snapshot);
            }
        }

        private static Match copy(Match match) {
            return new Match(new Point(match.point.x, match.point.y), match.similarity);
        }

        private static final class Entry {
            final int rows, cols, type, level;
            final float weak, strict;
            final Rect region;
            final boolean useMask;
            final byte[] pixels;
            final Match best;

            Entry(int rows, int cols, int type, Rect region, float weak, float strict, int level,
                  boolean useMask, byte[] pixels, List<Match> result) {
                this.rows = rows;
                this.cols = cols;
                this.type = type;
                this.region = region == null ? null : region.clone();
                this.weak = weak;
                this.strict = strict;
                this.level = level;
                this.useMask = useMask;
                this.pixels = pixels.clone();
                best = result.isEmpty() ? null : copy(result.get(0));
            }
        }
    }

    public static Point fastTemplateMatching(Mat img, Mat template, int matchMethod, float weakThreshold, float strictThreshold, int maxLevel) {
        List<Match> result = fastTemplateMatching(img, template, matchMethod, weakThreshold, strictThreshold, maxLevel, 1);
        if (result.isEmpty()) {
            return null;
        }
        return result.get(0).point;
    }

    /**
     * 采用图像金字塔算法快速找图
     *
     * @param img             图片
     * @param template        模板图片
     * @param matchMethod     匹配算法
     * @param weakThreshold   弱阈值。该值用于在每一轮模板匹配中检验是否继续匹配。如果相似度小于该值，则不再继续匹配。
     * @param strictThreshold 强阈值。该值用于检验最终匹配结果，以及在每一轮匹配中如果相似度大于该值则直接返回匹配结果。
     * @param maxLevel        图像金字塔的层数
     * @return
     */
    public static List<Match> fastTemplateMatching(Mat img, Mat template, int matchMethod, float weakThreshold, float strictThreshold, int maxLevel, int limit) {
        return fastTemplateMatching(img, template, matchMethod, weakThreshold, strictThreshold, maxLevel, limit, false);
    }

    /**
     * 模板带 alpha 通道时，可用掩膜排除 alpha <= 127 的像素。
     * 开启掩膜时，默认匹配算法切换为 TM_CCORR_NORMED。
     */
    public static List<Match> fastTemplateMatching(Mat img, Mat template, int matchMethod, float weakThreshold, float strictThreshold, int maxLevel, int limit, boolean useTransparentMask) {
        if (useTransparentMask && matchMethod == Imgproc.TM_CCOEFF_NORMED) {
            matchMethod = Imgproc.TM_CCORR_NORMED;
        }
        if (maxLevel == MAX_LEVEL_AUTO) {
            //自动选取金字塔层数
            maxLevel = selectPyramidLevel(img, template);
        }
        //保存每一轮匹配到模板图片在原图片的位置
        List<Match> finalMatchResult = new ArrayList<>();
        List<Match> previousMatchResult = Collections.emptyList();
        boolean isFirstMatching = true;
        for (int level = maxLevel; level >= 0; level--) {
            // task-9：提前退出判断必须放在建金字塔图之前——上一轮没有弱命中、且不满足继续条件时，
            // 本层根本不会做匹配，原来的先 resize 再 break 是纯浪费（每模板白做一对金字塔 resize）。
            if (previousMatchResult.isEmpty() && !isFirstMatching
                    && !shouldContinueMatching(level, maxLevel)) {
                break;
            }
            List<Match> currentMatchResult = new ArrayList<>();
            Mat src = getPyramidDownAtLevel(img, level);
            Mat currentTemplate = null;
            Mat mask = null;
            Mat matchResult = null;
            try {
                currentTemplate = getPyramidDownAtLevel(template, level);
                mask = useTransparentMask ? createTransparentMask(currentTemplate) : null;
                matchResult = new Mat();
                if (previousMatchResult.isEmpty()) {
                    matchTemplate(src, currentTemplate, matchMethod, mask, matchResult);
                    getBestMatched(matchResult, currentTemplate, matchMethod, weakThreshold, currentMatchResult, limit, null);
                } else {
                    // OpenCV rewrites the score matrix and keeps its allocation for same-sized refinements.
                    for (Match match : previousMatchResult) {
                        Rect r = getROI(match.point, src, currentTemplate);
                        Mat region = new Mat(src, r);
                        try {
                            matchTemplate(region, currentTemplate, matchMethod, mask, matchResult);
                            getBestMatched(matchResult, currentTemplate, matchMethod, weakThreshold, currentMatchResult, limit, r);
                        } finally {
                            OpenCVHelper.release(region);
                        }
                    }
                }
            } finally {
                OpenCVHelper.release(matchResult);
                OpenCVHelper.release(mask);
                if (src != img) OpenCVHelper.release(src);
                if (currentTemplate != template) OpenCVHelper.release(currentTemplate);
            }

            // 把满足强阈值的点找出来，加到最终结果列表
            if (!currentMatchResult.isEmpty()) {
                Iterator<Match> iterator = currentMatchResult.iterator();
                while (iterator.hasNext()) {
                    Match match = iterator.next();
                    if (match.similarity >= strictThreshold) {
                        pyrUp(match.point, level);
                        finalMatchResult.add(match);
                        iterator.remove();
                    }
                }
                // 如果所有结果都满足强阈值，则退出循环，返回最终结果
                if (currentMatchResult.isEmpty()) {
                    break;
                }
            }
            isFirstMatching = false;
            previousMatchResult = currentMatchResult;
        }
        return finalMatchResult;
    }


    private static Mat getPyramidDownAtLevel(Mat m, int level) {
        if (level == 0) {
            return m;
        }
        int cols = m.cols();
        int rows = m.rows();
        for (int i = 0; i < level; i++) {
            cols = (cols + 1) / 2;
            rows = (rows + 1) / 2;
        }
        Mat r = new Mat(rows, cols, m.type());
        try {
            Imgproc.resize(m, r, new Size(cols, rows));
            return r;
        } catch (RuntimeException | Error failure) {
            OpenCVHelper.release(r);
            throw failure;
        }
    }

    private static void pyrUp(Point p, int level) {
        for (int i = 0; i < level; i++) {
            p.x *= 2;
            p.y *= 2;
        }
    }

    private static boolean shouldContinueMatching(int level, int maxLevel) {
        if (level == maxLevel && level != 0) {
            return true;
        }
        if (maxLevel <= 2) {
            return false;
        }
        return level == maxLevel - 1;
    }

    private static Rect getROI(Point p, Mat src, Mat currentTemplate) {
        int x = (int) (p.x * 2 - currentTemplate.cols() / 4);
        x = Math.max(0, x);
        int y = (int) (p.y * 2 - currentTemplate.rows() / 4);
        y = Math.max(0, y);
        int w = (int) (currentTemplate.cols() * 1.5);
        int h = (int) (currentTemplate.rows() * 1.5);
        if (x + w >= src.cols()) {
            w = src.cols() - x - 1;
        }
        if (y + h >= src.rows()) {
            h = src.rows() - y - 1;
        }
        return new Rect(x, y, w, h);
    }

    private static int selectPyramidLevel(Mat img, Mat template) {
        int minDim = Nath.min(img.rows(), img.cols(), template.rows(), template.cols());
        //这里选取16为图像缩小后的最小宽高，从而用log(2, minDim / 16)得到最多可以经过几次缩小。
        int maxLevel = (int) (Math.log(minDim / 16) / Math.log(2));
        if (maxLevel < 0) {
            return 0;
        }
        //上限为6
        return Math.min(6, maxLevel);
    }


    /**
     * 将模板 alpha 通道二值化成 0/1 掩膜，单通道掩膜应用于全部像素通道。
     * 模板没有 alpha 通道时返回 null。
     */
    private static Mat createTransparentMask(Mat template) {
        if (template == null || template.empty() || template.channels() < 4) {
            return null;
        }
        Mat mask = new Mat();
        try {
            Core.extractChannel(template, mask, 3);
            Imgproc.threshold(mask, mask, 127, 1.0, Imgproc.THRESH_BINARY);
            return mask;
        } catch (org.opencv.core.CvException error) {
            OpenCVHelper.release(mask);
            return null;
        } catch (RuntimeException | Error failure) {
            OpenCVHelper.release(mask);
            throw failure;
        }
    }

    private static void matchTemplate(Mat img, Mat temp, int matchMethod, Mat mask, Mat result) {
        if (img == null || img.empty()) {
            throw new IllegalArgumentException("Source image is empty");
        }
        if (temp == null || temp.empty()) {
            throw new IllegalArgumentException("Template image is empty");
        }
        if (temp.cols() > img.cols() || temp.rows() > img.rows()) {
            throw new IllegalArgumentException("Template " + temp.cols() + "x" + temp.rows() +
                    " is larger than source/search region " + img.cols() + "x" + img.rows());
        }
        Mat matchingImage = img;
        Mat matchingTemplate = temp;
        try {
            if (img.channels() != temp.channels()) {
                matchingImage = toGray(img, "source");
                matchingTemplate = toGray(temp, "template");
            }
            if (mask == null) {
                Imgproc.matchTemplate(matchingImage, matchingTemplate, result, matchMethod);
            } else {
                Imgproc.matchTemplate(matchingImage, matchingTemplate, result, matchMethod, mask);
            }
        } catch (org.opencv.core.CvException error) {
            throw new IllegalArgumentException("Template matching failed: source=" +
                    img.cols() + "x" + img.rows() + "x" + img.channels() +
                    ", template=" + temp.cols() + "x" + temp.rows() + "x" + temp.channels() +
                    "; " + error.getMessage(), error);
        } finally {
            if (matchingImage != img) OpenCVHelper.release(matchingImage);
            if (matchingTemplate != temp) OpenCVHelper.release(matchingTemplate);
        }
    }

    private static Mat toGray(Mat input, String role) {
        int channels = input.channels();
        if (channels == 1) return input;
        if (channels != 3 && channels != 4) {
            throw new IllegalArgumentException("Unsupported " + role + " image channel count: " + channels);
        }
        Mat gray = new Mat();
        try {
            Imgproc.cvtColor(input, gray, channels == 3 ? Imgproc.COLOR_BGR2GRAY : Imgproc.COLOR_RGBA2GRAY);
            return gray;
        } catch (RuntimeException | Error failure) {
            OpenCVHelper.release(gray);
            throw failure;
        }
    }

    private static void getBestMatched(Mat tmResult, Mat template, int matchMethod, float weakThreshold, List<Match> outResult, int limit, Rect rect) {
        for (int i = 0; i < limit; i++) {
            Match bestMatched = getBestMatched(tmResult, matchMethod, weakThreshold, rect);
            if (bestMatched == null) {
                break;
            }
            outResult.add(bestMatched);
            if (i + 1 == limit) break;
            Point start = new Point(Math.max(0, bestMatched.point.x - template.width() + 1),
                    Math.max(0, bestMatched.point.y - template.height() + 1));
            Point end = new Point(Math.min(tmResult.width(), bestMatched.point.x + template.width()),
                    Math.min(tmResult.height(), bestMatched.point.y + template.height()));
            Imgproc.rectangle(tmResult, start, end, new Scalar(0, 255, 0), -1);
        }
    }

    private static Match getBestMatched(Mat tmResult, int matchMethod, float weakThreshold, Rect rect) {
        Core.MinMaxLocResult mmr = Core.minMaxLoc(tmResult);
        double value;
        Point pos;
        if (matchMethod == Imgproc.TM_SQDIFF || matchMethod == Imgproc.TM_SQDIFF_NORMED) {
            pos = mmr.minLoc;
            value = -mmr.minVal;
        } else {
            pos = mmr.maxLoc;
            value = mmr.maxVal;
        }
        if (value < weakThreshold) {
            return null;
        }
        if (rect != null) {
            pos.x += rect.x;
            pos.y += rect.y;
        }
        return new Match(pos, value);
    }


}
