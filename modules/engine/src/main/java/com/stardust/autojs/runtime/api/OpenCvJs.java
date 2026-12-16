package com.stardust.autojs.runtime.api;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.features.*;
import org.opencv.geometry.Geometry;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.opencv.dnn.Dnn;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Native OpenCV adapter shared by the three JS engines. Matrices stay in native
 * memory across operations. Public parameters deliberately avoid overloaded
 * Java array and varargs signatures, which resolve differently in each VM.
 */
public final class OpenCvJs {
    private OpenCvJs() {}

    private static volatile boolean ready;
    public static synchronized void initialize() {
        if (!ready) {
            if (!OpenCVLoader.initLocal()) throw new IllegalStateException("OpenCV 原生库加载失败");
            ready = true;
        }
    }

    // Legacy JS uses the OpenCV 4 type encoding. OpenCV 5 widened the depth
    // field from 3 to 5 bits. Never forward a packed JS type as a native type.
    private static int type(int encoded) {
        int depth = encoded & 7, channels = (encoded >> 3) + 1;
        if (encoded < 0 || channels > 4 || depth > 6)
            throw new IllegalArgumentException("Unsupported OpenCV matrix type: " + encoded);
        return CvType.makeType(depth, channels);
    }

    private static void dimensions(int rows, int cols, int type) {
        if (rows < 0 || cols < 0 || (rows == 0) != (cols == 0)
                || (long) rows * cols > (256L << 20) / CvType.ELEM_SIZE(type))
            throw new IllegalArgumentException("Invalid matrix size: " + rows + "x" + cols);
    }

    private static int[] integers(String json) throws JSONException {
        JSONArray a = new JSONArray(json);
        int[] result = new int[a.length()];
        for (int i=0; i<result.length; i++) result[i] = a.getInt(i);
        return result;
    }

    private static Scalar scalar(JSONArray a) throws JSONException {
        if (a.length() < 1 || a.length() > 4) throw new IllegalArgumentException("Expected 1..4 components");
        return new Scalar(a.getDouble(0), a.optDouble(1,0), a.optDouble(2,0), a.optDouble(3,0));
    }

    public static Mat create(int rows, int cols, int encoded, String fill) throws JSONException {
        int type = type(encoded);
        dimensions(rows, cols, type);
        if (rows == 0) return new Mat();
        if ("eye".equals(fill)) return Mat.eye(rows, cols, type);
        return new Mat(rows, cols, type, scalar(new JSONArray(fill)));
    }

    public static String info(Mat m) {
        return "[" + m.rows() + "," + m.cols() + "," + m.depth() + "," + m.channels() + ","
                + m.dims() + "," + (m.dims() > 0 ? m.step1() * m.elemSize1() : 0)
                + "," + m.elemSize() + "," + m.empty() + "]";
    }

    public static String readAt(Mat m, String json) throws JSONException {
        int[] index = integers(json);
        if (index.length != m.dims()) throw new IllegalArgumentException("Wrong number of matrix indices");
        for (int i=0; i<index.length; i++) {
            if (index[i] < 0 || index[i] >= m.size(i)) throw new IndexOutOfBoundsException("Matrix index " + i);
        }
        return new JSONArray(m.get(index)).toString();
    }

    public static String readPixel(Mat m, int row, int col) throws JSONException {
        return new JSONArray(m.get(row, col)).toString();
    }

    public static void putValues(Mat m, int row, int col, String json) throws JSONException {
        JSONArray data = new JSONArray(json);
        int count = data.length();
        if (row < 0 || col < 0 || row >= m.rows() || col >= m.cols() || count % m.channels() != 0
                || count / m.channels() > ((m.rows() - row) * (long)m.cols() - col))
            throw new IllegalArgumentException("Pixel data exceeds Mat bounds");
        double[] values = new double[count];
        for (int i=0; i<count; i++) values[i] = data.getDouble(i);
        if (m.put(row, col, values) <= 0 && count > 0) throw new IllegalStateException("Unable to write matrix values");
    }

    static int bytes(Mat m) {
        long length = m.total() * m.elemSize();
        if (length > (64 << 20)) throw new IllegalArgumentException("Matrix data exceeds 64 MiB");
        return (int) length;
    }

    // Bulk typed transfers retain signed and floating point data, without per-pixel JS calls.
    static void transfer(Mat m, ByteBuffer b, boolean write) {
        int count = b.capacity() / (int) m.elemSize1();
        if (count == 0) return;
        int[] origin = new int[m.dims()];
        switch (m.depth()) {
            case CvType.CV_8U: case CvType.CV_8S:
                if (write) m.put(origin, b.array()); else m.get(origin, b.array());
                break;
            case CvType.CV_16U: case CvType.CV_16S:
                short[] s = new short[count];
                if (write) { b.asShortBuffer().get(s); m.put(origin, s); }
                else { m.get(origin, s); b.asShortBuffer().put(s); }
                break;
            case CvType.CV_32S:
                int[] i = new int[count];
                if (write) { b.asIntBuffer().get(i); m.put(origin, i); }
                else { m.get(origin, i); b.asIntBuffer().put(i); }
                break;
            case CvType.CV_32F:
                float[] f = new float[count];
                if (write) { b.asFloatBuffer().get(f); m.put(origin, f); }
                else { m.get(origin, f); b.asFloatBuffer().put(f); }
                break;
            case CvType.CV_64F:
                double[] d = new double[count];
                if (write) { b.asDoubleBuffer().get(d); m.put(origin, d); }
                else { m.get(origin, d); b.asDoubleBuffer().put(d); }
                break;
            default: throw new IllegalArgumentException("Unsupported depth " + m.depth());
        }
    }

    public static String data(Mat m) {
        ByteBuffer b = ByteBuffer.allocate(bytes(m)).order(ByteOrder.LITTLE_ENDIAN);
        transfer(m, b, false);
        return Base64.encodeToString(b.array(), Base64.NO_WRAP);
    }

    public static void loadData(Mat m, String base64) {
        byte[] raw = Base64.decode(base64, Base64.DEFAULT);
        if (raw.length != bytes(m)) throw new IllegalArgumentException("Buffer length differs from Mat byte size");
        transfer(m, ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN), true);
    }

    public static Mat merge(Mat a, Mat b, Mat c, Mat d) {
        List<Mat> planes = new ArrayList<>();
        int count = 0;
        for (Mat plane : Arrays.asList(a,b,c,d)) {
            if (plane == null) continue;
            if (plane.rows() != a.rows() || plane.cols() != a.cols() || plane.depth() != a.depth())
                throw new IllegalArgumentException("Channel size or depth mismatch");
            count += plane.channels();
            planes.add(plane);
        }
        if (count > 4) throw new IllegalArgumentException("At most four channels are supported");
        Mat out = new Mat();
        try { Core.merge(planes, out); return out; }
        catch (RuntimeException e) { out.release(); throw e; }
    }

    public static Mat decode(String content, int flags, boolean file) {
        Mat image;
        if (file) image = Imgcodecs.imread(content, flags);
        else {
            MatOfByte input = new MatOfByte(Base64.decode(content, Base64.DEFAULT));
            try { image = Imgcodecs.imdecode(input, flags); }
            finally { input.release(); }
        }
        if (image.empty()) {
            image.release();
            throw new IllegalArgumentException("OpenCV 无法读取图片" + (file ? " " + content : ""));
        }
        return image;
    }

    public static String encode(String path, Mat m, String flags, boolean file) throws JSONException {
        int[] opts = integers(flags);
        if ((opts.length & 1) != 0) throw new IllegalArgumentException("Expected key/value image flags");
        MatOfInt params = new MatOfInt(opts);
        MatOfByte encoded = new MatOfByte();
        try {
            if (file) {
                if (!Imgcodecs.imwrite(path, m, params)) throw new IllegalStateException("OpenCV 写入失败 " + path);
                return "";
            }
            if (!Imgcodecs.imencode(path, m, encoded, params))
                throw new IllegalStateException("OpenCV 编码失败 " + path);
            return Base64.encodeToString(encoded.toArray(), Base64.NO_WRAP);
        } finally { encoded.release(); params.release(); }
    }

    private static Size size(JSONArray p, int index) throws JSONException {
        return new Size(p.getInt(index), p.getInt(index+1));
    }
    private static Point point(JSONArray p, int index) throws JSONException {
        return new Point(p.getDouble(index), p.getDouble(index+1));
    }

    private static MatOfPoint2f points(JSONArray data) throws JSONException {
        Point[] values = new Point[data.length()];
        for (int i=0; i<values.length; i++) values[i] = point(data.getJSONArray(i),0);
        return new MatOfPoint2f(values);
    }
    public static Mat estimate(String operation, String json, Mat mask) throws JSONException {
        JSONArray p = new JSONArray(json);
        if (p.getJSONArray(0).length() != p.getJSONArray(1).length())
            throw new IllegalArgumentException("Point sets have different sizes");
        int method = p.getInt(2), maxIters = p.getInt(4), refine = p.getInt(6);
        double error = p.getDouble(3), confidence = p.getDouble(5);
        MatOfPoint2f a = points(p.getJSONArray(0)), b = null;
        try {
            b = points(p.getJSONArray(1));
            switch (operation) {
                case "findHomography": return Geometry.findHomography(a,b,method,error,mask,maxIters,confidence);
                case "estimateAffine2D": return Geometry.estimateAffine2D(a,b,mask,method,error,maxIters,confidence,refine);
                case "estimateAffinePartial2D": return Geometry.estimateAffinePartial2D(a,b,mask,method,error,maxIters,confidence,refine);
                default: throw new IllegalArgumentException("Unknown geometry operation: "+operation);
            }
        } finally { a.release(); if (b != null) b.release(); }
    }

    public static String nms(String json) throws JSONException {
        JSONArray p = new JSONArray(json), rects = p.getJSONArray(0), scores = p.getJSONArray(1);
        if (scores.length() != rects.length()) throw new IllegalArgumentException("Scores and rectangles must have equal length");
        Rect2d[] objects = new Rect2d[rects.length()];
        float[] values = new float[objects.length];
        for (int i=0; i<objects.length; i++) {
            JSONArray r = rects.getJSONArray(i);
            objects[i] = new Rect2d(r.getDouble(0),r.getDouble(1),r.getDouble(2),r.getDouble(3));
            values[i] = (float) scores.getDouble(i);
        }
        MatOfRect2d boxes = new MatOfRect2d(objects);
        MatOfFloat score = new MatOfFloat(values);
        MatOfInt indices = new MatOfInt();
        try {
            Dnn.NMSBoxes(boxes, score, (float)p.getDouble(2), (float)p.getDouble(3), indices);
            return new JSONArray(indices.toArray()).toString();
        } finally { boxes.release(); score.release(); indices.release(); }
    }

    public static String fitLine(String json, int distType, double param, double reps, double aeps) throws JSONException {
        JSONArray data = new JSONArray(json);
        int dims = data.getJSONArray(0).length();
        if (dims != 2 && dims != 3) throw new IllegalArgumentException("Expected 2D or 3D points");
        float[] points = new float[dims * data.length()];
        for (int i=0; i<data.length(); i++) {
            JSONArray point = data.getJSONArray(i);
            if (point.length() != dims) throw new IllegalArgumentException("Mixed point dimensions");
            for (int j=0; j<dims; j++) points[i*dims+j] = (float) point.getDouble(j);
        }
        Mat src = new Mat(data.length(),1,CvType.makeType(CvType.CV_32F,dims)), dst = new Mat();
        try {
            src.put(0,0,points);
            Geometry.fitLine(src,dst,distType,param,reps,aeps);
            float[] result = new float[2*dims];
            dst.get(0,0,result);
            return new JSONArray(result).toString();
        } finally { src.release(); dst.release(); }
    }

    // Keep Mat handles native even on bridges that auto-serialize Java lists.
    public static final class ImageList {
        private final List<Mat> values = new ArrayList<>();
        public void add(Mat image) { values.add(image); }
        public int size() { return values.size(); }
        public Mat get(int i) { return values.get(i); }
    }
    public static ImageList imageList() { return new ImageList(); }
    public static Mat blobFromImages(ImageList images, String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        return Dnn.blobFromImages(images.values,p.getDouble(0),size(p,1),scalar(p.getJSONArray(3)),p.getBoolean(4),p.getBoolean(5),p.getInt(6));
    }

    public static org.opencv.dnn.Net readNetwork(String path, boolean tensorflow) {
        org.opencv.dnn.Net net = tensorflow ? Dnn.readNetFromTensorflow(path) : Dnn.readNet(path);
        if (net.empty()) throw new IllegalArgumentException("Unable to open network " + path);
        return net;
    }

    public static ImageList forward(org.opencv.dnn.Net net, String names) throws JSONException {
        JSONArray p = new JSONArray(names);
        List<String> outputs = new ArrayList<>();
        for (int i=0; i<p.length(); i++) outputs.add(p.getString(i));
        List<Mat> result = new ArrayList<>();
        try {
            net.forward(result,outputs);
            ImageList batch = new ImageList();
            batch.values.addAll(result);
            return batch;
        }
        catch (RuntimeException e) { for (Mat m: result) m.release(); throw e; }
    }

    private static void histogram(Mat image, Mat mask, Mat out, JSONArray axes) throws JSONException {
        int n = axes.length();
        if (n < 1 || n > 32) throw new IllegalArgumentException("Expected 1 to 32 histogram axes");
        int[] channels = new int[n], bins = new int[n];
        float[] ranges = new float[n*2];
        int remaining = (64<<20) / Float.BYTES;
        for (int i=0; i<n; i++) {
            JSONArray r = axes.getJSONArray(i);
            channels[i] = r.getInt(0);
            bins[i] = r.getInt(1);
            if (bins[i] < 1 || bins[i] > remaining) throw new IllegalArgumentException("Invalid histogram size");
            remaining /= bins[i];
            ranges[2*i] = (float) r.getDouble(2);
            ranges[2*i+1] = (float) r.getDouble(3);
        }
        MatOfInt channelSpec = new MatOfInt(channels), size = new MatOfInt(bins);
        MatOfFloat rangeSpec = new MatOfFloat(ranges);
        Mat selection = mask == null ? new Mat() : mask;
        try { Imgproc.calcHist(Arrays.asList(image),channelSpec,selection,out,size,rangeSpec); }
        finally {
            if (mask == null) selection.release();
            channelSpec.release(); size.release(); rangeSpec.release();
        }
    }

    public static Mat transformMat(String op, Mat a, Mat b, Mat mask, String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        switch (op) {
            case "roi": return a.submat(new Rect(p.getInt(0), p.getInt(1), p.getInt(2), p.getInt(3)));
            case "rotation": return Geometry.getRotationMatrix2D(point(p,0),p.getDouble(2),p.getDouble(3));
            case "kernel": return Imgproc.getStructuringElement(p.getInt(0),size(p,1),point(p,3));
            case "blob": return Dnn.blobFromImage(a,p.getDouble(0),size(p,1),scalar(p.getJSONArray(3)),p.getBoolean(4),p.getBoolean(5),p.getInt(6));
            case "transpose": return a.t();
        }
        Mat out = new Mat();
        try {
            switch (op) {
                case "copy": if (mask == null) a.copyTo(out); else a.copyTo(out,mask); break;
                case "extract": Core.extractChannel(a,out,p.getInt(0)); break;
                case "color": Imgproc.cvtColor(a,out,p.getInt(0),p.getInt(1)); break;
                case "resize":
                    dimensions(p.getInt(1), p.getInt(0), a.type());
                    Imgproc.resize(a,out,size(p,0),p.getDouble(2),p.getDouble(3),p.getInt(4)); break;
                case "convert": a.convertTo(out, p.getInt(0)<0 ? -1 : type(p.getInt(0)), p.getDouble(1),p.getDouble(2)); break;
                case "abs": Core.convertScaleAbs(a,out,p.getDouble(0),p.getDouble(1)); break;
                case "inRange": Core.inRange(a,scalar(p.getJSONArray(0)),scalar(p.getJSONArray(1)),out); break;
                case "threshold": Imgproc.threshold(a,out,p.getDouble(0),p.getDouble(1),p.getInt(2)); break;
                case "adaptive": Imgproc.adaptiveThreshold(a,out,p.getDouble(0),p.getInt(1),p.getInt(2),p.getInt(3),p.getDouble(4)); break;
                case "blur": Imgproc.blur(a,out,size(p,0),point(p,2),p.getInt(4)); break;
                case "gaussian": Imgproc.GaussianBlur(a,out,size(p,0),p.getDouble(2),p.getDouble(3),p.getInt(4)); break;
                case "median": Imgproc.medianBlur(a,out,p.getInt(0)); break;
                case "bilateral": Imgproc.bilateralFilter(a,out,p.getInt(0),p.getDouble(1),p.getDouble(2),p.getInt(3)); break;
                case "morph": Imgproc.morphologyEx(a,out,p.getInt(0),b,point(p,1),p.getInt(3),p.getInt(4)); break;
                case "sobel": Imgproc.Sobel(a,out,p.getInt(0),p.getInt(1),p.getInt(2),p.getInt(3),p.getDouble(4),p.getDouble(5),p.getInt(6)); break;
                case "laplacian": Imgproc.Laplacian(a,out,p.getInt(0),p.getInt(1),p.getDouble(2),p.getDouble(3),p.getInt(4)); break;
                case "canny":
                    if (b == null) Imgproc.Canny(a,out,p.getDouble(0),p.getDouble(1),p.getInt(2),p.getBoolean(3));
                    else Imgproc.Canny(a,b,out,p.getDouble(0),p.getDouble(1),p.getBoolean(3));
                    break;
                case "colormap": if (b == null) Imgproc.applyColorMap(a,out,p.getInt(0)); else Imgproc.applyColorMap(a,out,b); break;
                case "flip": Core.flip(a,out,p.getInt(0)); break;
                case "rotate": Core.rotate(a,out,p.getInt(0)); break;
                case "pyrDown": Imgproc.pyrDown(a,out,size(p,0),p.getInt(2)); break;
                case "pyrUp": Imgproc.pyrUp(a,out,size(p,0),p.getInt(2)); break;
                case "border": Core.copyMakeBorder(a,out,p.getInt(0),p.getInt(1),p.getInt(2),p.getInt(3),p.getInt(4),scalar(p.getJSONArray(5))); break;
                case "affine": Imgproc.warpAffine(a,out,b,size(p,0),p.getInt(2),p.getInt(3),scalar(p.getJSONArray(4))); break;
                case "perspective": Imgproc.warpPerspective(a,out,b,size(p,0),p.getInt(2),p.getInt(3),scalar(p.getJSONArray(4))); break;
                case "add": Core.add(a,b,out); break;
                case "sub": Core.subtract(a,b,out); break;
                case "mul": Core.multiply(a,Scalar.all(p.getDouble(0)),out); break;
                case "absdiff": Core.absdiff(a,b,out); break;
                case "absolute": Core.absdiff(a,Scalar.all(0),out); break;
                case "and": Core.bitwise_and(a,b,out); break;
                case "or": Core.bitwise_or(a,b,out); break;
                case "xor": Core.bitwise_xor(a,b,out); break;
                case "not": Core.bitwise_not(a,out); break;
                case "weighted": Core.addWeighted(a,p.getDouble(0),b,p.getDouble(1),p.getDouble(2),out,p.getInt(3)); break;
                case "transform": Core.transform(a,out,b); break;
                case "perspectiveTransform": Core.perspectiveTransform(a,out,b); break;
                case "scharr": Imgproc.Scharr(a,out,p.getInt(0),p.getInt(1),p.getInt(2),p.getDouble(3),p.getDouble(4),p.getInt(5)); break;
                case "calcHist":
                    histogram(a,mask,out,p);
                    // OpenCV 5 can return a true 1D vector. Legacy scripts index a
                    // single-axis histogram as [bin, 0]. Preserve multi-axis layouts.
                    if (p.length() == 1) {
                        int bins = p.getJSONArray(0).getInt(1);
                        if (out.total() != bins || out.channels() != 1)
                            throw new IllegalStateException("Unexpected histogram size");
                        if (out.dims() != 2 || out.rows() != bins || out.cols() != 1) {
                            Mat column = out.reshape(1, new int[]{bins,1});
                            out.release();
                            return column;
                        }
                    }
                    break;
                case "solve":
                    if (!Core.solve(a,b,out,p.getInt(0))) throw new IllegalArgumentException("Cannot solve singular matrix");
                    break;
                case "normalize":
                    if (mask == null) Core.normalize(a,out,p.getDouble(0),p.getDouble(1),p.getInt(2),p.getInt(3));
                    else Core.normalize(a,out,p.getDouble(0),p.getDouble(1),p.getInt(2),p.getInt(3),mask);
                    break;
                case "reduce": Core.reduce(a,out,p.getInt(0),p.getInt(1),p.getInt(2)); break;
                case "mulSpectrums": Core.mulSpectrums(a,b,out,p.getBoolean(0)?Core.DFT_ROWS:0,p.getBoolean(1)); break;
                case "eigen": if (!Core.eigen(a,out)) throw new IllegalStateException("eigen failed"); break;
                case "dct": Core.dct(a,out,p.getInt(0)); break;
                case "idct": Core.idct(a,out,p.getInt(0)); break;
                case "dft": Core.dft(a,out,p.getInt(0),p.getInt(1)); break;
                case "idft": Core.idft(a,out,p.getInt(0),p.getInt(1)); break;
                case "match":
                    if (mask == null) Imgproc.matchTemplate(a,b,out,p.getInt(0));
                    else Imgproc.matchTemplate(a,b,out,p.getInt(0),mask);
                    break;
                case "equalizeHist": Imgproc.equalizeHist(a,out); break;
                default: throw new IllegalArgumentException("Unknown OpenCV operation: "+op);
            }
            return out;
        } catch (JSONException | RuntimeException e) {
            out.release();
            throw e;
        }
    }

    public static String measure(String op, Mat a, Mat mask, String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        switch (op) {
            case "mean": return new JSONArray((mask == null ? Core.mean(a) : Core.mean(a,mask)).val).toString();
            case "sum": return new JSONArray(Core.sumElems(a).val).toString();
            case "minMaxLoc":
                Core.MinMaxLocResult mm = mask == null ? Core.minMaxLoc(a) : Core.minMaxLoc(a,mask);
                return new JSONArray().put(mm.minVal).put(mm.maxVal).put(mm.minLoc.x).put(mm.minLoc.y)
                        .put(mm.maxLoc.x).put(mm.maxLoc.y).toString();
            case "goodFeaturesToTrack":
                MatOfPoint corners = new MatOfPoint();
                Mat selection = mask == null ? new Mat() : mask;
                try {
                    Features.goodFeaturesToTrack(a, corners, p.getInt(0), p.getDouble(1), p.getDouble(2),
                            selection, p.getInt(3), p.getInt(4), p.getBoolean(5), p.getDouble(6));
                    JSONArray out = new JSONArray();
                    for (Point pt : corners.toArray()) out.put(new JSONArray().put(pt.x).put(pt.y));
                    return out.toString();
                } finally { if (mask == null) selection.release(); corners.release(); }
            case "findNonZero":
                MatOfPoint pts = new MatOfPoint();
                try {
                    Core.findNonZero(a,pts);
                    JSONArray out = new JSONArray();
                    for (Point pt : pts.toArray()) out.put(new JSONArray().put(pt.x).put(pt.y));
                    return out.toString();
                } finally { pts.release(); }
            case "getTextSize":
                int[] baseline = new int[1];
                Size s = Imgproc.getTextSize(p.getString(0),p.getInt(1),p.getDouble(2),p.getInt(3),baseline);
                return new JSONArray().put(s.width).put(s.height).put(baseline[0]).toString();
            default: throw new IllegalArgumentException("Unknown OpenCV measure: "+op);
        }
    }

    public static double norm(Mat a, Mat b, int normType, Mat mask) {
        if (b == null) return mask == null ? Core.norm(a, normType) : Core.norm(a,normType,mask);
        return mask == null ? Core.norm(a,b,normType) : Core.norm(a,b,normType,mask);
    }

    public static void pair(String op, Mat a, Mat b, Mat dst, Mat dst2, boolean degrees) {
        switch (op) {
            case "cartToPolar": Core.cartToPolar(a,b,dst,dst2,degrees); return;
            case "polarToCart": Core.polarToCart(a,b,dst,dst2,degrees); return;
            case "meanStdDev":
                MatOfDouble mean = new MatOfDouble(), std = new MatOfDouble();
                try {
                    if (b == null) Core.meanStdDev(a,mean,std); else Core.meanStdDev(a,mean,std,b);
                    mean.copyTo(dst);
                    std.copyTo(dst2);
                } finally { mean.release(); std.release(); }
                return;
            default: throw new IllegalArgumentException("Unknown OpenCV operation: "+op);
        }
    }
    public static void write(String op, Mat a, Mat b, Mat mask, String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        switch (op) {
            case "setTo":
                if (mask == null) a.setTo(scalar(p)); else a.setTo(scalar(p),mask);
                break;
            case "copyTo": if (mask == null) a.copyTo(b); else a.copyTo(b,mask); break;
            case "accumulate":
                if (mask == null) Imgproc.accumulate(b,a); else Imgproc.accumulate(b,a,mask);
                break;
            case "accumulateSquare":
                if (mask == null) Imgproc.accumulateSquare(b,a); else Imgproc.accumulateSquare(b,a,mask);
                break;
            case "accumulateWeighted":
                if (mask == null) Imgproc.accumulateWeighted(b,a,p.getDouble(0));
                else Imgproc.accumulateWeighted(b,a,p.getDouble(0),mask);
                break;
            case "circle": Imgproc.circle(a,point(p,0),p.getInt(2),scalar(p.getJSONArray(3)),p.getInt(4),p.getInt(5),p.getInt(6)); break;
            case "line": Imgproc.line(a,point(p,0),point(p,2),scalar(p.getJSONArray(4)),p.getInt(5),p.getInt(6),p.getInt(7)); break;
            case "arrow": Imgproc.arrowedLine(a,point(p,0),point(p,2),scalar(p.getJSONArray(4)),p.getInt(5),p.getInt(6),p.getInt(7),p.getDouble(8)); break;
            case "rect": Imgproc.rectangle(a,point(p,0),point(p,2),scalar(p.getJSONArray(4)),p.getInt(5),p.getInt(6),p.getInt(7)); break;
            case "text": Imgproc.putText(a,p.getString(0),point(p,1),p.getInt(3),p.getDouble(4),scalar(p.getJSONArray(5)),p.getInt(6),p.getInt(7),p.getBoolean(8)); break;
            default: throw new IllegalArgumentException("Unknown OpenCV drawing operation: "+op);
        }
    }

    public static void accumulateProduct(Mat a, Mat b, Mat dst, Mat mask) {
        if (mask == null) Imgproc.accumulateProduct(a,b,dst); else Imgproc.accumulateProduct(a,b,dst,mask);
    }
    public static int countNonZero(Mat a) { return Core.countNonZero(a); }
    public static int getNumThreads() { return Core.getNumThreads(); }
    public static void setNumThreads(int count) { Core.setNumThreads(count); }
    public static int getThreadNum() { return Core.getThreadNum(); }
    public static String getBuildInformation() { return Core.getBuildInformation(); }

    public static Mat matrixTransform(String src, String dst, boolean perspective) throws JSONException {
        int count = perspective ? 4 : 3;
        JSONArray a = new JSONArray(src), b = new JSONArray(dst);
        Point[] s = new Point[count], d = new Point[count];
        if (a.length() != count || b.length() != count) throw new IllegalArgumentException("Expected "+count+" points");
        for (int i=0; i<count; i++) {
            s[i] = point(a.getJSONArray(i),0);
            d[i] = point(b.getJSONArray(i),0);
        }
        MatOfPoint2f first = new MatOfPoint2f(s), second = new MatOfPoint2f(d);
        try { return perspective ? Geometry.getPerspectiveTransform(first,second) : Geometry.getAffineTransform(first,second); }
        finally { first.release(); second.release(); }
    }

    public static Feature2D detector(String name, String data) throws JSONException {
        JSONArray p = new JSONArray(data);
        switch (name) {
            case "ORB": return ORB.create(p.getInt(0),(float)p.getDouble(1),p.getInt(2),p.getInt(3),p.getInt(4),p.getInt(5),p.getInt(6),p.getInt(7),p.getInt(8));
            case "SIFT": return SIFT.create(p.getInt(0),p.getInt(1),p.getDouble(2),p.getDouble(3),p.getDouble(4));
            case "FAST": return FastFeatureDetector.create(p.getInt(0),p.getBoolean(1),p.getInt(2));
            case "GFTT": return GFTTDetector.create(p.getInt(0),p.getDouble(1),p.getDouble(2),p.getInt(3),p.getBoolean(4),p.getDouble(5));
            default: throw new IllegalArgumentException("Unknown feature detector: "+name);
        }
    }
    public static String detect(Feature2D detector, Mat image) throws JSONException {
        MatOfKeyPoint keys = new MatOfKeyPoint();
        try {
            detector.detect(image,keys);
            JSONArray out = new JSONArray();
            for (KeyPoint kp : keys.toArray())
                out.put(new JSONArray().put(kp.pt.x).put(kp.pt.y).put(kp.size).put(kp.angle)
                        .put(kp.response).put(kp.octave).put(kp.class_id));
            return out.toString();
        } finally { keys.release(); }
    }
    static KeyPoint[] keyPoints(JSONArray input) throws JSONException {
        KeyPoint[] array = new KeyPoint[input.length()];
        for (int i=0; i<array.length; i++) {
            JSONArray a = input.getJSONArray(i);
            array[i] = new KeyPoint((float)a.getDouble(0),(float)a.getDouble(1),(float)a.getDouble(2),
                    (float)a.getDouble(3),(float)a.getDouble(4),a.getInt(5),a.getInt(6));
        }
        return array;
    }
    public static Mat compute(Feature2D detector, Mat image, String json) throws JSONException {
        MatOfKeyPoint keys = new MatOfKeyPoint(keyPoints(new JSONArray(json)));
        Mat out = new Mat();
        try { detector.compute(image,keys,out); return out; }
        catch (RuntimeException e) { out.release(); throw e; }
        finally { keys.release(); }
    }
    private static JSONArray matches(MatOfDMatch values) throws JSONException {
        JSONArray out = new JSONArray();
        for (DMatch v : values.toArray()) out.put(new JSONArray().put(v.queryIdx).put(v.trainIdx).put(v.distance));
        return out;
    }
    public static String match(Mat a, Mat b, int norm, boolean crossCheck, int k) throws JSONException {
        if (k < 0 || k > b.rows()) throw new IllegalArgumentException("Invalid match count");
        if (a.empty() || b.empty()) return "[]";
        DescriptorMatcher matcher = norm < 0 ? FlannBasedMatcher.create() : BFMatcher.create(norm,crossCheck);
        List<MatOfDMatch> rows = new ArrayList<>();
        try {
            if (k == 0) {
                MatOfDMatch values = new MatOfDMatch();
                rows.add(values);
                matcher.match(a,b,values);
                return matches(values).toString();
            }
            matcher.knnMatch(a,b,rows,k);
            JSONArray out = new JSONArray();
            for (MatOfDMatch row : rows) out.put(matches(row));
            return out.toString();
        } finally {
            for (Mat row : rows) row.release();
            matcher.clear();
        }
    }
}
