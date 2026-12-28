package com.jdkshen.aijspro.owndisplay.component;

import android.content.Context;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;

/**
 * Standalone JVM verification. Compile src/main/java and src/test/java with
 * Java 8 and android.jar on the classpath. No Android methods may run here:
 * the SDK jar only contains stubs. The pixel cases use synthetic RGBA data.
 */
public final class OwnDisplayComponentTest {
    private static final int WIDTH = 540;
    private static final int HEIGHT = 840;

    public static void main(String[] args) throws Exception {
        publicContractAndInertFactory();
        paddedPlaneAndColorConversion(false, 4);
        paddedPlaneAndColorConversion(true, 8);
        delayedAndBlankFrames();
        malformedPlanes();
        System.out.println("PASS OwnDisplayComponentTest");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void method(String name, Class<?> result, boolean isStatic,
                               Class<?>... arguments) throws NoSuchMethodException {
        Method m = OwnDisplayComponent.class.getMethod(name, arguments);
        check(m.getReturnType() == result, "return type of " + name);
        check(Modifier.isStatic(m.getModifiers()) == isStatic, "receiver of " + name);
    }

    private static void publicContractAndInertFactory() throws Exception {
        Class<?> type = Class.forName("com.jdkshen.aijspro.owndisplay.component.OwnDisplayComponent");
        check(type.getConstructors().length == 0, "only start creates sessions");
        check("own-display/1.0.0".equals(OwnDisplayComponent.ping()), "version");
        check(OwnDisplayComponent.loadDefault(null, null, null, null) == type, "inert factory");
        method("ping", String.class, true);
        method("loadDefault", Object.class, true, Context.class, Context.class, Object.class, Object.class);
        method("start", type, true, Context.class);
        method("ownerUid", int.class, false);
        method("displayId", int.class, false);
        method("step", int.class, false);
        method("isAlive", boolean.class, false);
        method("frame", byte[].class, false);
        method("advance", void.class, false);
        method("close", void.class, false);
        int count = 0;
        for (Method m : type.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && !m.isSynthetic()) count++;
        }
        check(count == 10, "no additional external entry points");
        check(FramePixels.WIDTH == WIDTH && FramePixels.HEIGHT == HEIGHT
                && FramePixels.DPI == 240 && FramePixels.LIMIT <= 250_000, "fixed geometry and limit");
    }

    private static void mark(ByteBuffer buffer, int row, int stride, FramePixels.Stamp stamp) {
        int y = stamp.top + Math.round(FramePixels.Y * (float) stamp.height / HEIGHT);
        for (int i = 0; i < FramePixels.MARKS; i++) {
            int x = stamp.left + Math.round(FramePixels.x(i) * (float) stamp.width / WIDTH);
            int p = buffer.position() + y * row + x * stride;
            int color = FramePixels.ink(stamp.round, i);
            // Include a small compositor rounding difference.
            buffer.put(p, (byte) ((color >>> 16) + 1));
            buffer.put(p + 1, (byte) (color >>> 8));
            buffer.put(p + 2, (byte) color);
            buffer.put(p + 3, (byte) 255);
        }
    }

    private static void paddedPlaneAndColorConversion(boolean direct, int stride) {
        int row = WIDTH * stride + 76;
        int length = 11 + (HEIGHT - 1) * row + (WIDTH - 1) * stride + 4;
        ByteBuffer buffer = direct ? ByteBuffer.allocateDirect(length) : ByteBuffer.allocate(length);
        buffer.position(11);
        FramePixels.Stamp stamp = new FramePixels.Stamp(31, 6, 12, 528, 800);
        mark(buffer, row, stride, stamp);
        buffer.put(11, (byte) 0xa1).put(12, (byte) 0x28).put(13, (byte) 0x08);
        buffer.put(11 + row + stride + 1, (byte) 0xb5);
        buffer.put(length - 2, (byte) 0xf3);
        ByteBuffer view = buffer.asReadOnlyBuffer();
        int[] pixels = FramePixels.read(view, row, stride, stamp);
        check(view.position() == 11 && view.limit() == length, "source cursor");
        check(pixels != null && pixels.length == WIDTH * HEIGHT, "output geometry");
        check(pixels[0] == 0xffa12808, "RGBA channel order");
        check(pixels[WIDTH + 1] == 0xff00b500, "row and pixel stride");
        check(pixels[pixels.length - 1] == 0xff0000f3, "unpadded last row");
    }

    private static FramePixels.Stamp stamp(int round) {
        return new FramePixels.Stamp(round, 0, 0, WIDTH, HEIGHT);
    }

    private static void delayedAndBlankFrames() {
        int row = WIDTH * 4;
        ByteBuffer data = ByteBuffer.allocate(row * HEIGHT);
        check(FramePixels.read(data, row, 4, null) == null, "no draw");
        check(FramePixels.read(data, row, 4, stamp(0)) == null, "blank compositor frame");
        mark(data, row, 4, stamp(0));
        check(FramePixels.read(data, row, 4, stamp(0)) != null, "first frame");
        for (int next : new int[]{1, 4, 256, 1 << 30, Integer.MAX_VALUE}) {
            check(FramePixels.read(data, row, 4, stamp(next)) == null, "stale frame for " + next);
        }
        mark(data, row, 4, stamp(Integer.MAX_VALUE));
        check(FramePixels.read(data, row, 4, stamp(Integer.MAX_VALUE)) != null, "last round");
        check(FramePixels.read(data, row, 4, stamp(0)) == null, "wrong generation");
    }

    private static void reject(ByteBuffer data, int row, int stride) {
        try {
            FramePixels.read(data, row, stride, stamp(0));
            throw new AssertionError("invalid plane was accepted");
        } catch (IllegalArgumentException expected) {
            // Reject malformed metadata before indexing into the plane.
        }
    }

    private static void malformedPlanes() {
        int row = WIDTH * 4;
        ByteBuffer data = ByteBuffer.allocate(row * HEIGHT);
        reject(data, row, 3);
        reject(data, row - 1, 4);
        reject(data, Integer.MAX_VALUE, Integer.MAX_VALUE);
        data.limit(data.capacity() - 1);
        reject(data, row, 4);
    }
}
