package com.jdkshen.aijspro.ui.floating;

/** Overlay-only semantic colors; independent of Android for contrast verification. */
final class CircularMenuPalette {
    final int primary, onPrimary, recordContainer, onRecordContainer;
    final int danger, onError, surface, onSurface, outline;

    private CircularMenuPalette(int accent, int error, int background) {
        primary = opaque(accent);
        danger = opaque(error);
        surface = opaque(background);
        onPrimary = foreground(primary);
        onError = foreground(danger);
        onSurface = foreground(surface);
        recordContainer = blend(surface, danger, 0.18);
        onRecordContainer = foreground(recordContainer);
        outline = blend(surface, primary, 0.40);
    }

    static CircularMenuPalette from(int accent, int danger, int surface) {
        return new CircularMenuPalette(accent, danger, surface);
    }

    static int foreground(int background) {
        return contrast(0xffffffff, background) >= contrast(0xff000000, background)
                ? 0xffffffff : 0xff000000;
    }

    static double contrast(int first, int second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * channel((color >>> 16) & 255)
                + 0.7152 * channel((color >>> 8) & 255) + 0.0722 * channel(color & 255);
    }

    private static double channel(int value) {
        double c = value / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int opaque(int color) { return color | 0xff000000; }

    private static int blend(int background, int foreground, double alpha) {
        int color = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int channel = (int) Math.round(((background >>> shift) & 255) * (1 - alpha)
                    + ((foreground >>> shift) & 255) * alpha);
            color |= channel << shift;
        }
        return color;
    }
}
