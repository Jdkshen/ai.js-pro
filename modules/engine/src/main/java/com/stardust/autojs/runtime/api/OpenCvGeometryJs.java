package com.stardust.autojs.runtime.api;

import org.json.JSONArray;
import org.json.JSONException;
import org.opencv.calib.Calib;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfPoint3f;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Size;
import org.opencv.core.TermCriteria;
import org.opencv.geometry.Geometry;
import org.opencv.stereo.Stereo;

import java.util.ArrayList;
import java.util.List;

/** OpenCV 5 camera geometry bridge. Caller-owned Mat parameters are borrowed. */
public final class OpenCvGeometryJs {
    private OpenCvGeometryJs() {}

    // Arguments with several temporary native matrices must release earlier
    // allocations even if parsing a later argument or a solver fails.
    private static final class Scope implements AutoCloseable {
        private final List<Mat> owned = new ArrayList<>();
        <T extends Mat> T keep(T mat) {
            owned.add(mat);
            return mat;
        }
        @Override public void close() {
            for (Mat mat : owned) mat.release();
        }
        MatOfPoint2f points2(JSONArray rows) throws JSONException {
            Point[] pts = new Point[rows.length()];
            for (int i=0; i<pts.length; ++i) pts[i] = point(rows.getJSONArray(i));
            return keep(new MatOfPoint2f(pts));
        }
        MatOfPoint3f points3(JSONArray rows) throws JSONException {
            Point3[] pts = new Point3[rows.length()];
            for (int i=0; i<pts.length; ++i) {
                JSONArray row = rows.getJSONArray(i);
                pts[i] = new Point3(row.getDouble(0),row.getDouble(1),row.getDouble(2));
            }
            return keep(new MatOfPoint3f(pts));
        }
        Mat vector(JSONArray v) throws JSONException {
            Mat m = keep(new Mat(3,1,CvType.CV_64F));
            m.put(0,0,v.getDouble(0),v.getDouble(1),v.getDouble(2));
            return m;
        }
        MatOfDouble distortion(JSONArray a) throws JSONException {
            double[] values = new double[a.length()];
            for (int i=0; i<values.length; ++i) values[i] = a.getDouble(i);
            return keep(new MatOfDouble(values));
        }
    }

    private static Point point(JSONArray v) throws JSONException {
        return new Point(v.getDouble(0),v.getDouble(1));
    }

    private static JSONArray vector(Mat m) throws JSONException {
        JSONArray values = new JSONArray();
        for (int i=0; i<3; i++) values.put(m.get(i/m.cols(),i%m.cols())[0]);
        return values;
    }

    private static String imagePoints(MatOfPoint2f mat) throws JSONException {
        JSONArray result = new JSONArray();
        for (Point p : mat.toArray()) result.put(new JSONArray().put(p.x).put(p.y));
        return result.toString();
    }

    public static String compose(String json) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            Mat r = s.keep(new Mat()), t = s.keep(new Mat());
            Mat[] j = new Mat[8];
            for (int i=0; i<j.length; ++i) j[i] = s.keep(new Mat());
            Geometry.composeRT(s.vector(p.getJSONArray(0)), s.vector(p.getJSONArray(1)),
                    s.vector(p.getJSONArray(2)), s.vector(p.getJSONArray(3)), r, t,
                    j[0], j[1], j[2], j[3], j[4], j[5], j[6], j[7]);
            JSONArray out = new JSONArray().put(vector(r)).put(vector(t));
            for (Mat jacobian : j) {
                JSONArray rows = new JSONArray();
                for (int y=0; y<jacobian.rows(); y++) {
                    JSONArray row = new JSONArray();
                    for (int x=0; x<jacobian.cols(); x++) row.put(jacobian.get(y,x)[0]);
                    rows.put(row);
                }
                out.put(rows);
            }
            return out.toString();
        }
    }

    public static String project(String json, Mat camera, Mat jacobian) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            MatOfPoint2f image = s.keep(new MatOfPoint2f());
            Geometry.projectPoints(s.points3(p.getJSONArray(0)),s.vector(p.getJSONArray(1)),
                    s.vector(p.getJSONArray(2)),camera,s.distortion(p.getJSONArray(3)),image,
                    jacobian,p.getDouble(4));
            return imagePoints(image);
        }
    }

    public static String undistort(String json, Mat camera, Mat distortion) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            MatOfPoint2f image = s.keep(new MatOfPoint2f());
            Geometry.undistortPoints(s.points2(p.getJSONArray(0)),image,camera,
                    distortion != null ? distortion : s.distortion(p.getJSONArray(1)));
            return imagePoints(image);
        }
    }

    public static String solve(String json, Mat camera) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            MatOfPoint3f object = s.points3(p.getJSONArray(0));
            MatOfPoint2f image = s.points2(p.getJSONArray(1));
            MatOfDouble distortion = s.distortion(p.getJSONArray(2));
            int method = p.getInt(3);
            boolean guess = !p.isNull(4);
            Mat r = guess ? s.vector(p.getJSONArray(4)) : s.keep(new Mat());
            Mat t = guess ? s.vector(p.getJSONArray(5)) : s.keep(new Mat());
            boolean robust = p.length() > 6;
            Mat inliers = s.keep(new Mat());
            boolean ok = robust
                    ? Geometry.solvePnPRansac(object,image,camera,distortion,r,t,guess,p.getInt(6),
                        (float)p.getDouble(7),p.getDouble(8),inliers,method)
                    : Geometry.solvePnP(object,image,camera,distortion,r,t,guess,method);
            JSONArray out = new JSONArray().put(ok);
            if (ok) {
                out.put(vector(r)).put(vector(t));
                if (robust) {
                    JSONArray indices = new JSONArray();
                    for (int i=0; i<inliers.rows(); i++) indices.put((int)inliers.get(i,0)[0]);
                    out.put(indices);
                }
            }
            return out.toString();
        }
    }

    public static String p3p(String json, Mat camera) throws JSONException {
        JSONArray p = new JSONArray(json);
        List<Mat> rotations = new ArrayList<>(), translations = new ArrayList<>();
        try (Scope s = new Scope()) {
            int count = Geometry.solveP3P(s.points3(p.getJSONArray(0)),s.points2(p.getJSONArray(1)),
                    camera,s.distortion(p.getJSONArray(2)),rotations,translations,p.getInt(3));
            JSONArray out = new JSONArray();
            for (int i=0; i<count; ++i)
                out.put(new JSONArray().put(vector(rotations.get(i))).put(vector(translations.get(i))));
            return out.toString();
        } finally {
            for (Mat m : rotations) m.release();
            for (Mat m : translations) m.release();
        }
    }

    public static int affine3D(String json, Mat out, Mat inliers) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            return Geometry.estimateAffine3D(s.points3(p.getJSONArray(0)),s.points3(p.getJSONArray(1)),
                    out,inliers,p.getDouble(2),p.getDouble(3)) ? 1 : 0;
        }
    }

    public static Mat fitEpipolar(String json, boolean essential, Mat mask) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            MatOfPoint2f first = s.points2(p.getJSONArray(0)), second = s.points2(p.getJSONArray(1));
            if (essential) return Geometry.findEssentialMat(first,second,p.getDouble(5),
                    point(p.getJSONArray(6)),p.getInt(2),p.getDouble(4),p.getDouble(3),1000,mask);
            return Geometry.findFundamentalMat(first,second,p.getInt(2),p.getDouble(3),p.getDouble(4),mask);
        }
    }

    public static String recover(String json, Mat essential, Mat mask, Mat rotation) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            Mat t = s.keep(new Mat());
            int count = Geometry.recoverPose(essential,s.points2(p.getJSONArray(0)),s.points2(p.getJSONArray(1)),
                    rotation,t,p.getDouble(2),point(p.getJSONArray(3)),mask == null ? s.keep(new Mat()) : mask);
            return new JSONArray().put(count).put(vector(t)).toString();
        }
    }

    public static String epilines(String json, int which, Mat fundamental) throws JSONException {
        try (Scope s = new Scope()) {
            Mat lines = s.keep(new Mat());
            Geometry.computeCorrespondEpilines(s.points2(new JSONArray(json)),which,fundamental,lines);
            JSONArray out = new JSONArray();
            for (int i=0; i<lines.rows(); ++i) {
                double[] abc = lines.get(i,0);
                out.put(new JSONArray().put(abc[0]).put(abc[1]).put(abc[2]));
            }
            return out.toString();
        }
    }

    public static double sampson(String json, Mat fundamental) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            Mat f = fundamental;
            if (f.depth()!=CvType.CV_64F) {
                f = s.keep(new Mat());
                fundamental.convertTo(f,CvType.CV_64F);
            }
            return Geometry.sampsonDistance(s.vector(p.getJSONArray(0)),s.vector(p.getJSONArray(1)),f);
        }
    }

    private static Size imageSize(JSONArray values) throws JSONException {
        return new Size(values.getInt(0),values.getInt(1));
    }

    private static TermCriteria criteria(JSONArray values) throws JSONException {
        return new TermCriteria(values.getInt(0),values.getInt(1),values.getDouble(2));
    }

    private static JSONArray coefficients(Mat m) throws JSONException {
        JSONArray values = new JSONArray();
        for (int row=0; row<m.rows(); ++row)
            for (int col=0; col<m.cols(); ++col) values.put(m.get(row,col)[0]);
        return values;
    }

    private static JSONArray vectors(List<Mat> matrices) throws JSONException {
        JSONArray rows = new JSONArray();
        for (Mat m : matrices) rows.put(vector(m));
        return rows;
    }

    private static final class Views {
        final List<MatOfPoint3f> objects = new ArrayList<>();
        final List<MatOfPoint2f> images = new ArrayList<>();
        final Size size;

        Views(Scope scope, JSONArray p) throws JSONException {
            JSONArray world = p.getJSONArray(0), pixels = p.getJSONArray(1);
            size = imageSize(p.getJSONArray(2));
            for (int i=0; i<world.length(); ++i) {
                objects.add(scope.points3(world.getJSONArray(i)));
                images.add(scope.points2(pixels.getJSONArray(i)));
            }
        }
    }

    public static Mat initCamera(String json) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            Views views = new Views(s,p);
            return Calib.initCameraMatrix2D(views.objects,views.images,views.size,p.getDouble(3));
        }
    }

    public static String calibrate(String json, Mat camera, Mat stdIntrinsic, Mat stdExtrinsic)
            throws JSONException {
        JSONArray p = new JSONArray(json);
        List<Mat> rotations = new ArrayList<>(), translations = new ArrayList<>();
        try (Scope s = new Scope()) {
            Views v = new Views(s,p);
            Mat d = s.distortion(p.getJSONArray(3)), errors = s.keep(new Mat());
            int flags = p.getInt(4);
            TermCriteria stop = criteria(p.getJSONArray(5));
            double rms = stdIntrinsic == null
                    ? Calib.calibrateCamera(new ArrayList<>(v.objects), new ArrayList<>(v.images),
                            v.size,camera,d,rotations,translations,flags,stop)
                    : Calib.calibrateCameraExtended(new ArrayList<>(v.objects), new ArrayList<>(v.images),
                            v.size,camera,d,rotations,translations,stdIntrinsic,stdExtrinsic,errors,flags,stop);
            return new JSONArray().put(rms).put(vectors(rotations)).put(vectors(translations))
                    .put(coefficients(d)).put(coefficients(errors)).toString();
        } finally {
            for (Mat m : rotations) m.release();
            for (Mat m : translations) m.release();
        }
    }

    public static String stereo(String json, Mat camera1, Mat camera2, Mat r, Mat e, Mat f)
            throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            Views v = new Views(s,p);
            List<Mat> second = new ArrayList<>();
            JSONArray images = p.getJSONArray(3);
            for (int i=0; i<images.length(); ++i) second.add(s.points2(images.getJSONArray(i)));
            Mat d1 = s.distortion(p.getJSONArray(4)), d2 = s.distortion(p.getJSONArray(5));
            Mat t = s.keep(new Mat());
            double rms = Calib.stereoCalibrate(new ArrayList<>(v.objects),new ArrayList<>(v.images),
                    second,camera1,d1,camera2,d2,v.size,r,t,e,f,p.getInt(6),criteria(p.getJSONArray(7)));
            return new JSONArray().put(rms).put(vector(t)).put(coefficients(d1))
                    .put(coefficients(d2)).toString();
        }
    }

    public static boolean rectify(String json, Mat f, Mat h1, Mat h2) throws JSONException {
        JSONArray p = new JSONArray(json);
        try (Scope s = new Scope()) {
            return Stereo.stereoRectifyUncalibrated(s.points2(p.getJSONArray(0)),s.points2(p.getJSONArray(1)),
                    f,imageSize(p.getJSONArray(2)),h1,h2,p.getDouble(3));
        }
    }
}
