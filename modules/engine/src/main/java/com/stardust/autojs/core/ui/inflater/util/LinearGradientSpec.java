package com.stardust.autojs.core.ui.inflater.util;

import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RoundRectShape;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/** The same bounded, equally spaced stops drive the Studio canvas and script XML. */
public final class LinearGradientSpec {
    private static final String PREFIX = "linear-gradient(";
    private static final Pattern ANGLE = Pattern.compile("[+-]?[0-9]{1,6}(?:\\.[0-9]{1,6})?deg");
    private static final Pattern STOP = Pattern.compile("#[A-Fa-f0-9]{6}|\\$[A-Za-z][A-Za-z0-9_]{0,31}");
    public final double angle;
    public final List<String> colors;

    private LinearGradientSpec(double angle, String[] colors) {
        this.angle = angle;
        this.colors = Collections.unmodifiableList(Arrays.asList(colors));
    }

    public static boolean matches(String css) {
        return css != null && css.startsWith(PREFIX);
    }

    public static LinearGradientSpec parse(String css) {
        if (!matches(css) || css.length() > 512 || !css.endsWith(")"))
            throw new IllegalArgumentException("渐变格式为 linear-gradient(180deg,#7C5CFF,#22D3A6)");
        String[] args = css.substring(PREFIX.length(), css.length() - 1).split(",", -1);
        double degrees = 180;
        int first = 0;
        String head = args[0].trim();
        if (head.endsWith("deg")) {
            if (!ANGLE.matcher(head).matches()) throw new IllegalArgumentException("渐变角度需要数字和 deg");
            degrees = Double.parseDouble(head.substring(0, head.length() - 3));
            first++;
        }
        if (args.length - first < 2 || args.length - first > 8)
            throw new IllegalArgumentException("渐变需要 2 至 8 个颜色");
        String[] colors = new String[args.length - first];
        for (int i = 0; i < colors.length; i++) {
            String value = args[i + first].trim();
            if (!STOP.matcher(value).matches()) throw new IllegalArgumentException(
                    "渐变颜色[" + i + "] 需要 #RRGGBB 或 $变量名");
            colors[i] = value;
        }
        return new LinearGradientSpec(degrees, colors);
    }

    // CSS 0deg points up. Project the full rectangle on the gradient axis;
    // diagonal gradients must not change angle when the component is resized.
    public float[] endpoints(int width, int height) {
        double radians = Math.toRadians(angle);
        double x = Math.sin(radians), y = -Math.cos(radians);
        double half = (Math.abs(x) * width + Math.abs(y) * height) / 2;
        return new float[] { (float)(width / 2d - half * x), (float)(height / 2d - half * y),
                (float)(width / 2d + half * x), (float)(height / 2d + half * y) };
    }

    public ShapeDrawable drawable(float radiusPx) {
        int[] stops = new int[colors.size()];
        for (int i = 0; i < stops.length; i++) {
            String value = colors.get(i);
            if (value.startsWith("$")) throw new IllegalArgumentException("未解析的渐变颜色 " + value);
            stops[i] = Color.parseColor(value);
        }
        float[] corners = new float[8];
        Arrays.fill(corners, radiusPx);
        ShapeDrawable drawable = new ShapeDrawable(new RoundRectShape(corners, null, null));
        drawable.setShaderFactory(new ShapeDrawable.ShaderFactory() {
            @Override public Shader resize(int width, int height) {
                if (width <= 0 || height <= 0) return null;
                float[] p = endpoints(width, height);
                return new LinearGradient(p[0], p[1], p[2], p[3], stops, null, Shader.TileMode.CLAMP);
            }
        });
        return drawable;
    }
}
