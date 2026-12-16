package com.stardust.autojs.runtime.api;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.video.TrackerMIL;
import org.opencv.video.TrackerMIL_Params;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.VideoWriter;
import org.opencv.videoio.Videoio;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** File-only video bridge. Never request a camera or fall through to the image sequence backend. */
public final class OpenCvVideoJs {
    private OpenCvVideoJs() {}

    public static String milDefaults() {
        TrackerMIL_Params p = new TrackerMIL_Params();
        return "[" + p.get_samplerInitInRadius() + "," + p.get_samplerSearchWinSize()
                + "," + p.get_samplerTrackInRadius() + "," + p.get_samplerInitMaxNegNum()
                + "," + p.get_samplerTrackMaxPosNum() + "," + p.get_samplerTrackMaxNegNum()
                + "," + p.get_featureSetNumFeatures() + "]";
    }

    /** Validate before allocating candidate windows or asking native Haar to generate features. */
    public static Mil createMil(double init, double search, double track, int initNeg,
                                int trackPos, int trackNeg, int features) {
        // OpenCV 5 ClfMilBoost::init() reads exactly 250 columns regardless of
        // the feature extractor's width. A smaller matrix is unsafe in release builds.
        if (features != 250) throw new IllegalArgumentException("当前 MIL 分类器需要 250 个特征");
        if (!(init >= 1 && init <= 16 && search >= 2 && search <= 48 && track >= 1 && track <= 16
                && 1.5 * init < 2 * search && track + 5 < 1.5 * search))
            throw new IllegalArgumentException("MIL 采样半径或搜索窗口不合法");
        if (initNeg < 1 || initNeg > 100000 || trackPos < 1 || trackPos > 100000
                || trackNeg < 1 || trackNeg > 100000)
            throw new IllegalArgumentException("MIL 样本数需要 1 至 100000 的整数");
        TrackerMIL_Params p = new TrackerMIL_Params();
        p.set_samplerInitInRadius((float) init);
        p.set_samplerSearchWinSize((float) search);
        p.set_samplerTrackInRadius((float) track);
        p.set_samplerInitMaxNegNum(initNeg);
        p.set_samplerTrackMaxPosNum(trackPos);
        p.set_samplerTrackMaxNegNum(trackNeg);
        p.set_featureSetNumFeatures(features);
        return new Mil(p);
    }

    public static final class Mil {
        private final TrackerMIL_Params params;
        private TrackerMIL tracker;
        private int cols, rows;

        private Mil(TrackerMIL_Params params) { this.params = params; }

        private static void validateFrame(Mat frame) {
            if (frame == null || frame.empty() || frame.dims() != 2 || frame.depth() != CvType.CV_8U ||
                    !(frame.channels() == 1 || frame.channels() == 3 || frame.channels() == 4))
                throw new IllegalArgumentException("MIL 需要 8 位灰度、BGR 或 BGRA 图像");
            // Integral image and detection samples are native allocations.
            if ((long) frame.cols() * frame.rows() > 8L * 1024 * 1024)
                throw new IllegalArgumentException("MIL 帧超过 8388608 像素，请先缩小图像");
        }

        // The native implementation uses only channel 0 of the integral image.
        // Extract it first to avoid materializing several full-size float planes.
        private static Mat channel(Mat frame) {
            if (frame.channels() == 1) return frame;
            Mat plane = new Mat();
            try {
                Core.extractChannel(frame, plane, 0);
                return plane;
            } catch (RuntimeException | Error e) {
                plane.release();
                throw e;
            }
        }

        public synchronized void init(Mat frame, int x, int y, int w, int h) {
            validateFrame(frame);
            // Tiny patches can never satisfy the Haar generator's minimum
            // feature area. A full-frame box leaves no negative samples.
            int dx = frame.cols() - w, dy = frame.rows() - h;
            if (w < 8 || h < 8 || x < 0 || y < 0 || dx <= 0 || dy <= 0 || x > dx || y > dy
                    || Math.hypot(Math.max(x, dx - 1 - x), Math.max(y, dy - 1 - y))
                        <= 1.5 * params.get_samplerInitInRadius())
                throw new IllegalArgumentException("MIL 目标需至少 8×8，位于图像内并留有背景采样空间");
            Mat sample = channel(frame);
            try {
                TrackerMIL next = TrackerMIL.create(params);
                next.init(sample, new Rect(x, y, w, h));
                cols = frame.cols();
                rows = frame.rows();
                tracker = next;
            } finally {
                if (sample != frame) sample.release();
            }
        }

        public synchronized String update(Mat frame) {
            if (tracker == null) throw new IllegalStateException("请先初始化 TrackerMIL");
            validateFrame(frame);
            if (frame.cols() != cols || frame.rows() != rows)
                throw new IllegalArgumentException("MIL 跟踪帧尺寸须与初始帧一致");
            Mat sample = channel(frame);
            try {
                Rect box = new Rect();
                if (!tracker.update(sample, box)) throw new IllegalStateException("MIL 未找到目标");
                return "[" + box.x + "," + box.y + "," + box.width + "," + box.height + "]";
            } finally {
                if (sample != frame) sample.release();
            }
        }

        public synchronized void clear() { tracker = null; }
    }

    public static Capture openCapture(String path) throws IOException {
        File file = new File(path);
        if (!file.isFile() || !file.canRead()) throw new IOException("无法读取视频文件 " + path);
        return new Capture(file.getAbsolutePath());
    }

    public static final class Capture {
        private final VideoCapture input = new VideoCapture();
        private final String path;
        private boolean mjpeg;

        private Capture(String path) throws IOException {
            this.path = path;
            open();
        }

        private void open() throws IOException {
            try {
                mjpeg = path.toLowerCase(Locale.ROOT).endsWith(".avi")
                        && input.open(path, Videoio.CAP_OPENCV_MJPEG);
                if (!mjpeg && !input.open(path, Videoio.CAP_ANDROID))
                    throw new IOException("视频格式无法解码或文件损坏 " + path);
            } catch (RuntimeException | IOException e) {
                input.release();
                throw e;
            }
        }

        private void check() {
            if (!input.isOpened()) throw new IllegalStateException("VideoCapture 已释放");
        }

        public synchronized double get(int property) {
            check();
            return input.get(property);
        }

        public synchronized boolean set(int property, double value) {
            check();
            // The built-in MJPEG reader uses this number as an iterator offset.
            if (property == Videoio.CAP_PROP_POS_FRAMES &&
                    (value < 0 || value > Integer.MAX_VALUE || value != Math.floor(value))) {
                throw new IllegalArgumentException("帧位置需要非负整数");
            }
            return input.set(property, value);
        }

        public synchronized void reset() throws IOException {
            check();
            // Android MediaNDK does not implement POS_FRAMES. Reopen for a real rewind.
            if (mjpeg && input.set(Videoio.CAP_PROP_POS_FRAMES, 0)) return;
            input.release();
            open();
        }

        public synchronized Mat read() throws IOException {
            check();
            Mat frame = new Mat();
            try {
                // End of stream is an empty Mat, never a reused previous frame.
                if (!input.read(frame)) frame.release();
                else if (frame.empty()) throw new IOException("视频帧解码失败");
                return frame;
            } catch (RuntimeException | IOException e) {
                frame.release();
                throw e;
            }
        }

        public synchronized void release() { input.release(); }
    }

    public static Writer openWriter(String path, int codec, double fps, int width, int height,
                                    boolean color) throws IOException {
        if (width <= 0 || height <= 0 || width > 65535 || height > 65535
                || (long) width * height > (256L << 20) / 4)
            throw new IllegalArgumentException("视频帧尺寸不合法");
        if (!(fps >= 1 && fps <= 1000000)) throw new IllegalArgumentException("视频帧率不合法");
        String name = path.toLowerCase(Locale.ROOT);
        int backend;
        if (codec == VideoWriter.fourcc('M','J','P','G') && name.endsWith(".avi")) {
            backend = Videoio.CAP_OPENCV_MJPEG;
        } else if (name.endsWith(".mp4") && (codec == VideoWriter.fourcc('H','2','6','4')
                || codec == VideoWriter.fourcc('H','2','6','5')
                || codec == VideoWriter.fourcc('H','2','6','3')
                || codec == VideoWriter.fourcc('M','P','4','V'))) {
            if ((width & 1) != 0 || (height & 1) != 0)
                throw new IllegalArgumentException("MP4 编码需要偶数宽度和高度");
            backend = Videoio.CAP_ANDROID;
        } else {
            throw new IllegalArgumentException("需要 MJPG 的 AVI 文件，或设备支持的 H264/H265/H263/MP4V 的 MP4 文件");
        }
        return new Writer(path, backend, codec, fps, width, height, color);
    }

    public static final class Writer {
        private final VideoWriter output = new VideoWriter();
        private final int width, height, channels;

        private Writer(String path, int backend, int codec, double fps, int width, int height, boolean color)
                throws IOException {
            this.width = width;
            this.height = height;
            channels = color ? 3 : 1;
            try {
                if (!output.open(path, backend, codec, fps, new Size(width, height), color))
                    throw new IOException("无法创建视频，请确认目录权限和设备编码支持 " + path);
            } catch (RuntimeException | IOException e) {
                output.release();
                throw e;
            }
        }

        private void check() {
            if (!output.isOpened()) throw new IllegalStateException("VideoWriter 已释放");
        }

        public synchronized double get(int property) {
            check();
            return output.get(property);
        }

        public synchronized boolean set(int property, double value) {
            check();
            if (property == Videoio.VIDEOWRITER_PROP_QUALITY && !(value >= 0 && value <= 100))
                throw new IllegalArgumentException("视频质量取值范围为 0..100");
            if (property == Videoio.VIDEOWRITER_PROP_NSTRIPES &&
                    (value < -1 || value > height || value != Math.floor(value)))
                throw new IllegalArgumentException("视频条带数不合法");
            return output.set(property, value);
        }

        public synchronized void write(Mat image) throws IOException {
            check();
            if (image.empty() || image.cols() != width || image.rows() != height
                    || image.depth() != CvType.CV_8U || image.channels() != channels)
                throw new IllegalArgumentException("视频帧需要 " + width + "×" + height + " 的 CV_8UC" + channels);
            if (!output.write(image)) throw new IOException("视频帧写入失败");
        }

        public synchronized void release() { output.release(); }
    }
}
