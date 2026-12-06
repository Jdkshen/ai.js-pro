package com.jdkshen.aijspro.ui.floating;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.ContextThemeWrapper;
import android.view.Window;
import android.view.WindowManager;

import androidx.core.graphics.ColorUtils;

import com.afollestad.materialdialogs.Theme;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.theme.dialog.ThemeColorMaterialDialogBuilder;

/** Shared appearance for service-hosted tools, using the same application palette as the host UI. */
public final class FloatingUiStyle {
    public static final int PANEL_RADIUS_DP = 18;
    public static final int INSPECTOR_PANEL_RADIUS_DP = 20;
    public static final int ROW_RADIUS_DP = 12;
    public static final int CONTENT_PADDING_DP = 16;
    public static final int TOUCH_TARGET_DP = 48;
    public static final int TITLE_SP = 16;
    public static final int BODY_SP = 14;
    public static final int SECONDARY_SP = 12;
    private static volatile WorkspacePalette cachedPalette;

    private static final class WorkspacePalette {
        final AppThemePalette source, display;
        WorkspacePalette(AppThemePalette source) {
            this.source = source;
            display = source.withAccent(workspacePrimary(source.isDark));
        }
    }

    private FloatingUiStyle() { }

    public static Context context(Context base) {
        AppThemePalette colors = palette(base);
        // Only override night mode; leave size, font scale, density and orientation inherited.
        Configuration configuration = new Configuration();
        configuration.uiMode = colors.isDark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        return new ContextThemeWrapper(base.createConfigurationContext(configuration), R.style.AppTheme);
    }

    public static AppThemePalette palette(Context context) {
        AppThemePalette source = AppThemeRepository.get(context).getPalette();
        WorkspacePalette cached = cachedPalette;
        if (cached == null || cached.source != source) {
            cached = new WorkspacePalette(source);
            cachedPalette = cached;
        }
        return cached.display;
    }

    /** Same display roles as flutter-ui/lib/app_theme.dart; persisted theme preferences stay intact. */
    public static int workspacePrimary(boolean dark) { return dark ? 0xff80d5d5 : 0xff00696b; }
    // AppTheme's fixed seed 0xff008f91, tonalSpot/contrast=0 (material_color_utilities 0.13).
    public static int workspaceTertiary(boolean dark) { return dark ? 0xffb4c8e9 : 0xff4c5f7c; }
    public static int workspaceSurface(boolean dark) { return dark ? 0xff0e1415 : 0xfff4fbfa; }

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static int dp(Context context, int value) { return dp(context, (float) value); }

    public static int onColor(int background) {
        if (background == workspacePrimary(true)) return 0xff003738;
        if (background == workspacePrimary(false)) return 0xffffffff;
        return CircularMenuPalette.foreground(background);
    }

    /** Text needs more contrast than filled icons, especially with dark-mode teal or light yellow seeds. */
    public static int textAccent(int accent, int background) {
        int source = accent | 0xff000000;
        if (CircularMenuPalette.contrast(source, background) >= 4.5) return source;
        int target = onColor(background);
        for (int step = 1; step <= 16; step++) {
            int blended = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int from = (source >>> shift) & 255, to = (target >>> shift) & 255;
                blended |= Math.round(from + (to - from) * step / 16f) << shift;
            }
            if (CircularMenuPalette.contrast(blended, background) >= 4.5) return blended;
        }
        return target;
    }

    public static int accentText(AppThemePalette colors) { return textAccent(colors.accent, colors.popupBackground); }

    public static GradientDrawable glassPanel(Context context) {
        return inspectorPanel(context, PANEL_RADIUS_DP);
    }

    public static GradientDrawable inspectorPanel(Context context, float radiusDp) {
        AppThemePalette colors = palette(context);
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, glassPanelColors(colors));
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(dp(context, 1), glassPanelBorderColor(colors));
        return drawable;
    }

    public static int[] glassPanelColors(AppThemePalette colors) {
        // Match the detached Flutter panels, with a high-opacity tint for readability over other apps.
        int base = colors.isDark ? 0xff262d30 : 0xfffbfcfc;
        int highlight = ColorUtils.blendARGB(base, colors.accent, colors.isDark ? 0.05f : 0.025f);
        return new int[] {
                ColorUtils.setAlphaComponent(highlight, 250),
                ColorUtils.setAlphaComponent(base, 246)
        };
    }

    public static int glassPanelBorderColor(AppThemePalette colors) {
        return colors.isDark ? 0x30ffffff : 0x38527478;
    }

    public static GradientDrawable surface(Context context, int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radiusDp));
        return drawable;
    }

    public static GradientDrawable rounded(Context context, int color, float radiusDp) {
        return surface(context, color, radiusDp);
    }

    public static GradientDrawable surface(Context context, int color, int radiusDp) {
        return surface(context, color, (float) radiusDp);
    }

    public static GradientDrawable rounded(Context context, int color, int radiusDp) {
        return surface(context, color, (float) radiusDp);
    }

    public static RippleDrawable actionBackground(Context context, int normalColor, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(palette(context).accentMuted),
                surface(context, normalColor, radiusDp), surface(context, 0xffffffff, radiusDp));
    }

    public static RippleDrawable actionBackground(Context context, int normalColor, int radiusDp) {
        return actionBackground(context, normalColor, (float) radiusDp);
    }

    public static ThemeColorMaterialDialogBuilder dialogBuilder(Context base) {
        Context themed = context(base);
        AppThemePalette colors = palette(themed);
        ThemeColorMaterialDialogBuilder builder = new ThemeColorMaterialDialogBuilder(themed);
        builder.theme(colors.isDark ? Theme.DARK : Theme.LIGHT)
                .backgroundColor(colors.popupBackground)
                .titleColor(colors.textPrimary)
                .contentColor(colors.textSecondary)
                .itemsColor(colors.textPrimary)
                .widgetColor(colors.accent)
                .positiveColor(accentText(colors))
                .negativeColor(accentText(colors))
                .neutralColor(accentText(colors));
        return builder;
    }

    /** Configure before attaching the window, so the system does not start its default zoom transition. */
    public static void prepareDialog(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setWindowAnimations(R.style.FloatingToolsWindowAnimations);
        if ((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
            window.setDimAmount(0.28f);
        }
    }

    /** Set the final surface and width before the first frame. Also used to repaint open dialogs. */
    public static void applyDialog(Dialog dialog) {
        applyDialog(dialog, 560);
    }

    static void applyDialog(Dialog dialog, int maxWidthDp) {
        Window window = dialog.getWindow();
        if (window == null) return;
        Context context = dialog.getContext();
        window.setBackgroundDrawable(glassPanel(context));
        window.getDecorView().setClipToOutline(true);
        int width = Math.min(dp(context, maxWidthDp),
                context.getResources().getDisplayMetrics().widthPixels - dp(context, 32));
        if (width > 0 && window.getAttributes().width != width) {
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }
}
