package com.stardust.autojs.runtime.api;

import com.stardust.app.GlobalAppContext;
import org.opencv.core.Mat;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

/** Legacy script names backed by the same OpenCV 5 Mat implementation as OpenCvJs. */
public final class OpenCvLegacyJs implements Closeable {
    static {
        OpenCvJs.initialize();
        System.loadLibrary("opencv_compat");
    }

    private long id;
    public OpenCvLegacyJs() { id = nativeOpen(); }
    private static native long nativeOpen();
    private static native void nativeClose(long id);
    public static Mat flattenBlob(Mat m) {
        if (m == null || m.empty() || !m.isContinuous())
            throw new IllegalArgumentException("Expected continuous blob data");
        return m.reshape(1, 1);
    }

    public static Mat reshapeBlob(Mat flat, String sizesJson) throws org.json.JSONException {
        org.json.JSONArray shape = new org.json.JSONArray(sizesJson);
        if (shape.length() < 2 || shape.length() > 16 || flat == null ||
                flat.channels() != 1 || !flat.isContinuous() || flat.empty())
            throw new IllegalArgumentException("Expected 2 to 16 blob dimensions and a continuous buffer");
        int[] dims = new int[shape.length()];
        long count = 1;
        for (int i=0; i<dims.length; i++) {
            int n = shape.getInt(i);
            if (n <= 0 || n != shape.getDouble(i) || count > flat.total() / n)
                throw new IllegalArgumentException("Invalid blob size");
            dims[i] = n;
            count *= n;
        }
        if (count != flat.total()) throw new IllegalArgumentException("Blob element count mismatch");
        return flat.reshape(1, dims);
    }

    private static native String nativeMatCall(long id, String operation, String args, Mat[] matrices);

    @Override public synchronized void close() {
        if (id != 0) {
            nativeClose(id);
            id = 0;
        }
    }

    @Override protected void finalize() throws Throwable {
        try { close(); } finally { super.finalize(); }
    }

    public synchronized String call(String operation, String args, Mat a, Mat b, Mat c, Mat d,
                                     Mat e, Mat f, Mat g, Mat h, Mat x, Mat y, Mat z, Mat w) {
        if (id == 0) throw new IllegalStateException("OpenCV object released");
        // JNI holds these Java references for the whole call, including non-contiguous ROIs.
        return nativeMatCall(id, operation, args, new Mat[]{a,b,c,d,e,f,g,h,x,y,z,w});
    }

    // Android packaging can transparently turn *.xml.gz into a compressed *.xml asset.
    private static InputStream cascade(android.content.res.AssetManager assets, String name) throws IOException {
        String path = "opencv-cascades/" + name;
        try {
            return assets.open(path);
        } catch (FileNotFoundException unexpanded) {
            InputStream raw = assets.open(path + ".gz");
            try {
                return new GZIPInputStream(raw);
            } catch (IOException invalid) {
                raw.close();
                throw invalid;
            }
        }
    }

    /** Unpack only the requested licensed cascade. Atomic rename is safe across script processes. */
    public static synchronized String model(String name) throws IOException {
        if (!name.matches("(haar|lbp)cascade_[a-z0-9_]+[.]xml"))
            throw new IllegalArgumentException("Invalid cascade name");
        android.content.Context app = GlobalAppContext.get();
        File dir = new File(app.getCacheDir(), "opencv-cascades-v1");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw new IOException("Cannot create model cache");
        File xml = new File(dir, name);
        if (xml.length() > 0) return xml.getAbsolutePath();
        File temp = File.createTempFile("model-", ".tmp", dir);
        try {
            try (InputStream in = cascade(app.getAssets(), name);
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) != -1;) out.write(buf,0,n);
            }
            if (!temp.renameTo(xml) && xml.length() == 0)
                throw new IOException("Cannot extract cascade " + name);
            return xml.getAbsolutePath();
        } finally {
            if (temp.exists()) temp.delete();
        }
    }
}
