import com.stardust.autojs.core.image.NativeColorSearch;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/** Runs the production JNI bridge against its independent Java fallback, without Android. */
public final class NativeColorSearchCheck {
    private static Method bridge;
    private static int[] nativeFind(int[] pixels, ByteBuffer rgba, int fw, int fh, int stride, int ps,
                                    int color, int[] offsets, int t, int x, int y, int w, int h, int max) throws Exception {
        return (int[]) bridge.invoke(null, pixels, rgba, fw, fh, stride, ps, color, offsets, t, x, y, w, h, max);
    }
    private static void same(int[] expected, int[] actual, String label) {
        if (!Arrays.equals(expected, actual)) throw new AssertionError(label + " mismatch");
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("pass absolute path to standalone native_color_scan JNI library");
        System.load(args[0]);
        for (Method method : NativeColorSearch.class.getDeclaredMethods()) if (method.getName().equals("nativeScan")) bridge = method;
        bridge.setAccessible(true);
        Random random = new Random(0x41a175);
        for (int iteration = 0; iteration < 1000; iteration++) {
            int fw = 1 + random.nextInt(96), fh = 1 + random.nextInt(72);
            int ps = iteration % 3 == 0 ? 3 : iteration % 3 == 1 ? 4 : 8, stride = fw * ps + random.nextInt(19);
            int[] pixels = new int[fw * fh]; ByteBuffer rgba = ByteBuffer.allocateDirect(stride * fh);
            for (int row = 0; row < fh; row++) for (int col = 0; col < fw; col++) {
                int color = random.nextInt(), at = row * stride + col * ps;
                pixels[row * fw + col] = color;
                rgba.put(at, (byte) (color >> 16)); rgba.put(at + 1, (byte) (color >> 8)); rgba.put(at + 2, (byte) color);
                if (ps >= 4) rgba.put(at + 3, (byte) (color >> 24));
            }
            int x = random.nextInt(fw), y = random.nextInt(fh), w = 1 + random.nextInt(fw - x), h = 1 + random.nextInt(fh - y);
            int t = iteration % 7 == 0 ? 255 : iteration % 7 == 1 ? 0 : random.nextInt(306) - 25;
            int max = 1 + random.nextInt(100), color = pixels[random.nextInt(pixels.length)];
            int[] offsets = new int[3 * random.nextInt(10)];
            for (int i = 0; i < offsets.length; i += 3) {
                offsets[i] = random.nextInt(31) - 15; offsets[i + 1] = random.nextInt(31) - 15; offsets[i + 2] = random.nextInt();
            }
            if (iteration % 47 == 0 && offsets.length > 0) offsets[0] = Integer.MIN_VALUE;
            int[] original = pixels.clone();
            int[] expected = NativeColorSearch.find(pixels, fw, fh, color, offsets, t, x, y, w, h, max);
            same(expected, nativeFind(pixels, null, fw, fh, 0, 4, color, offsets, t, x, y, w, h, max), "ARGB JNI " + iteration);
            same(expected, nativeFind(null, rgba, fw, fh, stride, ps, color, offsets, t, x, y, w, h, max), "RGBA JNI " + iteration);
            same(expected, NativeColorSearch.findRgba(rgba, fw, fh, stride, ps, color, offsets, t, x, y, w, h, max), "RGBA fallback " + iteration);
            same(original, pixels, "source mutation");
            int[] b = NativeColorSearch.copyBounds(fw, fh, offsets, x, y, w, h), crop = new int[b[2] * b[3]];
            for (int row = 0; row < b[3]; row++) System.arraycopy(pixels, (b[1] + row) * fw + b[0], crop, row * b[2], b[2]);
            int[] cropped = nativeFind(crop, null, b[2], b[3], 0, 4, color, offsets, t, x - b[0], y - b[1], w, h, max);
            for (int i = 0; i < cropped.length; i += 2) { cropped[i] += b[0]; cropped[i + 1] += b[1]; }
            same(expected, cropped, "ROI halo copy " + iteration);
        }
        System.out.println("PASS 1000 seeded production JNI vs Java fallback: ARGB, direct RGBA, pixelStride3/4/8, row padding, alpha, ROI halo, max, extreme offsets, immutable source");
    }
}
