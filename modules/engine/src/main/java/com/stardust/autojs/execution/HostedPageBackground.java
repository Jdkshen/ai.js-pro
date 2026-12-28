package com.stardust.autojs.execution;

import android.app.Activity;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.Keep;

/** Resolve the layer left behind when the page is detached from its Activity. */
@Keep
public final class HostedPageBackground {
    private HostedPageBackground() {}

    private static final int[] ATTRS = {
            android.R.attr.windowBackground, android.R.attr.colorBackground,
            android.R.attr.textColorPrimary
    };

    public static int color(Activity owner) {
        View decor = owner.getWindow() == null ? null : owner.getWindow().peekDecorView();
        Drawable original = decor == null ? null : decor.getBackground();
        if (solid(original)) return ((ColorDrawable) original).getColor();

        // Node's launch window can be transparent while its script has a
        // separate Light or Dark theme. Never use the file manager as a fill.
        TypedArray attrs = owner.getTheme().obtainStyledAttributes(ATTRS);
        try {
            Drawable window = attrs.getDrawable(0);
            if (solid(window)) return ((ColorDrawable) window).getColor();
            int base = attrs.getColor(1, Color.TRANSPARENT);
            if (Color.alpha(base) == 255) return base;
            int text = attrs.getColor(2, Color.BLACK);
            return Color.red(text) * 299 + Color.green(text) * 587 + Color.blue(text) * 114
                    >= 128000 ? 0xff191a24 : Color.WHITE;
        } catch (RuntimeException unsupportedThemeResource) {
            int mode = owner.getResources().getConfiguration().uiMode;
            return (mode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES ? 0xff191a24 : Color.WHITE;
        } finally {
            attrs.recycle();
        }
    }

    private static boolean solid(Drawable drawable) {
        return drawable instanceof ColorDrawable
                && Color.alpha(((ColorDrawable) drawable).getColor()) == 255;
    }
}
