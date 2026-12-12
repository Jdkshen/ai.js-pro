package com.stardust.autojs.core.image;

import android.graphics.Bitmap;
import android.media.Image;
import android.os.Build;

import com.stardust.autojs.core.image.capture.ScreenCaptureFrameLease;
import com.stardust.autojs.core.opencv.Mat;
import com.stardust.autojs.core.opencv.OpenCVHelper;
import com.stardust.pio.UncheckedIOException;

import org.opencv.android.Utils;
import org.opencv.core.CvType;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.function.Function;

import androidx.annotation.RequiresApi;

/**
 * Created by Stardust on 2017/11/25.
 *
 * <p>三种像素后端：OpenCV Mat / Bitmap / ImageReader 帧（{@link Image}，即报告里的
 * 「MediaImage 后端」，captureScreen 与 QuickJS NativeFrame 都来自它）。
 *
 * <p>2026-11-15 三引擎找色实测（报告 §2.4 / §3 P0-1）指出批量像素通道整个不可用：
 * ImageReader 后端的像素只存在于 {@code planes[0].getBuffer()}，转 Bitmap 是整帧拷贝，
 * 而 {@code getBitmap()} 在某些后端为 null。这里补三条路：
 * <ol>
 *   <li>{@link #ofImage(Image)}：老语义不变（立刻拷贝成 Bitmap，调用方负责 close Image）；</li>
 *   <li>{@link #ofImagePlane(Image)}：零拷贝，<b>接管 Image 所有权</b>，{@link #recycle()} 里
 *       {@code Image.close()}（报告 §3 P0-1 要求的生命周期：视图绑到 ImageWrapper）；</li>
 *   <li>{@link #ofBorrowedImagePlane(Image)}：零拷贝但不 close（如 ScreenCapturer 自己缓存并
 *       会 close 的帧），帧失效时由 {@link #ensureFrameUsable()} 抛可读错误而不是崩 native。</li>
 * </ol>
 *
 * <p>{@link #readPixels(int, int, int, int)} / {@link #getPixelBuffer(int, int, int, int)} 对三种后端
 * 都可用；ImageReader 后端是零拷贝（{@link PixelBuffer#isCopy()} == false），Bitmap/Mat 后端
 * 只能拷贝一次（{@code isCopy() == true}），但 rowStride 一定是对的。
 */
public class ImageWrapper {

    private Mat mMat;
    private int mWidth;
    private int mHeight;
    private Bitmap mBitmap;

    // ---- ImageReader / MediaImage 后端（报告 §3 P0-1）----
    /** 来源帧；{@link #mFrameOwned} 为 true 时由本对象 close。 */
    private Image mFrameImage;
    /** planes[0].getBuffer() 的 duplicate（position=0），绝对下标从 0 开始。 */
    private ByteBuffer mFrameBuffer;
    private int mFrameRowStride;
    private int mFramePixelStride;
    private int mFrameFormat;
    private boolean mFrameOwned;
    private ScreenCaptureFrameLease<Image> mCaptureFrame;
    private boolean mMatchedCaptureFrame;
    private TemplateMatching.FrameMatches mFrameMatches;

    {
        // PDF §2.9：$debug.setMemoryLeakDetectionEnabled(true) 后，没有手动 recycle 的图片会被报出来
        com.stardust.autojs.runtime.api.MemoryLeakDetector.watch(this, "Image");
    }

    protected ImageWrapper(Mat mat) {
        mMat = mat;
        mWidth = mat.cols();
        mHeight = mat.rows();
    }

    protected ImageWrapper(Bitmap bitmap) {
        mBitmap = bitmap;
        mWidth = bitmap.getWidth();
        mHeight = bitmap.getHeight();
    }

    protected ImageWrapper(Bitmap bitmap, Mat mat) {
        mBitmap = bitmap;
        mMat = mat;
        mWidth = bitmap.getWidth();
        mHeight = bitmap.getHeight();
    }

    /**
     * ImageReader 帧后端。{@code takeOwnership == true} 时 {@link #recycle()} 会
     * {@code Image.close()}；false 时只借看（帧由别人释放）。
     */
    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    protected ImageWrapper(Image image, boolean takeOwnership) {
        this(image, takeOwnership, image.getPlanes());
    }

    private ImageWrapper(Image image, boolean takeOwnership, Image.Plane[] planes) {
        if (planes == null || planes.length == 0) {
            if (takeOwnership) {
                try {
                    image.close();
                } catch (RuntimeException ignored) {
                }
            }
            throw new IllegalArgumentException("截图帧没有像素平面（planes 为空），无法建立零拷贝像素视图");
        }
        Image.Plane plane = planes[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        if (pixelStride <= 0) {
            if (takeOwnership) {
                try {
                    image.close();
                } catch (RuntimeException ignored) {
                }
            }
            throw new IllegalArgumentException("截图帧的 pixelStride 非法：" + pixelStride);
        }
        mWidth = image.getWidth();
        mHeight = image.getHeight();
        mFrameImage = image;
        mFrameOwned = takeOwnership;
        mFramePixelStride = pixelStride;
        mFrameRowStride = plane.getRowStride();
        mFrameFormat = image.getFormat();
        ByteBuffer view = buffer.duplicate();
        view.clear();
        mFrameBuffer = view;
    }

    public ImageWrapper(int width, int height) {
        this(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888));
    }


    /**
     * 老语义：立刻把 Image 拷成 Bitmap 并返回（Image 由调用方 close）。
     * 想零拷贝请用 {@link #ofImagePlane(Image)}。
     */
    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    public static ImageWrapper ofImage(Image image) {
        if (image == null) {
            return null;
        }
        return new ImageWrapper(toBitmap(image));
    }

    /**
     * 零拷贝 MediaImage 后端：直接持有 ImageReader 的 {@code planes[0].getBuffer()}，
     * <b>接管 Image 所有权</b>（{@link #recycle()} 会 {@code Image.close()}，报告 §3 P0-1 的生命周期要求）。
     *
     * <p>接进 captureScreen 时注意：ScreenCapturer 会自己缓存并 close 同一个 Image，
     * 传进来的帧必须已经不和缓存共享所有权，否则 {@code recycle()} 会把缓存帧关掉
     * （那属于宿主接线，见报告 §3 P0-1「视图生命周期要绑到 ImageWrapper」）。
     */
    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    public static ImageWrapper ofImagePlane(Image image) {
        if (image == null) {
            return null;
        }
        return new ImageWrapper(image, true);
    }

    /** 零拷贝但不接管所有权：帧何时失效由持有方决定（失效后本对象的像素接口会抛错，不崩 native）。 */
    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    public static ImageWrapper ofBorrowedImagePlane(Image image) {
        if (image == null) {
            return null;
        }
        return new ImageWrapper(image, false);
    }

    /** Ordinary MediaProjection screenshot. Direct scans finish before the frame can retire. */
    public static ImageWrapper ofCaptureFrame(ScreenCaptureFrameLease<Image> frame) {
        return frame.read(image -> {
            Image.Plane[] planes = image.getPlanes();
            if (image.getFormat() != PixelBuffer.FORMAT_RGBA_8888 || planes.length == 0
                    || planes[0].getPixelStride() != 4) {
                return ofImage(image);
            }
            ImageWrapper wrapper = new ImageWrapper(image, false, planes);
            wrapper.mCaptureFrame = frame;
            return wrapper;
        });
    }

    boolean isCaptureFrame() {
        return mCaptureFrame != null;
    }

    synchronized int[] findCaptureColors(int color, int[] offsets, int threshold,
                                         int x, int y, int width, int height, int max) {
        ensureNotRecycled();
        if (mBitmap == null) {
            int[] matches = mCaptureFrame.read(image -> {
                int[] direct = BitmapColorSearch.findCapturePlane(mFrameBuffer, mWidth, mHeight,
                        mFrameRowStride, color, offsets, threshold, x, y, width, height, max);
                if (direct == null) mBitmap = toBitmap(image);
                return direct;
            });
            if (matches != null) return matches;
        }
        return BitmapColorSearch.find(mBitmap, color, offsets, threshold, x, y, width, height, max);
    }

    public static ImageWrapper ofMat(Mat mat) {
        if (mat == null) {
            return null;
        }
        return new ImageWrapper(mat);
    }


    public static ImageWrapper ofBitmap(Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        return new ImageWrapper(bitmap);
    }

    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    public static Bitmap toBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        buffer.position(0);
        int pixelStride = plane.getPixelStride();
        int rowPadding = plane.getRowStride() - pixelStride * image.getWidth();
        Bitmap bitmap = Bitmap.createBitmap(image.getWidth() + rowPadding / pixelStride, image.getHeight(), Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(buffer);
        if (rowPadding == 0) {
            return bitmap;
        }
        return Bitmap.createBitmap(bitmap, 0, 0, image.getWidth(), image.getHeight());
    }

    public int getWidth() {
        ensureNotRecycled();
        return mWidth;
    }

    public int getHeight() {
        ensureNotRecycled();
        return mHeight;
    }

    public synchronized Mat getMat() {
        ensureNotRecycled();
        if (mMat == null) {
            Bitmap bitmap = getBitmap();
            if (bitmap != null) {
                mMat = new Mat();
                Utils.bitmapToMat(bitmap, mMat);
            }
        }
        return mMat;
    }

    /** The matching operation and all of its ROI views must finish within this call. */
    synchronized <T> T withMatchingMat(Function<Mat, T> operation) {
        ensureNotRecycled();
        if (mCaptureFrame == null || mBitmap != null || mMat != null
                || !mFrameBuffer.isDirect() || mFrameRowStride < 4L * mWidth
                || (long) mFrameRowStride * mHeight > mFrameBuffer.capacity()) {
            return operation.apply(getMat());
        }
        return mCaptureFrame.read(frame -> {
            if (mCaptureFrame.isExposed()) {
                ensureFrameUsable();
            }
            Mat view;
            try {
                view = new Mat(mHeight, mWidth, CvType.CV_8UC4, mFrameBuffer, mFrameRowStride);
            } catch (LinkageError olderOpenCv) {
                return operation.apply(getMat());
            }
            try {
                return operation.apply(view);
            } finally {
                OpenCVHelper.release(view);
            }
        });
    }

    // Only invoked within withMatchingMat(), while this wrapper holds its frame lease.
    TemplateMatching.FrameMatches frameMatchCache() {
        if (mCaptureFrame == null || mMat != null || mBitmap != null) return null;
        if (mCaptureFrame.isExposed()) {
            mFrameMatches = null;
            return null;
        }
        if (!mMatchedCaptureFrame) {
            mMatchedCaptureFrame = true;
            return null;
        }
        if (mFrameMatches == null) mFrameMatches = new TemplateMatching.FrameMatches();
        return mFrameMatches;
    }

    public synchronized void saveTo(String path) {
        ensureNotRecycled();
        if (mBitmap != null) {
            try {
                mBitmap.compress(Bitmap.CompressFormat.PNG, 100, new FileOutputStream(path));
            } catch (FileNotFoundException e) {
                throw new UncheckedIOException(e);
            }
            return;
        }
        if (mMat != null) {
            Imgcodecs.imwrite(path, mMat);
            return;
        }
        Bitmap bitmap = getBitmap();
        if (bitmap == null) {
            throw new IllegalStateException("image has no saveable backend");
        }
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, new FileOutputStream(path));
        } catch (FileNotFoundException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized int pixel(int x, int y) {
        ensureNotRecycled();
        if (x < 0 || y < 0 || x >= mWidth || y >= mHeight) {
            throw new ArrayIndexOutOfBoundsException("Point (" + x + ", " + y
                    + ") out of bounds of " + mWidth + "x" + mHeight);
        }
        if (mCaptureFrame != null) return getBitmap().getPixel(x, y);
        // MediaImage 后端快路径：直接从帧缓冲区按 rowStride/pixelStride 取（不整帧转 Bitmap）
        if (mFrameBuffer != null) {
            ensureFrameUsable();
            ensureRgbaFrame();
            int offset = PixelBuffer.offsetOf(x, y, mFrameRowStride, mFramePixelStride);
            return PixelBuffer.rgbaToArgb(mFrameBuffer, offset, mFramePixelStride);
        }
        if (mBitmap != null) {
            return mBitmap.getPixel(x, y);
        }
        // OpenCV indexes pixels by row, column; the script API takes x, y.
        double[] channels = mMat.get(y, x);
        if (channels == null) {
            throw new IllegalStateException("No pixel at (" + x + ", " + y + ")");
        }
        switch (channels.length) {
            case 1:
                int gray = (int) channels[0];
                return 0xff000000 | (gray << 16) | (gray << 8) | gray;
            case 3:
                return 0xff000000 | ((int) channels[0] << 16)
                        | ((int) channels[1] << 8) | (int) channels[2];
            case 4:
                return ((int) channels[3] << 24) | ((int) channels[0] << 16)
                        | ((int) channels[1] << 8) | (int) channels[2];
            default:
                throw new IllegalStateException("Unsupported image channel count: " + channels.length);
        }
    }

    /**
     * 批量读像素（报告 §3 P0-1）：三种后端都可用，返回 ARGB int 数组（行优先、无行填充）。
     *
     * <p>对 MediaImage 后端逐行按 rowStride 跳过对齐填充，不再走「编码 PNG → 解码」往返。
     */
    public synchronized int[] readPixels(int x, int y, int width, int height) {
        ensureNotRecycled();
        checkRect(x, y, width, height);
        int[] out = new int[width * height];
        if (mFrameBuffer != null && mCaptureFrame == null) {
            ensureFrameUsable();
            ensureRgbaFrame();
            int index = 0;
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width; column++) {
                    int offset = PixelBuffer.offsetOf(x + column, y + row, mFrameRowStride, mFramePixelStride);
                    out[index++] = PixelBuffer.rgbaToArgb(mFrameBuffer, offset, mFramePixelStride);
                }
            }
            return out;
        }
        Bitmap bitmap = getBitmap();
        if (bitmap == null) {
            throw new IllegalStateException("image has no readable pixel backend");
        }
        bitmap.getPixels(out, 0, width, x, y, width, height);
        return out;
    }

    /**
     * 零拷贝像素视图（报告 §3 P0-1）：MediaImage 后端返回 ImageReader native 帧的切片，
     * 不复制；Bitmap/Mat 后端返回一次拷贝（{@link PixelBuffer#isCopy()} == true）。
     *
     * <p>返回值**一定带 rowStride**，脚本不能按 width * 4 猜行宽。
     */
    public synchronized PixelBuffer getPixelBuffer(int x, int y, int width, int height) {
        ensureNotRecycled();
        checkRect(x, y, width, height);
        if (mFrameBuffer != null && mCaptureFrame == null) {
            ensureFrameUsable();
            ensureRgbaFrame();
            int origin = PixelBuffer.offsetOf(x, y, mFrameRowStride, mFramePixelStride);
            int end = origin + PixelBuffer.sliceLength(width, height, mFrameRowStride, mFramePixelStride);
            ByteBuffer view = mFrameBuffer.duplicate();
            view.clear();
            if (origin < 0 || end > view.capacity()) {
                throw new IllegalStateException("帧缓冲区容量不足（需要 " + end + " 字节，实际 "
                        + view.capacity() + "）；行宽 rowStride=" + mFrameRowStride);
            }
            view.position(origin);
            view.limit(end);
            // slice() 让视图的绝对下标从 rect 起点算起：offset = y * rowStride + x * pixelStride
            return new PixelBuffer(this, view.slice(), width, height,
                    mFrameRowStride, mFramePixelStride, PixelBuffer.FORMAT_RGBA_8888, false);
        }
        Bitmap bitmap = getBitmap();
        if (bitmap == null) {
            throw new IllegalStateException("image has no readable pixel backend");
        }
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, x, y, width, height);
        ByteBuffer copy = ByteBuffer.allocateDirect(width * height * 4);
        copy.asIntBuffer().put(pixels);
        copy.clear();
        return new PixelBuffer(this, copy, width, height, width * 4, 4,
                PixelBuffer.FORMAT_ARGB_8888, true);
    }

    /** True when getPixelBuffer exposes the frame directly. */
    public boolean isZeroCopy() {
        return mFrameBuffer != null && mCaptureFrame == null;
    }

    /** 帧的行宽（字节）；非帧后端返回 -1（用 {@link #getPixelBuffer} 拿准确值）。 */
    public int getFrameRowStride() {
        return isZeroCopy() ? mFrameRowStride : -1;
    }

    /** 帧的像素间距（字节）；非帧后端返回 -1。 */
    public int getFramePixelStride() {
        return isZeroCopy() ? mFramePixelStride : -1;
    }

    public int getFrameFormat() {
        return isZeroCopy() ? mFrameFormat : -1;
    }

    public synchronized Bitmap getBitmap() {
        ensureNotRecycled();
        if (mBitmap != null) {
            return mBitmap;
        }
        if (mCaptureFrame != null) {
            mFrameMatches = null;
            mBitmap = mCaptureFrame.read(ImageWrapper::toBitmap);
            return mBitmap;
        }
        if (mFrameBuffer != null) {
            mBitmap = bitmapFromFrame();
            return mBitmap;
        }
        if (mMat != null) {
            mBitmap = Bitmap.createBitmap(mMat.width(), mMat.height(), Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(mMat, mBitmap);
        }
        return mBitmap;
    }

    public synchronized void recycle() {
        if (mBitmap != null) {
            mBitmap.recycle();
            mBitmap = null;
        }
        if (mMat != null) {
            OpenCVHelper.release(mMat);
            mMat = null;
        }
        Image frame = mFrameImage;
        boolean owned = mFrameOwned;
        mFrameImage = null;
        mFrameBuffer = null;
        mFrameOwned = false;
        mCaptureFrame = null;
        mFrameMatches = null;
        if (frame != null && owned) {
            try {
                frame.close();
            } catch (RuntimeException ignored) {
                // 帧可能已经被宿主（ScreenCapturer / 系统）关掉。
            }
        }
        com.stardust.autojs.runtime.api.MemoryLeakDetector.markRecycled(this);
    }

    public boolean isRecycled() {
        return mBitmap == null && mMat == null && mFrameBuffer == null && mFrameImage == null;
    }

    public void ensureNotRecycled() {
        if (isRecycled())
            throw new IllegalStateException("image has been recycled");
    }

    public synchronized ImageWrapper clone() {
        ensureNotRecycled();
        if (mCaptureFrame != null) {
            getBitmap();
        } else if (mFrameBuffer != null) {
            Bitmap bitmap = getBitmap();
            if (bitmap != null) {
                return ImageWrapper.ofBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, true));
            }
        }
        if (mBitmap == null) {
            return ImageWrapper.ofMat(mMat.clone());
        }
        if (mMat == null) {
            return ImageWrapper.ofBitmap(mBitmap.copy(mBitmap.getConfig(), true));
        }
        return new ImageWrapper(mBitmap.copy(mBitmap.getConfig(), true), mMat.clone());
    }

    private void checkRect(int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("region size must be positive: " + width + "x" + height);
        }
        if (x < 0 || y < 0 || x + width > mWidth || y + height > mHeight) {
            throw new ArrayIndexOutOfBoundsException("Region (" + x + ", " + y + ", " + width
                    + ", " + height + ") out of bounds of " + mWidth + "x" + mHeight);
        }
    }

    /** 帧被宿主的 ScreenCapturer / 系统关掉后 {@code getWidth()} 会抛错，这里换成可读的提示。 */
    private void ensureFrameUsable() {
        Image frame = mFrameImage;
        if (frame == null || mFrameBuffer == null) {
            throw new IllegalStateException("image has no ImageReader frame buffer");
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            frame.getWidth();
        } catch (IllegalStateException closed) {
            throw new IllegalStateException("截图帧已失效（ImageReader 帧已被宿主释放）；请重新 captureScreen 再取像素", closed);
        }
    }

    /** 只支持 RGBA_8888 / FLEX_RGBA_8888；YUV 等格式明确报错，不做错误的字节解读。 */
    private void ensureRgbaFrame() {
        int format = mFrameFormat;
        if (format != PixelBuffer.FORMAT_RGBA_8888 && format != PixelBuffer.FORMAT_FLEX_RGBA_8888) {
            throw new IllegalStateException("不支持的截图帧格式：" + format
                    + "（只支持 RGBA_8888/FLEX_RGBA_8888，无法按 RGBA 解读像素）");
        }
    }

    /** ImageReader 帧 → Bitmap（这是拷贝路径，只在需要 Bitmap 的旧 API 上兜底）。 */
    private Bitmap bitmapFromFrame() {
        ensureFrameUsable();
        ensureRgbaFrame();
        if (mFramePixelStride == 4) {
            int rowPadding = mFrameRowStride - mFramePixelStride * mWidth;
            if (rowPadding == 0) {
                ByteBuffer buffer = mFrameBuffer.duplicate();
                buffer.clear();
                int needed = mWidth * 4 * mHeight;
                if (needed <= buffer.capacity()) {
                    buffer.limit(needed);
                    Bitmap bitmap = Bitmap.createBitmap(mWidth, mHeight, Bitmap.Config.ARGB_8888);
                    bitmap.copyPixelsFromBuffer(buffer);
                    return bitmap;
                }
            } else if (rowPadding > 0 && mFrameRowStride % 4 == 0) {
                int paddedWidth = mFrameRowStride / 4;
                ByteBuffer buffer = mFrameBuffer.duplicate();
                buffer.clear();
                int needed = paddedWidth * 4 * mHeight;
                if (needed <= buffer.capacity()) {
                    buffer.limit(needed);
                    Bitmap padded = Bitmap.createBitmap(paddedWidth, mHeight, Bitmap.Config.ARGB_8888);
                    padded.copyPixelsFromBuffer(buffer);
                    Bitmap cropped = Bitmap.createBitmap(padded, 0, 0, mWidth, mHeight);
                    padded.recycle();
                    return cropped;
                }
            }
        }
        int[] pixels = readPixels(0, 0, mWidth, mHeight);
        return Bitmap.createBitmap(pixels, mWidth, mHeight, Bitmap.Config.ARGB_8888);
    }
}
