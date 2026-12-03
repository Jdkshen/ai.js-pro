package com.stardust.autojs.core.image;

import java.nio.ByteBuffer;

/**
 * 零拷贝像素视图（三引擎找色性能实测报告 §3 P0-1）。
 *
 * <p>背景：captureScreen / clip 出来的图是 MediaImage（{@code android.media.Image} /
 * ImageReader）后端，{@code getBitmap()} 拿不到像素，用户只能整图调原生 API。
 * {@link ImageWrapper#getPixelBuffer(int, int, int, int)} 对 ImageReader 后端直接返回
 * {@code planes[0].getBuffer()} 的切片视图（不复制），本类只是把「缓冲区 + 几何元数据」
 * 打包出来。
 *
 * <p><b>rowStride 必须返回</b>：ImageReader 的行宽按硬件对齐，通常
 * {@code rowStride > width * pixelStride}；用户若按 {@code width * 4} 算行宽，从第二行起
 * 就会整行错位（报告 §3 P0-1 原文：「不返回用户一定算错行宽」）。
 * 取第 (x, y) 个像素的字节偏移是：
 * <pre>offset = y * rowStride + x * pixelStride</pre>
 *
 * <p><b>生命周期绑在 {@link ImageWrapper} 上</b>：视图不持有 native 内存，只引用来源
 * ImageWrapper；来源 {@code recycle()} 之后本对象 {@link #getBuffer()} 会抛错，
 * 不会再读到已释放的帧（报告 §3 P0-1 风险项）。{@link #release()} 只让 JS 侧提前失效。
 *
 * <p>两种后端语义不同，用 {@link #isCopy()} 区分：
 * <ul>
 *   <li>{@code isCopy() == false}：ImageReader/MediaImage 后端，{@code buffer} 就是
 *       ImageReader 的 native 帧内存（零拷贝）；buffer 已经被 slice 到 rect 起点，
 *       <b>但行间仍按 rowStride 走</b>，绝对下标 = {@code y * rowStride + x * pixelStride}。</li>
 *   <li>{@code isCopy() == true}：Bitmap / OpenCV Mat 后端，只有拷贝这一条路（Bitmap 的像素
 *       本来就在 Java 堆或 native bitmap 内存里，没有对外暴露的 ByteBuffer）；此时
 *       {@code rowStride = width * 4}，数据是 ARGB_8888 小端 int。</li>
 * </ul>
 */
public class PixelBuffer {

    /** ImageReader RGBA_8888 帧：字节序 R,G,B,A（与 android.graphics.PixelFormat.RGBA_8888 同值）。 */
    public static final int FORMAT_RGBA_8888 = 1;
    /** {@code ImageFormat.FLEX_RGBA_8888}（某些设备/窗口截图回这个）。 */
    public static final int FORMAT_FLEX_RGBA_8888 = 0x2A;
    /** Bitmap 后端：按 ARGB_8888 的 int 语义（Android 上 copyPixelsToBuffer 写小端，读完就是 ARGB int）。 */
    public static final int FORMAT_ARGB_8888 = 0x1000;

    private final ImageWrapper mOwner;
    private final ByteBuffer mBuffer;
    private final int mWidth;
    private final int mHeight;
    private final int mRowStride;
    private final int mPixelStride;
    private final int mFormat;
    private final boolean mCopy;
    private volatile boolean mReleased;

    PixelBuffer(ImageWrapper owner, ByteBuffer buffer, int width, int height,
                int rowStride, int pixelStride, int format, boolean copy) {
        mOwner = owner;
        mBuffer = buffer;
        mWidth = width;
        mHeight = height;
        mRowStride = rowStride;
        mPixelStride = pixelStride;
        mFormat = format;
        mCopy = copy;
    }

    /** 像素缓冲区（切片到 rect 起点；绝对下标见类注释）。返回 duplicate，JS 改 position 不影响本对象。 */
    public ByteBuffer getBuffer() {
        ensureUsable();
        return mBuffer.duplicate();
    }

    public int getWidth() {
        ensureUsable();
        return mWidth;
    }

    public int getHeight() {
        ensureUsable();
        return mHeight;
    }

    /** 行宽（字节）。非 MediaImage 后端等于 width * 4，但永远以本字段为准。 */
    public int getRowStride() {
        ensureUsable();
        return mRowStride;
    }

    /** 单个像素占的字节数（RGBA_8888 / ARGB_8888 都是 4）。 */
    public int getPixelStride() {
        ensureUsable();
        return mPixelStride;
    }

    /** 格式码：{@link #FORMAT_RGBA_8888} / {@link #FORMAT_ARGB_8888} / 原始 ImageFormat 值。 */
    public int getFormat() {
        ensureUsable();
        return mFormat;
    }

    /** 格式名，给脚本直接看（报告要求返回里带 format）。 */
    public String getFormatName() {
        ensureUsable();
        switch (mFormat) {
            case FORMAT_RGBA_8888:
                return "RGBA_8888";
            case FORMAT_FLEX_RGBA_8888:
                return "FLEX_RGBA_8888";
            case FORMAT_ARGB_8888:
                return "ARGB_8888";
            default:
                return "UNKNOWN(" + mFormat + ")";
        }
    }

    /** true = 这份视图是拷贝（Bitmap/Mat 后端）；false = ImageReader native 帧（零拷贝）。 */
    public boolean isCopy() {
        ensureUsable();
        return mCopy;
    }

    /** 视图能覆盖到的字节数（含行尾填充）。供 JS 侧做边界检查 / 一次性读全。 */
    public int getLength() {
        ensureUsable();
        return mBuffer.capacity();
    }

    /**
     * 报告 §3 P0-1 的行宽口径：第 (x, y) 个像素相对视图起点的字节偏移。
     * <pre>offset = y * rowStride + x * pixelStride</pre>
     * 单独抽成静态方法是为了能在纯 JVM 上验证行对齐（Android ImageReader 的帧在 JVM 上造不出来）。
     */
    public static int offsetOf(int x, int y, int rowStride, int pixelStride) {
        return y * rowStride + x * pixelStride;
    }

    /** rect 视图需要覆盖的字节数（含每行末尾的 rowStride 对齐填充）。 */
    public static int sliceLength(int width, int height, int rowStride, int pixelStride) {
        return (height - 1) * rowStride + width * pixelStride;
    }

    /** RGBA_8888 帧字节 → ARGB int（pixelStride &lt; 4 时 alpha 记 0xFF）。 */
    public static int rgbaToArgb(ByteBuffer buffer, int offset, int pixelStride) {
        int red = buffer.get(offset) & 0xFF;
        int green = buffer.get(offset + 1) & 0xFF;
        int blue = buffer.get(offset + 2) & 0xFF;
        int alpha = pixelStride >= 4 ? (buffer.get(offset + 3) & 0xFF) : 0xFF;
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    /**
     * 按视图自己的几何读一个像素（ARGB int），语义与 {@code images.pixel(img, x, y)} 一致。
     * 主要给脚本校验 rowStride 算得对不对用：
     * <pre>pb.pixel(x, y) === images.pixel(img, x, y)</pre>
     */
    public int pixel(int x, int y) {
        ensureUsable();
        if (x < 0 || y < 0 || x >= mWidth || y >= mHeight) {
            throw new ArrayIndexOutOfBoundsException("Point (" + x + ", " + y
                    + ") out of bounds of " + mWidth + "x" + mHeight + " pixel buffer");
        }
        int offset = offsetOf(x, y, mRowStride, mPixelStride);
        if (mFormat == FORMAT_ARGB_8888) {
            return mBuffer.getInt(offset);
        }
        return rgbaToArgb(mBuffer, offset, mPixelStride);
    }

    /** JS 侧提前失效（不影响 ImageWrapper 本身；要释放 native 帧请对 img 调 recycle()）。 */
    public void release() {
        mReleased = true;
    }

    public boolean isReleased() {
        return mReleased;
    }

    void ensureUsable() {
        if (mReleased) {
            throw new IllegalStateException("pixelBuffer 已经 release()；要重新取请再次调用 images.pixelBuffer(img)");
        }
        if (mOwner == null || mOwner.isRecycled()) {
            throw new IllegalStateException("pixelBuffer 的来源图片已经 recycle()；视图随图片一起失效");
        }
    }
}
