// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.graphics.Bitmap;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import androidx.test.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Android-only: exercises the actual memfd, Android's premultiplied pixels and FD ownership. */
public class Node24PixelLeaseDeviceTest {
    private static JSONObject action(int id, String name) throws Exception {
        return new JSONObject().put("id", id).put("action", name);
    }

    private static JSONObject value(Node24Images images, JSONObject request) throws Exception {
        JSONObject result = images.handle(request);
        assertTrue(result.optString("error"), result.getBoolean("ok"));
        return result.getJSONObject("value");
    }

    private static boolean release(Node24Images images, String leaseId) throws Exception {
        return images.handle(new JSONObject().put("action", "releasePixels").put("leaseId", leaseId))
                .getBoolean("value");
    }

    private static byte[] readLease(JSONObject lease) throws Exception {
        byte[] bytes = new byte[lease.getInt("bytes")];
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.fromFd(lease.getInt("fd"))) {
            // Test actual immutability including duplicates, not the original open flags.
            try {
                Os.pwrite(descriptor.getFileDescriptor(), new byte[1], 0, 1, 0);
                fail("pixel data must be immutable");
            } catch (ErrnoException expected) {
                assertEquals(OsConstants.EPERM, expected.errno);
            }
            for (long size : new long[]{0, bytes.length + 1L}) {
                try {
                    Os.ftruncate(descriptor.getFileDescriptor(), size);
                    fail("pixel size must be immutable");
                } catch (ErrnoException expected) {
                    assertEquals(OsConstants.EPERM, expected.errno);
                }
            }
            assertEquals(bytes.length, descriptor.getStatSize());
            assertEquals(bytes.length, Os.pread(descriptor.getFileDescriptor(), bytes, 0, bytes.length, 0));
        }
        return bytes;
    }

    @Test public void sameBitmapFileAndLeaseMatchGetPixelAndCannotCrossTasks() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= 30);
        File file = File.createTempFile("n24-pixel-check-", ".bin",
                InstrumentationRegistry.getTargetContext().getCacheDir());
        try (Node24Images images = new Node24Images(); Node24Images other = new Node24Images()) {
            Bitmap bitmap = Bitmap.createBitmap(5, 3, Bitmap.Config.ARGB_8888);
            int id = images.register(bitmap).getInt("id");
            int[] colors = {0xff0000ff, 0xffff0000, 0x802a6cb3, 0x00abcdef, 0xff123456};
            for (int i = 0; i < 15; i++) bitmap.setPixel(i % 5, i / 5, colors[(i + i / 5) % 5]);
            for (int inset : new int[]{0, 1}) {
                int w = 5 - 2 * inset, h = 3 - inset;
                JSONArray roi = new JSONArray().put(inset).put(inset).put(w).put(h);
                ByteBuffer reference = ByteBuffer.allocate(w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) reference.putInt(bitmap.getPixel(x + inset, y + inset));
                }
                JSONObject regular = value(images, action(id, "pixelsToFile")
                        .put("path", file.getAbsolutePath()).put("region", roi));
                assertFalse(regular.has("trace"));
                assertEquals(reference.capacity(), file.length());
                try (FileInputStream input = new FileInputStream(file)) {
                    byte[] raw = new byte[reference.capacity()];
                    assertEquals(raw.length, input.read(raw));
                    assertArrayEquals(reference.array(), raw);
                }
                JSONObject request = action(id, "acquirePixels").put("region", roi).put("trace", true);
                assertFalse(images.handle(request.put("capacity", reference.capacity() - 1)).getBoolean("ok"));
                JSONObject lease = value(images, request.put("capacity", reference.capacity()));
                try {
                    assertEquals("BGRA8", lease.getString("formatDetail"));
                    assertEquals("memfd", lease.getJSONObject("trace").getString("transport"));
                    assertTrue(images.handle(request).getString("error").contains("PIXEL_SHARED_BUSY"));
                    assertFalse(release(other, lease.getString("leaseId")));
                    assertArrayEquals(reference.array(), readLease(lease));
                } finally {
                    assertTrue(release(images, lease.getString("leaseId")));
                }
                assertFalse(release(images, lease.getString("leaseId")));
            }
        } finally {
            if (file.exists()) assertTrue(file.delete());
        }
    }
}
