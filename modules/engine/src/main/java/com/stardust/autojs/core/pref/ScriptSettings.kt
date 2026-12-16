package com.stardust.autojs.core.pref

import com.stardust.app.GlobalAppContext
import java.io.File
import java.util.Locale

/** Shared key routing for Rhino, QuickJS, Node and standalone APKs. */
object ScriptSettings {
    interface Host {
        fun isEnabled(key: String?): Boolean
        fun setEnabled(key: String?, value: Boolean)
    }

    @Volatile private var host: Host? = null
    @Volatile private var packaged = false

    fun install(module: Host, packaged: Boolean) {
        this.packaged = packaged
        host = module
    }

    @JvmStatic fun getHost(): Host = checkNotNull(host) { "脚本设置模块尚未初始化" }

    // Standalone APKs don't ship the main application's NodeUiBridgeService.
    @JvmStatic fun getPackagedHost(): Host? = if (packaged) getHost() else null

    private enum class Builtin(val node: String, val pref: String) {
        STABLE_MODE("stableMode", "key_stable_mode"),
        ENABLE_ACCESSIBILITY_SERVICE_BY_ROOT("enableAccessibilityServiceByRoot", "key_enable_accessibility_service_by_root"),
        STOP_ALL_ON_VOLUME_UP("stopAllOnVolumeUp", "key_use_volume_control_running"),
        NOT_SHOW_CONSOLE("noConsoleOnLaunch", "key_dont_show_main_activity"),
        FOREGROUND_SERVICE("foregroundService", "key_foreground_service");

        val key = name.lowercase(Locale.ROOT)
    }

    private val aliases = HashMap<String, Builtin>().apply {
        for (item in Builtin.values()) {
            put(item.key, item)
            put(item.node.lowercase(Locale.ROOT), item)
            put(item.pref, item)
        }
        put("notshowconsole", Builtin.NOT_SHOW_CONSOLE)
    }

    private fun resolve(key: String?): Builtin? {
        require(!key.isNullOrBlank()) { "设置项名称不能为空" }
        return aliases[key.trim().lowercase(Locale.ROOT)]
    }

    @JvmStatic fun nodeName(key: String?): String =
        requireNotNull(resolve(key)) { "未注册的内置设置项: $key" }.node

    @JvmStatic fun isCustom(key: String?): Boolean = resolve(key) == null
    @JvmStatic fun canonical(key: String?): String = resolve(key)?.key ?: key!!

    // Keep custom flags in their own file. Never pass arbitrary script keys to
    // the application's default preferences, and never derive a file path from a key.
    private val flags by lazy { ScriptBooleanPrefs(GlobalAppContext.get().filesDir) }

    @JvmStatic fun getCustom(key: String?): Boolean = flags.get(key)
    @JvmStatic fun setCustom(key: String?, value: Boolean) = flags.set(key, value)
}

internal class ScriptBooleanPrefs(filesDir: File) {
    private val prefs = CrossProcessPrefs(
        FileCrossProcessPrefsStore(File(filesDir, "pref-sync")), "script-booleans.pref"
    )

    private fun checked(key: String?): String {
        require(ScriptSettings.isCustom(key)) { "内置设置项不能作为自定义设置保存: $key" }
        return key!!
    }

    @Synchronized fun get(key: String?): Boolean = prefs.boolean(checked(key), false)
    @Synchronized fun set(key: String?, value: Boolean) = prefs.put(checked(key), value)
}
