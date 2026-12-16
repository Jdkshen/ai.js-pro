package com.jdkshen.aijspro.inrt.autojs.api

import com.jdkshen.aijspro.inrt.Pref
import com.stardust.app.GlobalAppContext
import com.stardust.autojs.core.pref.MultiProcessPrefs
import com.stardust.autojs.core.pref.ScriptSettings

/** Share script flags with all engines. Only map switches supported in this APK. */
class SettingsModule : ScriptSettings.Host {
    override fun isEnabled(key: String?): Boolean {
        return when (ScriptSettings.canonical(key)) {
            STOP_ALL_ON_VOLUME_UP -> Pref.shouldStopAllScriptsWhenVolumeUp()
            NOT_SHOW_CONSOLE -> Pref.shouldHideLogs()
            ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT -> Pref.shouldEnableAccessibilityServiceByRoot()
            "stable_mode" -> com.stardust.autojs.core.pref.Pref.isStableModeEnabled
            "foreground_service" -> throw UnsupportedOperationException("独立 APK 不支持 foreground_service")
            else -> ScriptSettings.getCustom(key)
        }
    }

    override fun setEnabled(key: String?, value: Boolean) {
        when (ScriptSettings.canonical(key)) {
            STOP_ALL_ON_VOLUME_UP -> Pref.setStopAllScriptsWhenVolumeUp(value)
            NOT_SHOW_CONSOLE -> Pref.setHideLogs(value)
            ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT -> Pref.setEnableAccessibilityServiceByRoot(value)
            "stable_mode" -> MultiProcessPrefs.putBoolean(GlobalAppContext.get(), "key_stable_mode", value)
            "foreground_service" -> throw UnsupportedOperationException("独立 APK 不支持 foreground_service")
            else -> ScriptSettings.setCustom(key, value)
        }
    }

    companion object {
        const val STOP_ALL_ON_VOLUME_UP = "stop_all_on_volume_up"
        const val NOT_SHOW_CONSOLE = "not_show_console"
        const val ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT = "enable_accessibility_service_by_root"
    }
}
