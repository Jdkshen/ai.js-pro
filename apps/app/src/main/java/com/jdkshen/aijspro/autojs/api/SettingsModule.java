package com.jdkshen.aijspro.autojs.api;

import com.jdkshen.aijspro.Pref;
import com.stardust.autojs.core.pref.ScriptSettings;

/** Built-ins use the host's switches. Other script flags are stored separately. */
public class SettingsModule implements ScriptSettings.Host {

    public static final String STOP_ALL_ON_VOLUME_UP = "stop_all_on_volume_up";
    public static final String NOT_SHOW_CONSOLE = "not_show_console";
    public static final String FOREGROUND_SERVICE = "foreground_service";
    public static final String STABLE_MODE = "stable_mode";
    public static final String ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT = "enable_accessibility_service_by_root";

    /** `$settings.isEnabled(key)`。 */
    @Override
    public boolean isEnabled(String key) {
        switch (ScriptSettings.canonical(key)) {
            case STOP_ALL_ON_VOLUME_UP:
                return Pref.isRunningVolumeControlEnabled();
            case NOT_SHOW_CONSOLE:
                return Pref.isConsoleHiddenOnStart();
            case FOREGROUND_SERVICE:
                return Pref.isForegroundServiceEnabled();
            case STABLE_MODE:
                return Pref.isStableModeEnabled();
            case ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT:
                return Pref.shouldEnableAccessibilityServiceByRoot();
            default:
                return ScriptSettings.getCustom(key);
        }
    }

    /** `$settings.setEnabled(key, value)`。 */
    @Override
    public void setEnabled(String key, boolean value) {
        switch (ScriptSettings.canonical(key)) {
            case STOP_ALL_ON_VOLUME_UP:
                Pref.setRunningVolumeControlEnabled(value);
                return;
            case NOT_SHOW_CONSOLE:
                Pref.setConsoleHiddenOnStart(value);
                return;
            case FOREGROUND_SERVICE:
                Pref.setForegroundServiceEnabled(value);
                return;
            case STABLE_MODE:
                Pref.setStableModeEnabled(value);
                return;
            case ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT:
                Pref.setEnableAccessibilityServiceByRoot(value);
                return;
            default:
                ScriptSettings.setCustom(key, value);
        }
    }
}
