package com.jdkshen.aijspro.vd;

import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;

/** One per serial worker. Never share a mutable byte array with the published frame. */
final class VdJpegEncoder {
    static final int KEEP_BYTES = 256 * 1024;
    static final class Buffer extends ByteArrayOutputStream {
        Buffer() { super(32 * 1024); }
        boolean reusable() { return buf.length <= KEEP_BYTES; }
    }
    private Buffer spare;
    byte[] encode(Bitmap image, int quality) {
        Buffer bytes = spare == null ? new Buffer() : spare;
        spare = null;
        try {
            if (!image.compress(Bitmap.CompressFormat.JPEG, quality, bytes) || bytes.size() == 0)
                throw new IllegalStateException("JPEG compression failed");
            return bytes.toByteArray();
        } finally {
            if (bytes.reusable()) {
                bytes.reset();
                spare = bytes;
            }
        }
    }
}
