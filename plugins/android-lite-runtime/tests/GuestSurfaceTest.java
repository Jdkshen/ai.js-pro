// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Standalone Android test. Requires no VM, storage, overlay permission or active app. */
public final class GuestSurfaceTest {
    private static final int W = 96, H = 144;
    private static final long SEQ = 4294967294L;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private interface Call { void run() throws Exception; }
    private static void expect(String text, Call action) throws Exception {
        try { action.run(); throw new AssertionError("Expected " + text); }
        catch (IOException e) { check(text.equals(e.getMessage()), e.toString()); }
    }
    private static Frame frame(long since) {
        Bitmap pixels = null;
        if (since != SEQ) {
            pixels = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            pixels.eraseColor(0xff00ff00);
            pixels.setPixel(0, 0, 0xffff0000);
            pixels.setPixel(W-1, 0, 0xff0000ff);
            pixels.setPixel(0, H-1, 0xffffffff);
        }
        return new Frame(new Frame.Token((int) SEQ, 0, W, H, 1), pixels);
    }
    private static void checkPost(GuestSurface output, String id, Handler handler) throws Exception {
        try (ImageReader images = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 3)) {
            CountDownLatch ready = new CountDownLatch(1);
            images.setOnImageAvailableListener(r -> ready.countDown(), handler);
            GuestSurface.Sink sink = output.bind(id, W, H, images.getSurface(), GuestSurfaceTest::frame);
            Bundle posted = output.present(sink, SEQ);
            check(!posted.getBoolean("unchanged") && posted.getLong("frameSeq") == SEQ, "fresh attachment");
            check(posted.getInt("width") == W && posted.getInt("height") == H, "frame size");
            check(ready.await(2, TimeUnit.SECONDS), "no posted image");
            try (Image image = images.acquireLatestImage()) {
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer b = plane.getBuffer();
                int right = (W - 1) * plane.getPixelStride();
                int bottom = (H - 1) * plane.getRowStride();
                check((b.get(0) & 255) == 255 && b.get(1) == 0 && b.get(2) == 0, "top left");
                check((b.get(right+2) & 255) == 255 && b.get(right) == 0, "top right");
                check((b.get(bottom) & b.get(bottom+1) & b.get(bottom+2) & 255) == 255, "bottom left");
                int p = bottom + right;
                check(b.get(p) == 0 && (b.get(p+1) & 255) == 255 && b.get(p+2) == 0, "last pixel");
            }
            check(output.present(output.bind(id, W, H, null, null), SEQ).getBoolean("unchanged"), "repeat");
            check(!output.present(sink, -1L).getBoolean("unchanged"), "forced redraw");
            expect("SURFACE_SIZE_CHANGED", () -> output.bind(id, W-1, H, null, null));
            output.release(UUID.randomUUID().toString());
            output.check(sink);
            output.release(id);
            output.release(id);
            expect("SURFACE_REPLACED", () -> output.present(sink, SEQ));
        }
    }
    public static void main(String[] args) throws Exception {
        GuestSurface output = new GuestSurface();
        String id = UUID.randomUUID().toString();
        HandlerThread callbacks = new HandlerThread("test-consumer");
        callbacks.start();
        try {
            Handler handler = new Handler(callbacks.getLooper());
            expect("SURFACE_NOT_ATTACHED", () -> output.bind(id, W, H, null, null));
            checkPost(output, id, handler);
            checkPost(output, id, handler);
            check(output.status().getInt("submitted") == 4 && output.status().getInt("unchanged") == 2, "stats");
            try (ImageReader images = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 3)) {
                CountDownLatch reading = new CountDownLatch(1), done = new CountDownLatch(1);
                GuestSurface.Sink first = output.bind(id, W, H, images.getSurface(), since -> {
                    reading.countDown();
                    try { check(done.await(1, TimeUnit.SECONDS), "read timed out"); }
                    catch (InterruptedException e) { throw new IOException(e); }
                    return frame(since);
                });
                FutureTask<Void> blocked = new FutureTask<>(() -> {
                    expect("SURFACE_REPLACED", () -> output.present(first, -1L)); return null;
                });
                new Thread(blocked).start();
                check(reading.await(1, TimeUnit.SECONDS), "missed read");
                expect("SURFACE_BUSY", () -> output.present(first, -1L));
                output.reset();
                done.countDown();
                blocked.get(2, TimeUnit.SECONDS);
                check(output.status().getInt("submitted") == 0, "old session posted");
            }
            try (ImageReader images = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 3)) {
                GuestSurface.Sink empty = output.bind(id, W, H, images.getSurface(), since -> {
                    throw new IOException("NO_FRAME");
                });
                expect("NO_FRAME", () -> output.present(empty, -1L));
                output.check(empty);
                check(output.status().getInt("noFrame") == 1, "no frame count");
            }
            // Releasing Flutter's consumer just as a frame is submitted used
            // to abort the process on RenderThread, outside a Java catch.
            for (int i = 0; i < 8; ++i) {
                try (ImageReader images = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 3)) {
                    GuestSurface.Sink sink = output.bind(id, W, H, images.getSurface(), GuestSurfaceTest::frame);
                    output.present(sink, -1);
                } finally { output.release(id); }
            }
            checkPost(output, id, handler);
            System.out.println("GuestSurfaceTest OK");
        } finally {
            output.detach();
            callbacks.quitSafely();
        }
    }
}
