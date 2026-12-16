package com.stardust.autojs.runtime.api;

import org.json.JSONArray;
import org.json.JSONException;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfInt4;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.RotatedRect;
import org.opencv.core.Scalar;
import org.opencv.geometry.Geometry;
import org.opencv.geometry.Moments;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/** Contours are owned by JS as packed coordinate snapshots, never as retained native views. */
public final class OpenCvContourJs {
    private OpenCvContourJs() {}

    public static String findContours(Mat image, int mode, int method, int x, int y) throws JSONException {
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        try {
            Imgproc.findContours(image, contours, hierarchy, mode, method, new Point(x, y));
            JSONArray result = new JSONArray();
            for (int i = 0; i < contours.size(); ++i) {
                MatOfPoint c = contours.get(i);
                // OpenCV 5 returns a 1-D point vector (rows == 1). Both this
                // and the older N x 1 layout hold total() pairs of coordinates.
                int[] packed = new int[Math.toIntExact(2L * c.total())];
                c.get(0, 0, packed);
                result.put(new JSONArray().put(new JSONArray(packed)).put(new JSONArray(hierarchy.get(0, i))));
            }
            return result.toString();
        } finally {
            hierarchy.release();
            for (Mat m : contours) m.release();
        }
    }

    private static void load(MatOfPoint out, JSONArray points, int dx, int dy) throws JSONException {
        int n = points.length();
        if (n < 2 || (n & 1) != 0) throw new IllegalArgumentException("Expected x,y point pairs");
        int[] packed = new int[n];
        for (int i = 0; i < n; i += 2) {
            packed[i] = Math.addExact(points.getInt(i), dx);
            packed[i+1] = Math.addExact(points.getInt(i+1), dy);
        }
        out.create(n / 2, 1, CvType.CV_32SC2);
        out.put(0, 0, packed);
    }

    public static void drawContours(Mat image, String json, String options) throws JSONException {
        JSONArray contours = new JSONArray(json), args = new JSONArray(options);
        JSONArray color = args.getJSONArray(0);
        Scalar ink = new Scalar(color.getDouble(0), color.optDouble(1, 0), color.optDouble(2, 0), color.optDouble(3, 0));
        int dx = args.getInt(1), dy = args.getInt(2), line = args.getInt(3);
        int thickness = args.getInt(4), shift = args.getInt(5);
        if (shift < 0 || shift > 16) throw new IllegalArgumentException("shift must be in 0..16");
        List<MatOfPoint> paths = new ArrayList<>();
        try {
            for (int i = 0; i < contours.length(); ++i) {
                JSONArray row = contours.getJSONArray(i);
                if (row.length() == 0) continue;
                MatOfPoint path = new MatOfPoint();
                paths.add(path);
                load(path, row, Math.multiplyExact(dx, 1 << shift), Math.multiplyExact(dy, 1 << shift));
            }
            if (paths.isEmpty()) return;
            // Selection and depth are already resolved against the caller's
            // subset. OpenCV's drawContours lacks the fixed-point shift overload.
            if (shift == 0) Imgproc.drawContours(image, paths, -1, ink, thickness, line);
            else if (thickness < 0) Imgproc.fillPoly(image, paths, ink, line, shift);
            else Imgproc.polylines(image, paths, true, ink, thickness, line, shift);
        } finally {
            for (Mat m : paths) m.release();
        }
    }

    public static String moments(Mat mat, boolean binary) throws JSONException {
        Moments m = Geometry.moments(mat, binary);
        Mat hu = new Mat();
        try {
            Geometry.HuMoments(m, hu);
            double[] values = new double[7];
            hu.get(0, 0, values);
            return new JSONArray(new double[] {
                    m.m00, m.m10, m.m01, m.m20, m.m11, m.m02, m.m30, m.m21, m.m12, m.m03,
                    m.mu20, m.mu11, m.mu02, m.mu30, m.mu21, m.mu12, m.mu03,
                    m.nu20, m.nu11, m.nu02, m.nu30, m.nu21, m.nu12, m.nu03
            }).put(new JSONArray(values)).toString();
        } finally {
            hu.release();
        }
    }

    private static String rotated(RotatedRect r) throws JSONException {
        return new JSONArray(new double[] {r.center.x, r.center.y, r.size.width, r.size.height, r.angle}).toString();
    }

    private static String packedFloats(Mat m) throws JSONException {
        if (m.empty()) return "[]";
        float[] coords = new float[(int)m.total() * m.channels()];
        m.get(0, 0, coords);
        return new JSONArray(coords).toString();
    }

    public static String measureContour(String op, String json, String options) throws JSONException {
        JSONArray args = new JSONArray(options);
        MatOfPoint path = new MatOfPoint();
        MatOfPoint2f curve = new MatOfPoint2f();
        try {
            load(path, new JSONArray(json), 0, 0);
            switch (op) {
                case "shape":
                    return new JSONArray().put(Geometry.contourArea(path)).put(Geometry.isContourConvex(path)).toString();
                case "boundingRect": {
                    Rect r = Geometry.boundingRect(path);
                    return new JSONArray(new int[] {r.x, r.y, r.width, r.height}).toString();
                }
                case "moments": return moments(path, false);
                case "convexHullIndices": {
                    MatOfInt hull = new MatOfInt();
                    try {
                        Geometry.convexHull(path, hull, args.getBoolean(0));
                        return new JSONArray(hull.toArray()).toString();
                    } finally { hull.release(); }
                }
                case "convexityDefects": {
                    int[] indices = new int[args.length()];
                    for (int i = 0; i < indices.length; ++i) {
                        indices[i] = args.getInt(i);
                        if (indices[i] < 0 || indices[i] >= path.total())
                            throw new IllegalArgumentException("Invalid hull index");
                    }
                    MatOfInt hull = new MatOfInt();
                    MatOfInt4 defects = new MatOfInt4();
                    try {
                        hull.fromArray(indices);
                        Geometry.convexityDefects(path, hull, defects);
                        return defects.empty() ? "[]" : new JSONArray(defects.toArray()).toString();
                    } finally {
                        defects.release();
                        hull.release();
                    }
                }
                case "matchShapes": {
                    MatOfPoint other = new MatOfPoint();
                    try {
                        load(other, args.getJSONArray(0), 0, 0);
                        return Double.toString(Geometry.matchShapes(path, other, args.getInt(1), 0));
                    } finally { other.release(); }
                }
            }
            path.convertTo(curve, CvType.CV_32F);
            switch (op) {
                case "arcLength": return Double.toString(Geometry.arcLength(curve, args.getBoolean(0)));
                case "approxPolyDP": {
                    MatOfPoint2f approx = new MatOfPoint2f();
                    try {
                        Geometry.approxPolyDP(curve, approx, args.getDouble(0), args.getBoolean(1));
                        return packedFloats(approx);
                    } finally { approx.release(); }
                }
                case "fitEllipse": return rotated(Geometry.fitEllipse(curve));
                case "minAreaRect": return rotated(Geometry.minAreaRect(curve));
                case "minEnclosingCircle": {
                    Point center = new Point();
                    float[] radius = new float[1];
                    Geometry.minEnclosingCircle(curve, center, radius);
                    return new JSONArray(new double[] {center.x, center.y, radius[0]}).toString();
                }
                case "minEnclosingTriangle": {
                    Mat triangle = new Mat();
                    try {
                        Geometry.minEnclosingTriangle(curve, triangle);
                        return packedFloats(triangle);
                    } finally { triangle.release(); }
                }
                case "pointPolygonTest":
                    return Double.toString(Geometry.pointPolygonTest(curve,
                            new Point(args.getDouble(0), args.getDouble(1)), args.getBoolean(2)));
                default: throw new IllegalArgumentException("Unknown contour operation " + op);
            }
        } finally {
            curve.release();
            path.release();
        }
    }
}
