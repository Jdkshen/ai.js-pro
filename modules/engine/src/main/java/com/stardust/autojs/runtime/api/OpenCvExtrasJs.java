package com.stardust.autojs.runtime.api;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.opencv.core.*;
import org.opencv.features.*;
import org.opencv.photo.Photo;
import org.opencv.video.BackgroundSubtractor;
import org.opencv.video.Video;

/** OpenCV 5 extras. The JS caller owns each returned Mat, never JNI output parameters. */
public final class OpenCvExtrasJs {
    private OpenCvExtrasJs() {}

    public static String clusters(String input, int k, int attempts, int criteria, int count,
                                  double epsilon, int flags) throws JSONException {
        JSONArray a = new JSONArray(input);
        if (k < 1 || k > a.length() || attempts < 1 || (flags != Core.KMEANS_PP_CENTERS
                && flags != Core.KMEANS_RANDOM_CENTERS))
            throw new IllegalArgumentException("kmeans needs 1..N centers and random or PP initialization");
        int dim = a.getJSONArray(0).length();
        if (dim != 2 && dim != 3) throw new IllegalArgumentException("Expected 2D or 3D points");
        float[] samples = new float[a.length()*dim];
        for (int i=0; i<a.length(); i++) {
            JSONArray row = a.getJSONArray(i);
            if (row.length()!=dim) throw new IllegalArgumentException("Inconsistent point dimensions");
            for (int j=0; j<dim; j++) samples[i*dim+j] = (float)row.getDouble(j);
        }
        // N x 1 multi-channel also describes one point unambiguously when N == 1.
        Mat data = new Mat(a.length(),1,CvType.makeType(CvType.CV_32F,dim));
        Mat labels = new Mat(), centers = new Mat();
        try {
            data.put(0,0,samples);
            Core.kmeans(data,k,labels,new TermCriteria(criteria,count,epsilon),attempts,flags,centers);
            int[] ids = new int[a.length()];
            float[] values = new float[dim*k];
            labels.get(0,0,ids);
            centers.get(0,0,values);
            JSONArray result = new JSONArray(), groups = new JSONArray();
            for (int i=0; i<k; i++) {
                JSONArray point = new JSONArray();
                for (int j=0; j<dim; j++) point.put(values[i*dim+j]);
                groups.put(point);
            }
            return result.put(new JSONArray(ids)).put(groups).toString();
        } finally { data.release(); labels.release(); centers.release(); }
    }

    public static BackgroundSubtractor subtractor(boolean knn,int history,double threshold,boolean shadows) {
        if (history < 1 || !(threshold>0)) throw new IllegalArgumentException("Invalid background model");
        return knn ? Video.createBackgroundSubtractorKNN(history,threshold,shadows)
                : Video.createBackgroundSubtractorMOG2(history,threshold,shadows);
    }

    public static Mat foreground(BackgroundSubtractor model,Mat image,double rate) {
        if (model==null || image.empty() || (image.channels()!=1 && image.channels()!=3))
            throw new IllegalArgumentException("Expected grayscale or BGR frame");
        Mat mask = new Mat();
        try { model.apply(image,mask,rate); return mask; }
        catch (RuntimeException e) { mask.release(); throw e; }
    }

    public static Mat restore(Mat src,Mat mask,Mat dst,String method,String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        Mat out = new Mat();
        try {
            switch (method) {
                case "inpaint":
                    if (p.getDouble(0)<=0) throw new IllegalArgumentException("Radius must be positive");
                    Photo.inpaint(src,mask,out,p.getDouble(0),p.getInt(1));
                    break;
                case "clone":
                    Photo.seamlessClone(src,dst,mask,new Point(p.getDouble(0),p.getDouble(1)),out,p.getInt(2));
                    break;
                case "denoise":
                    int block = p.getInt(2), search = p.getInt(3);
                    if (block<1 || search<1 || block%2==0 || search%2==0 || block>255 || search>255)
                        throw new IllegalArgumentException("Denoising windows must be odd and in 1..255");
                    Photo.fastNlMeansDenoisingColored(src,out,(float)p.getDouble(0),(float)p.getDouble(1),block,search);
                    break;
                default: throw new IllegalArgumentException("Invalid photo operation");
            }
            return out;
        } catch (RuntimeException | JSONException e) { out.release(); throw e; }
    }

    public static Feature2D blob(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        SimpleBlobDetector_Params p = new SimpleBlobDetector_Params();
        if (!(o.getDouble("thresholdStep")>0) || o.getInt("minRepeatability")<1 ||
                o.getInt("blobColor")<0 || o.getInt("blobColor")>255)
            throw new IllegalArgumentException("Invalid blob parameters");
        p.set_thresholdStep((float)o.getDouble("thresholdStep"));
        p.set_minThreshold((float)o.getDouble("minThreshold"));
        p.set_maxThreshold((float)o.getDouble("maxThreshold"));
        p.set_minRepeatability(o.getInt("minRepeatability"));
        p.set_minDistBetweenBlobs((float)o.getDouble("minDistBetweenBlobs"));
        p.set_filterByColor(o.getBoolean("filterByColor"));
        p.set_blobColor((byte)o.getInt("blobColor"));
        p.set_filterByArea(o.getBoolean("filterByArea"));
        p.set_minArea((float)o.getDouble("minArea"));
        p.set_maxArea((float)o.getDouble("maxArea"));
        p.set_filterByCircularity(o.getBoolean("filterByCircularity"));
        p.set_minCircularity((float)o.getDouble("minCircularity"));
        p.set_maxCircularity((float)o.getDouble("maxCircularity"));
        p.set_filterByInertia(o.getBoolean("filterByInertia"));
        p.set_minInertiaRatio((float)o.getDouble("minInertiaRatio"));
        p.set_maxInertiaRatio((float)o.getDouble("maxInertiaRatio"));
        p.set_filterByConvexity(o.getBoolean("filterByConvexity"));
        p.set_minConvexity((float)o.getDouble("minConvexity"));
        p.set_maxConvexity((float)o.getDouble("maxConvexity"));
        if (p.get_minThreshold()<0 || p.get_maxThreshold()>256 ||
                p.get_maxThreshold()<=p.get_minThreshold() ||
                (p.get_maxThreshold()-p.get_minThreshold()) / p.get_thresholdStep() > 65536)
            throw new IllegalArgumentException("Invalid threshold range");
        return SimpleBlobDetector.create(p);
    }

    public static Mat draw(Mat src,Mat other,String options) throws JSONException {
        JSONArray p = new JSONArray(options);
        Mat out = new Mat();
        MatOfKeyPoint a = new MatOfKeyPoint(), b = new MatOfKeyPoint();
        MatOfDMatch matches = new MatOfDMatch();
        try {
            a.fromArray(OpenCvJs.keyPoints(p.getJSONArray(0)));
            if (other==null) Features.drawKeypoints(src,a,out);
            else {
                b.fromArray(OpenCvJs.keyPoints(p.getJSONArray(1)));
                JSONArray rows=p.getJSONArray(2);
                DMatch[] list = new DMatch[rows.length()];
                for (int i=0; i<list.length; i++) {
                    JSONArray row = rows.getJSONArray(i);
                    int q=row.getInt(0), t=row.getInt(1);
                    if (q<0 || q>=a.total() || t<0 || t>=b.total())
                        throw new IllegalArgumentException("Descriptor match index out of bounds");
                    list[i]=new DMatch(q,t,(float)row.getDouble(2));
                }
                matches.fromArray(list);
                Features.drawMatches(src,a,other,b,matches,out);
            }
            return out;
        } catch (JSONException | RuntimeException e) { out.release(); throw e; }
        finally { a.release(); b.release(); matches.release(); }
    }
}
