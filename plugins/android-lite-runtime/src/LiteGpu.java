// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.locks.LockSupport;
import org.json.JSONException;
import org.json.JSONObject;

/** GPU support is optional. Never label a CPU frame or an unconfirmed start as GPU rendering. */
final class LiteGpu {
    private static native String driver() throws IOException;
    private static native HardwareBuffer colorBuffer(String directory, int resource, int width, int height)
            throws IOException;
    private static final String[] LIBS = {"liblite_gpu.so", "libvine_vk_gfxstream.so",
            "libvine_kumquat.so", "libgfxstream_backend.so", "libc++_shared.so"};
    private String requested = "software", backend = "software", fallback = "", readError = "";
    private JSONObject check;
    private long gpuScreenshots;
    private static final int PNG = 1, JPEG = 2, BITMAP = 3;
    private Frame.Token lastPreview, pendingPreview;
    private int lastPreviewType;

    // The same JNI library provides renameat2, also needed for CPU-only guest sessions.
    // Loading it must not trigger a Vulkan probe or change the renderer selection.
    static void loadBridge(Context context) throws IOException {
        if ("com.jdkshen.aijspro".equals(context.getPackageName())) {
            File lib = LitePayload.require(context);
            System.load(new File(lib, "liblite_gpu.so").getAbsolutePath());
        } else {
            System.loadLibrary("lite_gpu");
        }
    }

    static JSONObject probe(Context context) throws JSONException {
        JSONObject info = new JSONObject().put("available", false);
        boolean host = "com.jdkshen.aijspro".equals(context.getPackageName());
        File lib;
        try {
            lib = host ? LitePayload.require(context) : new File(context.getApplicationInfo().nativeLibraryDir);
        } catch (IOException unavailable) {
            return info.put("reason", unavailable.getMessage());
        }
        for (String name : LIBS) {
            if (host && "libc++_shared.so".equals(name))
                name = "libc++_litevm.so";
            File f = new File(lib, name);
            if (!f.isFile() || f.length() == 0 || (name.equals("libvine_kumquat.so") && !f.canExecute()))
                return info.put("reason", "GPU_LIBRARY_UNAVAILABLE " + name);
        }
        try {
            loadBridge(context);
            String hardware = driver();
            if (hardware == null || hardware.isEmpty()) return info.put("reason", "VULKAN_DEVICE_UNKNOWN");
            return info.put("driver", hardware).put("available", true);
        } catch (LinkageError | IOException | RuntimeException e) {
            return info.put("reason", e.toString());
        }
    }

    String select(Context context, String mode) throws IOException, JSONException {
        if (!mode.equals("software") && !mode.equals("auto") && !mode.equals("gfxstream"))
            throw new IOException("graphics 仅支持 software、auto 或 gfxstream");
        requested = mode;
        readError = fallback = "";
        lastPreview = pendingPreview = null;
        gpuScreenshots = 0;
        check = null;
        backend = "software";
        if (!mode.equals("software")) {
            check = probe(context);
            // Vulkan probing can pass on G925 while the guest ANGLE framebuffer crashes
            // during its first clear. Keep explicit gfxstream available for driver testing.
            String driver = check.optString("driver").toLowerCase(java.util.Locale.ROOT);
            if ("auto".equals(mode) && android.os.Build.VERSION.SDK_INT >= 37 &&
                    (driver.contains("mali-g925") || driver.contains("immortalis-g925"))) {
                fallback("Android 17 的 G925 图形驱动与客体 ANGLE 不兼容，已自动选择软件渲染");
            } else if (check.optBoolean("available")) backend = "gfxstream";
            else fallback = check.optString("reason");
        }
        return backend;
    }

    boolean usesHardware() { return backend.equals("gfxstream"); }

    void fallback(String reason) {
        backend = "software";
        fallback = reason;
        lastPreview = pendingPreview = null;
        gpuScreenshots = 0;
    }

    JSONObject status(File fb) throws JSONException {
        JSONObject result = new JSONObject().put("requested", requested).put("backend", backend)
                .put("fallbackReason", fallback).put("gpuScreenshots", gpuScreenshots)
                .put("readError", readError);
        if (check != null) result.put("probe", check);
        int[] frame = null;
        if (fb != null && fb.isFile()) try (RandomAccessFile in = new RandomAccessFile(fb, "r")) {
            frame = header(in);
        } catch (IOException ignored) { /* File being replaced or not ready yet. */ }
        boolean gpu = frame != null && frame[1] != 0;
        if (frame != null) result.put("frameSeq", Integer.toUnsignedLong(frame[0]));
        return result.put("gpuFrame", gpu).put("frameSource", frame == null ? "none" : gpu ? "gfxstream" : "cpu");
    }

    // VFB1 seqlock. Resource 0 denotes the regular CPU path, even during a GPU boot.
    private static int[] header(RandomAccessFile in) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        in.seek(0);
        in.readFully(h.array());
        int seq = h.getInt(32);
        if ((seq & 1) != 0 || h.getInt(36) == 0) return null;
        in.seek(32);
        if (Integer.reverseBytes(in.readInt()) != seq) return null;
        if (h.getInt(0) != 0x31424656 || h.getInt(4) != 1) throw new IOException("VFB_INVALID_HEADER");
        return new int[]{seq, h.getInt(40), h.getInt(44), h.getInt(48), h.getInt(36), h.getInt(56)};
    }

    private static Frame capture(File fb, Frame.Token previous) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(fb, "rw")) {
            long deadline = SystemClock.elapsedRealtime() + 200;
            do {
                int[] frame = header(in);
                if (frame == null) {
                    LockSupport.parkNanos(1_000_000);
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    continue;
                }
                if (frame[1] == 0) return null;
                int w = frame[2], h = frame[3];
                if (w < 1 || h < 1 || w > 4096 || h > 4096 || (long)w*h > 9000000)
                    throw new IOException("GPU_INVALID_DIMENSIONS");
                Frame.Token token = new Frame.Token(frame[0], frame[1], w, h, frame[4]);
                // A previous successful copy has already acknowledged this exact ColorBuffer.
                if (frame[5] == frame[0] && token.matches(previous)) return new Frame(token, null);
                Bitmap copy;
                try (HardwareBuffer ahb = colorBuffer(fb.getParent(), frame[1], w, h)) {
                    if (ahb == null) throw new IOException("GPU_EMPTY_BUFFER");
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        throw new IOException("GPU 截图需要 Android 10 (API 29) 及以上");
                    }
                    Bitmap image = Bitmap.wrapHardwareBuffer(ahb, ColorSpace.get(ColorSpace.Named.SRGB));
                    if (image == null) throw new IOException("GPU_BITMAP_IMPORT_FAILED");
                    try { copy = image.copy(Bitmap.Config.ARGB_8888, false); }
                    finally { image.recycle(); }
                    if (copy == null) throw new IOException("GPU_BITMAP_READ_FAILED");
                }
                boolean ok = false;
                try {
                    int[] after = header(in);
                    // Don't acknowledge a newer buffer or reuse pixels while a buffer is being rewritten.
                    if (after == null || after[0] != frame[0] || after[1] != frame[1] ||
                            after[2] != w || after[3] != h || after[4] != frame[4]) continue;
                    in.seek(56);
                    in.writeInt(Integer.reverseBytes(frame[0]));
                    ok = true;
                    return new Frame(token, copy);
                } finally { if (!ok) copy.recycle(); }
            } while (SystemClock.elapsedRealtime() < deadline);
            throw new IOException("GPU_FRAME_BUSY");
        }
    }

    ParcelFileDescriptor png(File fb, File cache) throws IOException {
        return encode(readFrame(fb, -1L, 0), cache, false);
    }

    // A caller may skip a preview only while it still owns the image for this session,
    // sequence and format. Switching from JPEG to PNG always delivers lossless pixels.
    Bundle preview(File fb, File cache, long sinceSeq) throws IOException {
        return preview(fb, cache, sinceSeq, false);
    }

    Bundle preview(File fb, File cache, long sinceSeq, boolean fast) throws IOException {
        Frame frame = preparePreview(fb, sinceSeq, fast);
        Bundle result = encodePreview(frame, cache, fast);
        ackPreview(frame, fast);
        return result;
    }

    // Provider lock held for both prepare and ack. GPU producer ACK happens
    // during capture, once the pixels are detached from the ColorBuffer.
    Frame preparePreview(File fb, long sinceSeq, boolean fast) throws IOException {
        Frame frame = readFrame(fb, sinceSeq, fast ? JPEG : PNG);
        pendingPreview = frame.token;
        return frame;
    }

    // Run without the provider lock. Frame.encode* owns and recycles the Bitmap
    // even on failure. Discarded sessions must close any returned descriptor.
    static Bundle encodePreview(Frame frame, File cache, boolean fast) throws IOException {
        String format = fast ? "jpeg" : "png";
        Bundle result = new Bundle();
        result.putString("format", format);
        result.putLong("frameSeq", Integer.toUnsignedLong(frame.token.seq));
        result.putBoolean("unchanged", frame.image == null);
        if (frame.image != null) result.putParcelable(format, encode(frame, cache, fast));
        return result;
    }

    // Only after the provider has rechecked the session. A newer prepare or
    // reset invalidates this token, even when the guest reused a sequence.
    void ackPreview(Frame frame, boolean fast) {
        if (pendingPreview == frame.token) delivered(frame, fast ? JPEG : PNG);
    }

    // Same ownership/ACK rules as encoded previews, without a codec or a file.
    // Caller owns the detached Bitmap and must recycle it after use. Pass -1 if
    // no previous image is held (including after a presentation failure).
    Frame previewFrame(File fb, long sinceSeq) throws IOException {
        Frame frame = readFrame(fb, sinceSeq, BITMAP);
        delivered(frame, BITMAP);
        return frame;
    }

    private void delivered(Frame frame, int type) {
        pendingPreview = null;
        lastPreview = frame.token;
        lastPreviewType = type;
    }

    private Frame readFrame(File fb, long sinceSeq, int type) throws IOException {
        Frame.Token previous = type != 0 && type == lastPreviewType ? lastPreview : null;
        if (previous != null && sinceSeq != Integer.toUnsignedLong(previous.seq)) previous = null;
        try {
            Frame frame = usesHardware() ? capture(fb, previous) : null;
            if (frame == null) frame = Frame.read(fb, previous);
            if (frame.image != null && frame.token.resource != 0) ++gpuScreenshots;
            readError = "";
            return frame;
        } catch (LinkageError | RuntimeException | IOException e) {
            if (type != 0 && ("GPU_FRAME_BUSY".equals(e.getMessage()) || "NO_FRAME".equals(e.getMessage())))
                throw new IOException("NO_FRAME", e);
            throw failure(e);
        }
    }

    private static ParcelFileDescriptor encode(Frame frame, File cache, boolean fast) throws IOException {
        try {
            return fast ? frame.encodePreview(cache) : frame.encode(cache);
        } catch (LinkageError | RuntimeException e) {
            throw new IOException("截图编码失败 " + e, e);
        }
    }

    private IOException failure(Throwable e) {
        if (!usesHardware() && e instanceof IOException) return (IOException)e;
        readError = e.toString();
        return new IOException((usesHardware() ? "GPU 截图失败 " : "截图失败 ") + readError, e);
    }
}
