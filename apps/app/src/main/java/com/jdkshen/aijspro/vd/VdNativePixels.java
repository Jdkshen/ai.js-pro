package com.jdkshen.aijspro.vd;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.util.Log;

import com.jdkshen.aijspro.BuildConfig;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Optional pixel operations. The reader owner keeps all buffers and bitmaps live during each call. */
final class VdNativePixels {
    private static final String LIB = "aijs_vdpixels";
    private static boolean attempted;
    private static volatile boolean enabled;
    private static volatile boolean matchesAvailable = true;
    private static volatile boolean regionMatchesAvailable = true;

    private VdNativePixels() {}

    static boolean isEnabled() { return enabled; }

    static synchronized void init(Context context, int ownerAppUid) {
        if (attempted) return;
        attempted = true;
        try {
            if (ownerAppUid == -1) {
                // The external UserService has no authenticated path argument.
                System.loadLibrary(LIB);
            } else {
                // The internal broker's Context belongs to Android, not to AI.js Pro.
                if (context == null || ownerAppUid <= 0) throw new SecurityException("missing owner");
                String pkg = BuildConfig.APPLICATION_ID;
                ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
                if (!pkg.equals(info.packageName) || info.uid != ownerAppUid || info.nativeLibraryDir == null)
                    throw new SecurityException("unexpected owner");
                File dir = new File(info.nativeLibraryDir).getCanonicalFile();
                File lib = new File(dir, System.mapLibraryName(LIB));
                if (!lib.equals(lib.getCanonicalFile()) || !lib.isFile())
                    throw new IOException("missing installed library");
                System.load(lib.getPath());
            }
            enabled = true;
            Log.i("VdNativePixels", "Direct RGBA copy enabled");
        } catch (Exception | LinkageError unavailable) {
            Log.i("VdNativePixels", "Using Java RGBA copy: " + unavailable.getClass().getSimpleName());
        }
    }

    /** Absolute byte offsets. -1 means fall back, 0 copied, 1 equal with no writes. */
    static int copy(ByteBuffer source, int offset, int limit, int stride, int width, int height,
                    Bitmap dst, boolean compare) {
        if (!enabled || source == null || !source.isDirect() || offset < 0 || limit > source.limit()
                || width <= 0 || height <= 0 || stride < (long) width * 4
                || (long) offset + (height - 1L) * stride + width * 4L > limit
                || dst == null || dst.isRecycled() || !dst.isMutable()
                || dst.getConfig() != Bitmap.Config.ARGB_8888) return -1;
        try {
            return nativeCopy(source, offset, limit, stride, width, height, dst, compare);
        } catch (LinkageError incompatible) {
            enabled = false;
            return -1;
        } catch (RuntimeException unsupported) {
            return -1;
        }
    }

    private static boolean readable(Bitmap bitmap) {
        return bitmap != null && !bitmap.isRecycled() && bitmap.getConfig() == Bitmap.Config.ARGB_8888;
    }

    /** Read-only comparison of visible bytes. 1 equal, 0 different, -1 unavailable or invalid. */
    static int matches(ByteBuffer source, int offset, int limit, int stride, int width, int height,
                       Bitmap expected) {
        if (!enabled || !matchesAvailable || source == null || !source.isDirect()
                || offset < 0 || limit > source.limit() || width <= 0 || height <= 0
                || stride < width * 4L || offset + (height - 1L) * stride + width * 4L > limit
                || !readable(expected) || expected.getWidth() != width || expected.getHeight() != height)
            return -1;
        try {
            return nativeMatches(source, offset, limit, stride, width, height, expected);
        } catch (LinkageError incompatible) {
            // Older installed libraries can still copy. Disable only the missing comparison.
            matchesAvailable = false;
            return -1;
        } catch (RuntimeException unsupported) {
            return -1;
        }
    }

    /** Compare the expected-sized region without allocating a crop or modifying either bitmap. */
    static int matches(Bitmap source, int x, int y, Bitmap expected) {
        if (!enabled || !regionMatchesAvailable || x < 0 || y < 0
                || !readable(source) || !readable(expected)
                || x > source.getWidth() - expected.getWidth()
                || y > source.getHeight() - expected.getHeight()) return -1;
        if (source == expected) return 1;
        try {
            return nativeMatchesRegion(source, x, y, expected);
        } catch (LinkageError incompatible) {
            regionMatchesAvailable = false;
            return -1;
        } catch (RuntimeException unsupported) {
            return -1;
        }
    }

    private static native int nativeMatches(ByteBuffer source, int offset, int limit, int stride,
                                            int width, int height, Bitmap expected);
    private static native int nativeMatchesRegion(Bitmap source, int x, int y, Bitmap expected);
    private static native int nativeCopy(ByteBuffer source, int offset, int limit, int stride,
                                         int width, int height, Bitmap dst, boolean compare);
}
