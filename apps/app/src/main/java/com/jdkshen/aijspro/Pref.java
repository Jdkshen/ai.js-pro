package com.jdkshen.aijspro;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.preference.PreferenceManager;

import com.stardust.app.GlobalAppContext;
import com.stardust.autojs.runtime.accessibility.AccessibilityConfig;
import com.stardust.theme.ThemeColorManager;

import com.jdkshen.aijspro.autojs.key.GlobalKeyObserver;
import com.stardust.autojs.core.pref.MultiProcessPrefs;
import com.jdkshen.aijspro.theme.ThemeColorManagerCompat;

import java.io.File;
import java.io.IOException;
import com.jdkshen.aijspro.storage.file.ScriptDirectory;
import java.util.concurrent.TimeUnit;

/**
 * Created by Stardust on 2017/1/31.
 */
public class Pref {

    private static final SharedPreferences DISPOSABLE_BOOLEAN = GlobalAppContext.get().getSharedPreferences("DISPOSABLE_BOOLEAN", Context.MODE_PRIVATE);
    private static final String KEY_SERVER_ADDRESS = "KEY_SERVER_ADDRESS";
    private static final String KEY_SHOULD_SHOW_ANNUNCIATION = "KEY_SHOULD_SHOW_ANNUNCIATION";
    private static final String KEY_FLOATING_MENU_SHOWN = "KEY_FLOATING_MENU_SHOWN";
    /**
     * task-54：用户「曾经开过无障碍」的意图记录。
     * 覆盖安装/系统重置/授权清理后仍记得，用于启动时提示重新开启或 Shizuku 自动恢复。
     */
    private static final String KEY_A11Y_USER_ENABLED = "poc_a11y_user_enabled";
    /** task-54：悬浮窗权限被系统撤销时只提示一次，避免每次冷启动都弹。 */
    private static final String KEY_OVERLAY_REVOKED_PROMPTED = "poc_overlay_revoked_prompted";
    private static final String KEY_EDITOR_THEME = "editor.theme";
    private static final String KEY_EDITOR_TEXT_SIZE = "editor.textSize";
    private static final String KEY_SCRIPT_DIR_ABSOLUTE = "scriptDirectory.absolutePath";
    /** `$settings.setEnabled('not_show_console', …)` 的落盘键（文档原名）。 */
    private static final String KEY_NOT_SHOW_CONSOLE = "not_show_console";
    /** APK 内置示例最后一次同步时的 versionCode，见 BundledSampleSync。 */
    private static final String KEY_SAMPLE_SYNCED_VERSION = "sample.syncedVersionCode";

    private static SharedPreferences.OnSharedPreferenceChangeListener onSharedPreferenceChangeListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
        @Override
        public void onSharedPreferenceChanged(SharedPreferences p, String key) {
            if (key.equals(getString(R.string.key_guard_mode))) {
                AccessibilityConfig.setIsUnintendedGuardEnabled(p.getBoolean(getString(R.string.key_guard_mode), false));
            } else if ((key.equals(getString(R.string.key_use_volume_control_record)) || key.equals(getString(R.string.key_use_volume_control_running)))
                    && p.getBoolean(key, false)) {
                GlobalKeyObserver.init();
            }
        }
    };

    static {
        AccessibilityConfig.setIsUnintendedGuardEnabled(def().getBoolean(getString(R.string.key_guard_mode), false));
    }

    private static SharedPreferences def() {
        return PreferenceManager.getDefaultSharedPreferences(GlobalAppContext.get());
    }

    // ------------------------------------------------------------------
    // `$settings`（PDF §2.28）用到的几个开关的读写；缺少 setter 的在这里补齐
    // ------------------------------------------------------------------

    /** 音量键控制运行（含"音量上键停止所有脚本"）。 */
    public static void setRunningVolumeControlEnabled(boolean enabled) {
        def().edit().putBoolean(getString(R.string.key_use_volume_control_running), enabled).apply();
    }

    /**
     * 文档里的 `not_show_console`（启动时不显示日志界面）。
     * 本仓库没有"脚本启动即弹日志界面"的行为，因此这个值目前只是存下来。
     */
    public static boolean isConsoleHiddenOnStart() {
        return def().getBoolean(KEY_NOT_SHOW_CONSOLE, false);
    }

    public static void setConsoleHiddenOnStart(boolean hidden) {
        def().edit().putBoolean(KEY_NOT_SHOW_CONSOLE, hidden).apply();
    }

    public static void setStableModeEnabled(boolean enabled) {
        def().edit().putBoolean(getString(R.string.key_stable_mode), enabled).apply();
        // task-66：稳定模式是「主进程写、:script（引擎）读」的 key → 同时写跨进程 store（双写，XML 不变）。
        MultiProcessPrefs.putBoolean(GlobalAppContext.get(), getString(R.string.key_stable_mode), enabled);
    }

    public static void setEnableAccessibilityServiceByRoot(boolean enabled) {
        def().edit().putBoolean(getString(R.string.key_enable_accessibility_service_by_root), enabled).apply();
    }

    /**
     * APK 内置示例最后一次同步时的 versionCode。示例目录是懒拷贝（存在即跳过），
     * 内容改过的示例在升级后不会自己刷新，所以 BundledSampleSync 用这个值判断
     * 「这个版本是否已经同步过」。
     */
    public static int getSampleSyncedVersionCode() {
        return def().getInt(KEY_SAMPLE_SYNCED_VERSION, 0);
    }

    public static void setSampleSyncedVersionCode(int versionCode) {
        def().edit().putInt(KEY_SAMPLE_SYNCED_VERSION, versionCode).apply();
    }

    private static boolean getDisposableBoolean(String key, boolean defaultValue) {
        boolean b = DISPOSABLE_BOOLEAN.getBoolean(key, defaultValue);
        if (b == defaultValue) {
            DISPOSABLE_BOOLEAN.edit().putBoolean(key, !defaultValue).apply();
        }
        return b;
    }

    public static boolean isNightModeEnabled() {
        return def().getBoolean(getString(R.string.key_night_mode), false);
    }

    /** Dark theme follows the system appearance (key kept as plain string, no M3 resource). */
    public static boolean isFollowSystemThemeEnabled() {
        return def().getBoolean("follow_system_theme", false);
    }

    public static void setFollowSystemThemeEnabled(boolean enabled) {
        def().edit().putBoolean("follow_system_theme", enabled).apply();
    }

    public static boolean isFirstGoToAccessibilitySetting() {
        return getDisposableBoolean("isFirstGoToAccessibilitySetting", true);
    }

    public static int oldVersion() {
        return 0;
    }

    public static boolean isRunningVolumeControlEnabled() {
        return def().getBoolean(getString(R.string.key_use_volume_control_running), false);
    }
    public static boolean isRecordingVolumeControlEnabled() {
        return def().getBoolean(getString(R.string.key_use_volume_control_record), false);
    }

    public static boolean shouldEnableAccessibilityServiceByRoot() {
        return def().getBoolean(getString(R.string.key_enable_accessibility_service_by_root), false);
    }

    private static String getString(int id) {
        return GlobalAppContext.getString(id);
    }

    public static boolean isFirstUsing() {
        return getDisposableBoolean("isFirstUsing", true);
    }

    static {
        def().registerOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener);
    }

    public static boolean isEditActivityFirstUsing() {
        return getDisposableBoolean("Love Honmua 18.7.9", true);
    }

    public static String getServerAddressOrDefault(String defaultAddress) {
        return def().getString(KEY_SERVER_ADDRESS, defaultAddress);
    }

    public static void saveServerAddress(String address) {
        def().edit().putString(KEY_SERVER_ADDRESS, address).apply();
    }

    public static boolean shouldShowAnnunciation() {
        return getDisposableBoolean(KEY_SHOULD_SHOW_ANNUNCIATION, true);
    }

    private static boolean isFirstDay() {
        long firstUsingMillis = def().getLong("firstUsingMillis", -1);
        if (firstUsingMillis == -1) {
            def().edit().putLong("firstUsingMillis", System.currentTimeMillis()).apply();
            return true;
        }
        return System.currentTimeMillis() - firstUsingMillis <= TimeUnit.DAYS.toMillis(1);
    }

    public static boolean isRecordToastEnabled() {
        return def().getBoolean(getString(R.string.key_record_toast), true);
    }

    public static boolean rootRecordGeneratesBinary() {
        return def().getString(getString(R.string.key_root_record_out_file_type), "binary")
                .equals("binary");
    }

    public static boolean isObservingKeyEnabled() {
        return def().getBoolean(getString(R.string.key_enable_observe_key), false);
    }

    public static boolean isStableModeEnabled() {
        // task-66：先问跨进程 store（:script 刚写过的值立刻可见），再回退 XML。
        return MultiProcessPrefs.getBoolean(GlobalAppContext.get(), getString(R.string.key_stable_mode), false);
    }

    public static String getDocumentationUrl() {
        return "file:///android_asset/docs/";
    }

    public static boolean isFloatingMenuShown() {
        return def().getBoolean(KEY_FLOATING_MENU_SHOWN, false);
    }

    public static void setFloatingMenuShown(boolean checked) {
        def().edit().putBoolean(KEY_FLOATING_MENU_SHOWN, checked).apply();
    }

    /** 仅记录过去的手动操作，不作为再次开启的授权。 */
    public static boolean isAccessibilityUserEnabled() {
        return def().getBoolean(KEY_A11Y_USER_ENABLED, false);
    }

    public static void setAccessibilityUserEnabled(boolean enabled) {
        def().edit().putBoolean(KEY_A11Y_USER_ENABLED, enabled).apply();
    }

    /** task-54：悬浮窗权限被撤销后是否已经提示过（避免重复弹）。 */
    public static boolean isOverlayRevokedPrompted() {
        return def().getBoolean(KEY_OVERLAY_REVOKED_PROMPTED, false);
    }

    public static void setOverlayRevokedPrompted(boolean prompted) {
        def().edit().putBoolean(KEY_OVERLAY_REVOKED_PROMPTED, prompted).apply();
    }

    public static String getCurrentTheme() {
        return def().getString(KEY_EDITOR_THEME, null);
    }

    public static void setCurrentTheme(String theme) {
        def().edit().putString(KEY_EDITOR_THEME, theme).apply();
    }

    public static void setEditorTextSize(int value) {
        def().edit().putInt(KEY_EDITOR_TEXT_SIZE, value).apply();
    }

    public static int getEditorTextSize(int defValue) {
        return def().getInt(KEY_EDITOR_TEXT_SIZE, defValue);
    }

    public static String getScriptDirPath() {
        // task-66：脚本目录这两个 key 是「主进程写、:script 读」→ 先问跨进程 store，再回退 XML。
        String storedPath = MultiProcessPrefs.getString(GlobalAppContext.get(),
                getString(R.string.key_script_dir_path), null);
        boolean storedAbsolute = MultiProcessPrefs.getBoolean(GlobalAppContext.get(), KEY_SCRIPT_DIR_ABSOLUTE, false);
        if (storedPath != null && storedAbsolute) {
            try {
                return ScriptDirectory.resolvePreference(storedPath, Environment.getExternalStorageDirectory(),
                        true).getPath();
            } catch (IOException | SecurityException error) {
                // 已保存的绝对路径可能因临时撤权或卷离线而无法规范化。保留原路径用于提示及恢复。
                if (isSavedAbsolutePath(storedPath)) return storedPath;
            }
        }
        SharedPreferences prefs = scriptDirectoryPreferences();
        String dir = prefs.getString(getString(R.string.key_script_dir_path),
                getString(R.string.default_value_script_dir_path));
        try {
            return ScriptDirectory.resolvePreference(dir, Environment.getExternalStorageDirectory(),
                    prefs.getBoolean(KEY_SCRIPT_DIR_ABSOLUTE, false)).getPath();
        } catch (IOException | SecurityException error) {
            if (prefs.getBoolean(KEY_SCRIPT_DIR_ABSOLUTE, false) && isSavedAbsolutePath(dir)) return dir;
            return new File(Environment.getExternalStorageDirectory(),
                    getString(R.string.default_value_script_dir_path)).getPath();
        }
    }

    @SuppressWarnings("deprecation")
    private static SharedPreferences scriptDirectoryPreferences() {
        Context context = GlobalAppContext.get();
        // task-66：这里原来用 Context.MODE_MULTI_PROCESS（API 23 起废弃、官方明说不可靠，且不提供变更通知）。
        // 跨进程一致改由 MultiProcessPrefs（文件锁 + 原子写 + 指纹重载）负责；本方法只作为 XML 回退路径。
        return context.getSharedPreferences(context.getPackageName() + "_preferences",
                Context.MODE_PRIVATE);
    }

    private static boolean isSavedAbsolutePath(String path) {
        return path != null && path.indexOf('\0') < 0 && !path.contains("://") && new File(path).isAbsolute();
    }

    private static final String KEY_PREVIOUS_SHARED_ROOT = "scriptDirectory.previousSharedRoot";

    public static String getPreviousScriptDir() {
        return scriptDirectoryPreferences().getString(KEY_PREVIOUS_SHARED_ROOT, null);
    }

    public static void setScriptDirPath(String canonicalPath) throws IOException {
        setScriptDirPath(canonicalPath, null);
    }

    public static void setScriptDirPath(String canonicalPath, String previousSharedRoot) throws IOException {
        SharedPreferences.Editor changes = scriptDirectoryPreferences().edit()
                .putString(getString(R.string.key_script_dir_path), canonicalPath)
                .putBoolean(KEY_SCRIPT_DIR_ABSOLUTE, true);
        if (previousSharedRoot != null) changes.putString(KEY_PREVIOUS_SHARED_ROOT, previousSharedRoot);
        if (!changes.commit())
            throw new IOException("脚本目录保存失败，请重试");
        // task-66：双写跨进程 store（:script/编辑器进程下一次读就能看到，不用重启进程）。
        MultiProcessPrefs.putString(GlobalAppContext.get(), getString(R.string.key_script_dir_path), canonicalPath);
        MultiProcessPrefs.putBoolean(GlobalAppContext.get(), KEY_SCRIPT_DIR_ABSOLUTE, true);
    }

    public static boolean isForegroundServiceEnabled() {
        return def().getBoolean(getString(R.string.key_foreground_servie), false);
    }

    public static void setForegroundServiceEnabled(boolean enabled) {
        def().edit().putBoolean(getString(R.string.key_foreground_servie), enabled).apply();
    }

    // ------------------------------------------------------------------
    // 通用键值（打包页的签名设置需要在多份脚本之间复用，不能每次回到默认）
    // ------------------------------------------------------------------

    public static String getPrefString(String key, String defValue) {
        return def().getString(key, defValue);
    }

    public static void setPrefString(String key, String value) {
        def().edit().putString(key, value).apply();
    }

    public static int getPrefInt(String key, int defValue) {
        return def().getInt(key, defValue);
    }

    public static void setPrefInt(String key, int value) {
        def().edit().putInt(key, value).apply();
    }
}
