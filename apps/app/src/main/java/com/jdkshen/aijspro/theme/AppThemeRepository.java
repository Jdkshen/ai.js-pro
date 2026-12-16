package com.jdkshen.aijspro.theme;

import android.content.Context;
import android.content.ComponentCallbacks;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.app.UiModeManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;

import com.aijs.editor.theme.WorkspaceColors;
import com.stardust.theme.ThemeColor;
import com.stardust.theme.ThemeColorManager;

import java.util.List;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Single source of truth for the app theme state.
 * Produces immutable {@link AppThemePalette} and broadcasts changes to listeners.
 */
public final class AppThemeRepository {

    public interface ThemeListener {
        void onThemeChanged(AppThemePalette palette);
    }

    private static volatile AppThemeRepository sInstance;

    private final Context mAppContext;
    private final SharedPreferences mPrefs;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<ThemeListener> mListeners = new CopyOnWriteArrayList<>();

    private static final String KEY_NIGHT_MODE = "key_night_mode";
    private static final String KEY_ACCENT_COLOR = "app_theme_accent_color";
    private static final String KEY_THEME_MODE = "app_theme_mode"; // 0=follow, 1=light, 2=dark

    private volatile AppThemePalette mCurrentPalette;
    private int mPlatformNightMode = Integer.MIN_VALUE;
    private final SharedPreferences.OnSharedPreferenceChangeListener mPreferenceListener = (prefs, key) -> {
        if (KEY_NIGHT_MODE.equals(key) || "follow_system_theme".equals(key)
                || KEY_ACCENT_COLOR.equals(key)) refreshFromLegacyTheme();
    };
    private final Runnable mNotifyListeners = () -> {
        AppThemePalette palette = mCurrentPalette;
        for (ThemeListener listener : mListeners) listener.onThemeChanged(palette);
    };

    private AppThemeRepository(Context context) {
        mAppContext = context.getApplicationContext();
        mPrefs = PreferenceManager.getDefaultSharedPreferences(mAppContext);
        mCurrentPalette = buildPalette();
        mPrefs.registerOnSharedPreferenceChangeListener(mPreferenceListener);
        mAppContext.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration configuration) {
                refreshSystemAppearance();
            }
            @Override public void onLowMemory() { }
        });
        syncPlatformAppearance();
    }

    public static AppThemeRepository get(Context context) {
        if (sInstance == null) {
            synchronized (AppThemeRepository.class) {
                if (sInstance == null) {
                    sInstance = new AppThemeRepository(context);
                }
            }
        }
        return sInstance;
    }

    /** Renderer IPC applies the main process palette without changing persisted preferences. */
    public void applyRemotePalette(boolean dark, int accent) {
        AppThemePalette palette = dark ? AppThemePalette.dark(accent) : AppThemePalette.light(accent);
        if (Arrays.equals(mCurrentPalette.toIntArray(), palette.toIntArray())) return;
        mCurrentPalette = palette;
        notifyListeners();
    }

    /** Current palette — safe to call from any thread. */
    public AppThemePalette getPalette() {
        return mCurrentPalette;
    }

    /** Register a listener. Will be called on main thread. */
    public void addListener(ThemeListener listener) {
        if (!mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(ThemeListener listener) {
        mListeners.remove(listener);
    }

    /** Call when the user picks a new accent color (from ThemeColorManager). */
    public void refreshFromLegacyTheme() {
        syncPlatformAppearance();
        AppThemePalette palette = buildPalette();
        if (Arrays.equals(mCurrentPalette.toIntArray(), palette.toIntArray())) return;
        mCurrentPalette = palette;
        notifyListeners();
    }

    /** Rebuild a follow-system palette after a configuration (night mode) change. */
    public void refreshSystemAppearance() {
        if (getThemeMode() != 0) return;
        refreshFromLegacyTheme();
    }

    /** Switch display mode: 0=follow system, 1=light, 2=dark. */
    public void setThemeMode(int mode) {
        if (mode < 0 || mode > 2) throw new IllegalArgumentException("Unknown theme mode: " + mode);
        SharedPreferences.Editor editor = mPrefs.edit()
                .putInt(KEY_THEME_MODE, mode)
                .putBoolean("follow_system_theme", mode == 0);
        // Preserve the manual choice when enabling follow-system.
        if (mode != 0) editor.putBoolean(KEY_NIGHT_MODE, mode == 2);
        editor.apply();
        refreshFromLegacyTheme();
    }

    /** Set accent color and persist. */
    public void setAccentColor(int color) {
        mPrefs.edit().putInt(KEY_ACCENT_COLOR, color).apply();
        mCurrentPalette = buildPalette();
        notifyListeners();
    }

    /** Reset to default theme. */
    public void resetToDefault() {
        mPrefs.edit()
                .remove(KEY_THEME_MODE)
                .remove(KEY_ACCENT_COLOR)
                .putBoolean("follow_system_theme", true)
                .apply();
        syncPlatformAppearance();
        mCurrentPalette = buildPalette();
        notifyListeners();
    }

    /** Get the current theme mode. */
    public int getThemeMode() {
        if (mPrefs.getBoolean("follow_system_theme", false)) return 0;
        return mPrefs.getBoolean(KEY_NIGHT_MODE, false) ? 2 : 1;
    }

    /** Get the current accent color. */
    public int getAccentColor() {
        return resolveAccent(resolveDark());
    }

    private int resolveAccent(boolean dark) {
        int fallback = WorkspaceColors.get(dark).accent;
        if (mPrefs.contains(KEY_ACCENT_COLOR)) {
            return mPrefs.getInt(KEY_ACCENT_COLOR, fallback);
        }
        // Fall back to legacy ThemeColorManager accent
        try {
            ThemeColor tc = ThemeColorManager.getThemeColor();
            if (tc != null && tc.colorAccent != 0) {
                return tc.colorAccent;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    public boolean isDark() {
        return mCurrentPalette.isDark;
    }

    /** Persist the app override so Android 12+ also themes its own starting window. */
    private void syncPlatformAppearance() {
        if (Build.VERSION.SDK_INT < 31) return;
        int mode = getThemeMode();
        int platformMode = mode == 2 ? UiModeManager.MODE_NIGHT_YES
                : mode == 1 ? UiModeManager.MODE_NIGHT_NO : UiModeManager.MODE_NIGHT_AUTO;
        if (mPlatformNightMode == platformMode) return;
        try {
            UiModeManager manager = mAppContext.getSystemService(UiModeManager.class);
            if (manager != null) {
                // AUTO clears the per-app override; it does not change the device-wide mode.
                manager.setApplicationNightMode(platformMode);
                mPlatformNightMode = platformMode;
            }
        } catch (RuntimeException error) {
            android.util.Log.w("AppTheme", "无法同步系统启动页主题", error);
        }
    }

    // ---- Internal ----

    private AppThemePalette buildPalette() {
        boolean dark = resolveDark();
        int accent = resolveAccent(dark);
        return dark ? AppThemePalette.dark(accent) : AppThemePalette.light(accent);
    }

    private boolean resolveDark() {
        int mode = getThemeMode();
        boolean dark;
        switch (mode) {
            case 1: dark = false; break;
            case 2: dark = true; break;
            default: dark = isSystemDark(); break;
        }
        return dark;
    }

    private boolean isSystemDark() {
        int nightMode = mAppContext.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        if (nightMode != Configuration.UI_MODE_NIGHT_UNDEFINED) {
            return nightMode == Configuration.UI_MODE_NIGHT_YES;
        }
        // Legacy night mode preference
        return mPrefs.getBoolean(KEY_NIGHT_MODE, false);
    }

    private void notifyListeners() {
        // An atomic mode change can notify for two keys; repaint only the final palette.
        mMainHandler.removeCallbacks(mNotifyListeners);
        mMainHandler.post(mNotifyListeners);
    }
}
