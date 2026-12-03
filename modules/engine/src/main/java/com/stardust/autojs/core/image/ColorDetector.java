package com.stardust.autojs.core.image;

/**
 * Created by Stardust on 2017/5/20.
 */

public interface ColorDetector {

    boolean detectsColor(int red, int green, int blue);

    /** Compare packed colors without allocating a detector for a single sample. */
    static boolean matches(int expected, int actual, int threshold, String algorithm) {
        if ("equal".equals(algorithm)) {
            return ((expected ^ actual) & 0x00ffffff) == 0;
        }
        int expectedRed = (expected >>> 16) & 255;
        int actualRed = (actual >>> 16) & 255;
        int dr = actualRed - expectedRed;
        int dg = ((actual >>> 8) & 255) - ((expected >>> 8) & 255);
        int db = (actual & 255) - (expected & 255);
        switch (algorithm) {
            case "diff":
                return DifferenceDetector.withinDistance(dr, dg, db, threshold * 3);
            case "rgb":
                return RGBDistanceDetector.withinDistance(dr, dg, db, threshold * threshold * 3);
            case "rgb+":
                return WeightedRGBDistanceDetector.withinDistance(expectedRed, actualRed, dg, db,
                        threshold * threshold * 8);
            case "hs":
                return matchesHS(expected, actual, threshold);
            default:
                throw new IllegalArgumentException("Unknown algorithm: " + algorithm);
        }
    }

    // Preserve the legacy detector's int/float overload selection at the Rhino bridge.
    static boolean matchesHS(int expected, int actual, int threshold) {
        long base = HSDistanceDetector.getHS((expected >>> 16) & 255, (expected >>> 8) & 255, expected & 255);
        long sample = HSDistanceDetector.getHS((actual >>> 16) & 255, (actual >>> 8) & 255, actual & 255);
        return HSDistanceDetector.withinDistance(base, sample, threshold * 3729600 / 255);
    }

    static boolean matchesHS(int expected, int actual, float similarity) {
        return matchesHS(expected, actual, (int) (1.0f - similarity) * 255);
    }

    abstract class AbstractColorDetector implements ColorDetector {

        protected final int mColor;
        protected final int mR, mG, mB;

        public AbstractColorDetector(int color) {
            mColor = color;
            mR = (color >>> 16) & 255;
            mG = (color >>> 8) & 255;
            mB = color & 255;
        }
    }

    class EqualityDetector extends AbstractColorDetector {


        public EqualityDetector(int color) {
            super(color);
        }

        @Override
        public boolean detectsColor(int red, int green, int blue) {
            return mR == red && mG == green && mB == blue;
        }
    }

    class DifferenceDetector extends AbstractColorDetector {

        private final int mThreshold;

        public DifferenceDetector(int color, int threshold) {
            super(color);
            mThreshold = threshold * 3;
        }


        @Override
        public boolean detectsColor(int R, int G, int B) {
            return withinDistance(R - mR, G - mG, B - mB, mThreshold);
        }

        private static boolean withinDistance(int dr, int dg, int db, int threshold) {
            return Math.abs(dr) + Math.abs(dg) + Math.abs(db) <= threshold;
        }
    }

    class RDistanceDetector extends AbstractColorDetector {

        private final int mThreshold;

        public RDistanceDetector(int color, int threshold) {
            super(color);
            mThreshold = threshold;
        }

        @Override
        public boolean detectsColor(int R, int G, int B) {
            return Math.abs(mR - R) <= mThreshold;
        }
    }

    class RGBDistanceDetector extends AbstractColorDetector {

        private final int mThreshold;

        public RGBDistanceDetector(int color, int threshold) {
            super(color);
            mThreshold = threshold * threshold * 3;
        }

        @Override
        public boolean detectsColor(int R, int G, int B) {
            return withinDistance(R - mR, G - mG, B - mB, mThreshold);
        }

        private static boolean withinDistance(int dr, int dg, int db, int threshold) {
            return dr * dr + dg * dg + db * db <= threshold;
        }
    }

    class WeightedRGBDistanceDetector extends AbstractColorDetector {

        private final int mThreshold;

        public WeightedRGBDistanceDetector(int color, int threshold) {
            super(color);
            mThreshold = threshold * threshold * 8;
        }

        @Override
        public boolean detectsColor(int R, int G, int B) {
            return withinDistance(mR, R, G - mG, B - mB, mThreshold);
        }

        private static boolean withinDistance(int expectedRed, int actualRed, int dg, int db, int threshold) {
            int dr = actualRed - expectedRed;
            double meanR = (expectedRed + actualRed) / 2;
            double weightR = 2 + meanR / 256;
            double weightG = 4.0;
            double weightB = 2 + (255 - meanR) / 256;
            return weightR * dr * dr + weightG * dg * dg + weightB * db * db <= threshold;
        }
    }

    class HDistanceDetector extends AbstractColorDetector {

        private final int mH;
        private final int mThreshold;

        public HDistanceDetector(int color, int threshold) {
            super(color);
            mH = getH(mR, mG, mB);
            mThreshold = threshold;
        }

        @Override
        public boolean detectsColor(int R, int G, int B) {
            return Math.abs(mH - getH(R, G, B)) <= mThreshold;
        }

        private static int getH(int R, int G, int B) {
            int max, min, H;
            if (R > G) {
                min = Math.min(G, B);
                max = Math.max(R, B);
            } else {
                min = Math.min(R, B);
                max = Math.max(G, B);
            }
            if (R == max) {
                H = (G - B) / (max - min) * 60;
            } else if (G == max) {
                H = 120 + (B - R) / (max - min) * 60;
            } else {
                H = 240 + (R - G) / (max - min) * 60;
            }
            if (H < 0) H = H + 360;
            return H;
        }
    }

    class HSDistanceDetector extends AbstractColorDetector {

        private final long mHS;
        private final int mThreshold;

        public HSDistanceDetector(int color, int threshold) {
            super(color);
            mHS = getHS(mR, mG, mB);
            mThreshold = threshold * 3729600 / 255;
        }

        public HSDistanceDetector(int color, float similarity) {
            this(color, (int) (1.0f - similarity) * 255);
        }

        @Override
        public boolean detectsColor(int R, int G, int B) {
            return withinDistance(mHS, getHS(R, G, B), mThreshold);
        }

        private static boolean withinDistance(long base, long sample, int threshold) {
            int dH = (int) sample - (int) base;
            int dS = (int) (sample >> 32) - (int) (base >> 32);
            return dH * dH + dS * dS <= threshold;
        }

        private static long getHS(int R, int G, int B) {
            int max, min, H;
            if (R > G) {
                min = Math.min(G, B);
                max = Math.max(R, B);
            } else {
                min = Math.min(R, B);
                max = Math.max(G, B);
            }
            if (R == max) {
                H = (G - B) / (max - min) * 60;
            } else if (G == max) {
                H = 120 + (B - R) / (max - min) * 60;
            } else {
                H = 240 + (R - G) / (max - min) * 60;
            }
            if (H < 0) H = H + 360;
            int S = (max - min) * 100 / max;
            return H & ((long) S << 32);
        }
    }

}
