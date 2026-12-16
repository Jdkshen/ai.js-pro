// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.*;

final class Frame {
    // Only metadata survives a preview. No Bitmap or open descriptor is cached across sessions.
    static final class Token {
        final int seq, resource, width, height, count, stride, format;
        Token(int seq, int resource, int width, int height, int count) {
            this(seq, resource, width, height, count, 0, -1);
        }
        Token(int seq, int resource, int width, int height, int count, int stride, int format) {
            this.stride = stride;
            this.format = format;
            this.seq = seq;
            this.resource = resource;
            this.width = width;
            this.height = height;
            this.count = count;
        }
        boolean matches(Token other) {
            return other != null && seq == other.seq && resource == other.resource && count == other.count
                    && width == other.width && height == other.height && stride == other.stride && format == other.format;
        }
    }

    final Token token;
    final Bitmap image; // null only for a stable frame already held by the preview client

    Frame(Token token, Bitmap image) {
        this.token = token;
        this.image = image;
    }

    static boolean available(File file) {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            in.seek(36);
            return in.readInt() != 0;
        } catch (IOException e) { return false; }
    }

    static Frame read(File file, Token previous) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            ByteBuffer header = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
            byte[] raw = null;
            // An odd sequence means the compositor is still writing. Avoid
            // four immediate retries against the same incomplete frame.
            long deadline = System.nanoTime() + 45000000L;
            for (int attempt = 0; attempt < 15; ++attempt) {
                if (attempt > 0) {
                    if (System.nanoTime() >= deadline) break;
                    java.util.concurrent.locks.LockSupport.parkNanos(250000L << Math.min(4,attempt-1));
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                }
                in.seek(0);
                in.readFully(header.array());
                int w = header.getInt(8), h = header.getInt(12), stride = header.getInt(16);
                int fmt = header.getInt(20), seq = header.getInt(32), bpp = fmt == 2 ? 2 : 4;
                if ((seq & 1) != 0 || header.getInt(36) == 0) continue;
                if (header.getInt(0) != 0x31424656 || header.getInt(4) != 1 ||
                        w < 64 || h < 64 || w > 4096 || h > 4096 || (long)w*h > 9000000 ||
                        stride < w*bpp || stride > 32768 || (long)stride*h > 40000000 ||
                        header.getInt(24) != 4096 || header.getInt(28) < stride*h ||
                        fmt < 0 || fmt > 3 || header.getInt(40) != 0) throw new IOException("帧缓冲格式异常");
                Token token = new Token(seq, 0, w, h, header.getInt(36), stride, fmt);
                if (token.matches(previous) && in.length() >= 4096L + stride*h) {
                    in.seek(32);
                    if (Integer.reverseBytes(in.readInt()) == seq) return new Frame(token, null);
                    continue;
                }
                if (raw == null || raw.length != stride*h) raw = new byte[stride*h];
                in.seek(4096);
                in.readFully(raw);
                in.seek(32);
                if (Integer.reverseBytes(in.readInt()) != seq) continue;
                return new Frame(token, bitmap(raw, token));
            }
            throw new IOException("NO_FRAME");
        }
    }

    // The seqlock has already validated this private snapshot. On Android arm64
    // ARGB_8888 stores R,G,B,A bytes. Keep the legacy opaque RGB output even if
    // the compositor left alpha undefined. Never mutate or map the live VFB.
    private static Bitmap bitmap(byte[] raw, Token t) {
        int w = t.width, h = t.height, row = w*4;
        Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            if (t.format != 2 && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN && image.getRowBytes() == row) {
                // Compact padded rows in place, forwards: destination never
                // overlaps an unread row. The ordinary RGBA path skips this.
                if (t.stride != row) for (int y=1; y<h; ++y)
                    System.arraycopy(raw, y*t.stride, raw, y*row, row);
                int n = row*h;
                if (t.format == 1) {
                    for (int i=0; i<n; i+=4) {
                        byte b = raw[i];
                        raw[i] = raw[i+2];
                        raw[i+2] = b;
                        raw[i+3] = (byte)255;
                    }
                } else {
                    for (int i=3; i<n; i+=4) raw[i] = (byte)255;
                }
                image.copyPixelsFromBuffer(ByteBuffer.wrap(raw, 0, n));
            } else {
                // RGB565 must preserve the original shift expansion, not the
                // rounded colours of Android's RGB_565 bitmap conversion.
                int[] pixels = new int[32*w];
                int bpp = t.format == 2 ? 2 : 4, r = t.format == 1 ? 2 : 0;
                for (int top=0; top<h; top+=32) {
                    int lines = Math.min(32, h-top);
                    for (int y=0,i=0; y<lines; ++y) for (int x=0,p=(top+y)*t.stride; x<w; ++x,p+=bpp) {
                        if (t.format == 2) {
                            int c = (raw[p]&255) | ((raw[p+1]&255)<<8);
                            pixels[i++] = 0xff000000 | ((c&0xf800)<<8) | ((c&0x7e0)<<5) | ((c&31)<<3);
                        } else {
                            pixels[i++] = 0xff000000 | ((raw[p+r]&255)<<16) | ((raw[p+1]&255)<<8) | (raw[p+2-r]&255);
                        }
                    }
                    image.setPixels(pixels, 0, w, 0, top, w, lines);
                }
            }
            return image;
        } catch (RuntimeException | Error failure) {
            image.recycle();
            throw failure;
        }
    }

    static ParcelFileDescriptor png(File file, File cache) throws IOException {
        return read(file, null).encode(cache);
    }

    ParcelFileDescriptor encode(File cache) throws IOException {
        return encode(cache, false);
    }

    ParcelFileDescriptor encodePreview(File cache) throws IOException {
        return encode(cache, true);
    }

    private ParcelFileDescriptor encode(File cache, boolean fast) throws IOException {
        File temp = null;
        try {
            temp = File.createTempFile("frame", fast ? ".jpg" : ".png", cache);
            try (FileOutputStream out = new FileOutputStream(temp)) {
                Bitmap.CompressFormat format = fast ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
                if (!image.compress(format, fast ? 88 : 100, out)) throw new IOException("截图编码失败");
            }
            return ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
        } finally {
            image.recycle();
            if (temp != null) temp.delete();
        }
    }
}
