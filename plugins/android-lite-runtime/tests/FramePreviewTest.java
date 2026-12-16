// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/** Android standalone smoke test. Pass a writable temp directory to main; no guest needed. */
public final class FramePreviewTest {
    private static final int W = 93, H = 117;

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static void checkPixels(Bitmap image, int[] expected) {
        check(image != null && image.getWidth() == W && image.getHeight() == H, "image size");
        try {
            if (expected == null) return; // JPEG intentionally has no exact pixel contract.
            int[] pixels = new int[W*H];
            image.getPixels(pixels, 0, W, 0, 0, W, H);
            for (int i=0; i<pixels.length; i++) if (pixels[i] != expected[i])
                throw new AssertionError("pixel " + i + ": expected " + Integer.toHexString(expected[i])
                        + ", got " + Integer.toHexString(pixels[i]));
        } finally { image.recycle(); }
    }

    private static void decode(ParcelFileDescriptor fd, int[] expected) throws IOException {
        check(fd != null, "missing descriptor");
        try (ParcelFileDescriptor image = fd) {
            BitmapFactory.Options info = new BitmapFactory.Options();
            Bitmap decoded = BitmapFactory.decodeFileDescriptor(image.getFileDescriptor(), null, info);
            checkPixels(decoded, expected);
            check((expected == null ? "image/jpeg" : "image/png").equals(info.outMimeType), "encoded type");
        }
    }

    private static int[] fixture(File fb, int fmt, int padding) throws IOException {
        int bpp = fmt == 2 ? 2 : 4, stride = W*bpp + padding;
        byte[] raw = new byte[stride*H];
        new Random(1793).nextBytes(raw);
        for (int i=0; i<4; ++i) raw[i] = -1;
        ByteBuffer header = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x31424656).putInt(1).putInt(W).putInt(H).putInt(stride).putInt(fmt)
                .putInt(4096).putInt(raw.length).putInt(-2).putInt(3);
        try (FileOutputStream out = new FileOutputStream(fb)) {
            out.write(header.array());
            out.write(raw);
        }
        // Reference conversion from the original software screenshot path.
        int[] pixels = new int[W*H];
        for (int y=0,i=0; y<H; ++y) for (int x=0,p=y*stride; x<W; ++x,p+=bpp) {
            if (fmt == 2) {
                int c = (raw[p]&255) | ((raw[p+1]&255)<<8);
                pixels[i++] = 0xff000000 | ((c&0xf800)<<8) | ((c&0x7e0)<<5) | ((c&31)<<3);
            } else {
                int r = fmt == 1 ? 2 : 0;
                pixels[i++] = 0xff000000 | ((raw[p+r]&255)<<16) | ((raw[p+1]&255)<<8) | (raw[p+2-r]&255);
            }
        }
        return pixels;
    }

    public static void main(String[] args) throws IOException {
        File cache = new File(args[0]);
        File fb = File.createTempFile("frame-test", ".vfb", cache);
        LiteGpu gpu = new LiteGpu();
        try {
            for (int fmt=0; fmt<4; fmt++) for (int pad : new int[]{0,1,4,68}) {
                int[] expected = fixture(fb, fmt, pad);
                long seq = 4294967294L;
                checkPixels(gpu.previewFrame(fb, -1).image, expected);
                check(gpu.previewFrame(fb, seq).image == null, "unchanged bitmap");
                Bundle jpeg = gpu.preview(fb, cache, seq, true);
                check(jpeg.getLong("frameSeq") == seq && !jpeg.containsKey("png"), "fast sequence");
                decode(jpeg.getParcelable("jpeg"), null);
                Bundle unchanged = gpu.preview(fb, cache, seq, true);
                check(unchanged.getBoolean("unchanged") && !unchanged.containsKey("jpeg"), "unchanged jpeg");
                decode(gpu.png(fb, cache), expected);
                Bundle png = gpu.preview(fb, cache, seq);
                check(!png.containsKey("jpeg") && !png.getBoolean("unchanged"), "format change");
                decode(png.getParcelable("png"), expected);
            }
            System.out.println("FramePreviewTest 16/16 OK");
        } finally { fb.delete(); }
    }
}
