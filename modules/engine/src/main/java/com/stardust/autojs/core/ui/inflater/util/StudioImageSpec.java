package com.stardust.autojs.core.ui.inflater.util;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Image identifiers are data, never XML or UI expression syntax. */
public final class StudioImageSpec {
    static final String PREFIX = "studio-image:";
    private static final Pattern RESOURCE = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private StudioImageSpec() {}

    public static boolean resource(String value) {
        return value != null && RESOURCE.matcher(value).matches();
    }

    public static boolean valid(String value) {
        if (value == null || value.isEmpty() || value.length() > 512 || !value.equals(value.trim()))
            return false;
        if (resource(value)) return true;
        if (value.contains(":") || value.contains("\\") || value.contains("//")
                || value.matches("(?s).*\\p{Cntrl}.*")) return false;
        String path = value.startsWith("/") ? value.substring(1)
                : value.startsWith("./") ? value.substring(2) : value;
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals("..") || segment.equals(".")) return false;
        }
        return path.matches("(?i).+\\.(png|jpe?g|webp|bmp|gif|avif|heic|heif)");
    }

    public static boolean mode(String value) {
        return "cover".equals(value) || "contain".equals(value) || "stretch".equals(value);
    }

    public static String encode(String file, String mode, String fill) {
        if (!valid(file) || !mode(mode)) throw new IllegalArgumentException("背景图路径或缩放模式无效");
        StringBuilder data = new StringBuilder(PREFIX).append(mode).append(':');
        for (byte b : file.getBytes(StandardCharsets.UTF_8))
            data.append(HEX[(b >> 4) & 15]).append(HEX[b & 15]);
        return data.append(':').append(fill).toString();
    }

    static String decode(String hex) {
        if (hex.length() > 4096 || (hex.length() & 1) != 0) throw invalid();
        byte[] b = new byte[hex.length()/2];
        for (int i=0; i<b.length; i++) {
            int hi=Character.digit(hex.charAt(i*2),16), lo=Character.digit(hex.charAt(i*2+1),16);
            if (hi<0 || lo<0) throw invalid();
            b[i]=(byte)((hi<<4)|lo);
        }
        String result = new String(b,StandardCharsets.UTF_8);
        if (!valid(result)) throw invalid();
        return result;
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("背景图片参数无效");
    }

    static float[] rect(int w, int h, int sw, int sh, String mode) {
        if ("stretch".equals(mode) || sw<=0 || sh<=0) return new float[]{0,0,w,h};
        float x=w/(float)sw, y=h/(float)sh;
        float scale="contain".equals(mode) ? Math.min(x,y) : Math.max(x,y);
        return new float[]{(w-sw*scale)/2, (h-sh*scale)/2, sw*scale, sh*scale};
    }
}
