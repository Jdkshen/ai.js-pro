package com.jdkshen.aijspro.vd;

/** Display geometry shared by the host, PiP and the shell process. */
public final class VdSize {
    public static final int DEFAULT_W = 720;
    public static final int DEFAULT_H = 1591;
    public static final int DEFAULT_DPI = 320;
    public static final int MAX_EDGE = 8192;
    public static final int MAX_PIXELS = 16777216;
    public static final int DPI_MAX = 1600;
    public static final long HANDOFF_TIMEOUT_MS = 700L;

    private final int width;
    private final int height;
    private final int dpi;

    private VdSize(int width, int height, int dpi) {
        if (width <= 0 || height <= 0 || width > MAX_EDGE || height > MAX_EDGE
                || (long) width * height > MAX_PIXELS || dpi <= 0 || dpi > DPI_MAX) {
            throw new IllegalArgumentException("VD_INVALID_SIZE " + width + "x" + height + "@" + dpi);
        }
        this.width = width;
        this.height = height;
        this.dpi = dpi;
    }

    /** Zero means omitted on the wire. Validate the result, including inherited dimensions. */
    public static VdSize resolve(int w, int h, int dpi, int currentWidth, int currentHeight, int currentDpi) {
        boolean hasDisplay = currentWidth > 0;
        return new VdSize(
                w != 0 ? w : (hasDisplay ? currentWidth : DEFAULT_W),
                h != 0 ? h : (hasDisplay ? currentHeight : DEFAULT_H),
                dpi != 0 ? dpi : (hasDisplay ? currentDpi : DEFAULT_DPI));
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getDpi() { return dpi; }

    @Override public boolean equals(Object other) {
        if (!(other instanceof VdSize)) return false;
        VdSize that = (VdSize) other;
        return width == that.width && height == that.height && dpi == that.dpi;
    }

    @Override public int hashCode() {
        return (31 * width + height) * 31 + dpi;
    }

    @Override public String toString() {
        return width + "x" + height + "@" + dpi;
    }
}
