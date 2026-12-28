package com.jdkshen.aijspro.vd

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import com.stardust.autojs.runtime.api.ShizukuShell
import org.json.JSONObject

/**
 * Phone-only, explicit opt-in. GameManager stores custom settings per user/package,
 * independently of display lifetime. Never register this as a VD launch/stop hook.
 */
internal object VdGameLimit {
    private val packagePattern = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+""")

    fun eligible(info: ApplicationInfo): Boolean = Build.VERSION.SDK_INT >= 34 &&
        info.category == ApplicationInfo.CATEGORY_GAME && packagePattern.matches(info.packageName)

    private fun error(message: String) = JSONObject().put("ok", false).put("error", message)

    @Synchronized
    fun handle(context: Context, info: ApplicationInfo, action: String): JSONObject {
        if (!eligible(info)) return error("系统不支持此游戏的帧率设置")
        val pkg = info.packageName
        val user = Process.myUid() / 100000
        if (info.uid / 100000 != user) return error("仅支持当前用户的游戏")
        val prefs = context.getSharedPreferences("vd_game_limit", Context.MODE_PRIVATE)
        return try {
            @Suppress("DEPRECATION")
            val install = context.packageManager.getPackageInfo(pkg, 0)
            val key = "$pkg:${info.uid}:${install.firstInstallTime}"
            // GameManager's list commands only query the foreground Android user.
            fun execute(command: String): String {
                val result = ShizukuShell.execute(command, 5000, 8192)
                check(result.code == 0 && result.error.isBlank()) { "系统未确认游戏设置，请检查连接和系统支持后重试" }
                return result.output.trim()
            }
            check(execute("am get-current-user").toIntOrNull() == user) { "请先切换到当前 Android 用户" }
            policy(pkg, user, action, prefs.getBoolean(key, false), { enabled ->
                val editor = prefs.edit()
                if (enabled) editor.putBoolean(key, true) else editor.remove(key)
                check(editor.commit()) { "无法保存恢复记录，请稍后重试" }
            }, ::execute)
        } catch (ex: Exception) {
            error(ex.message ?: "无法确认系统限帧状态，请重新查看")
        }
    }

    // A reset can affect other interventions. Admit only a pristine standard profile
    // and only reset the exact 30 fps profile we installed. Unknown formats fail closed.
    internal fun policy(pkg: String, user: Int, action: String, owned: Boolean,
                        save: (Boolean) -> Unit, execute: (String) -> String): JSONObject {
        require(packagePattern.matches(pkg) && user >= 0)
        if (action !in setOf("status", "enable", "restore")) return error("未知的游戏限帧操作")
        fun reply(supported: Boolean, enabled: Boolean, message: String) = JSONObject()
            .put("ok", true).put("supported", supported).put("enabled", enabled).put("message", message)
        fun read(): Profile {
            val modes = execute("cmd game list-modes $pkg")
            if (!modes.startsWith("$pkg current mode: ")) return Profile.OTHER
            val mode = modes.substringAfter("current mode: ").substringBefore(',').trim()
            val available = modes.substringAfter("available game modes: [", "").substringBefore(']')
            if ("custom" !in available.split(',').map { it.trim() }) return Profile.OTHER
            val raw = execute("cmd game list-configs $pkg").trim()
            val config = raw.removePrefix("$pkg interventions:").trim()
            val clean = config == "No intervention found for package $pkg" ||
                config == "No interventions found for $pkg"
            val override = config.replace(Regex("""\s+"""), "") ==
                "[Name:${pkg}Modes:{4=[GameMode:4,Scaling:-1.0,UseAngle:false,Fps:30,LoadingBoostDuration:-1]}]"
            return when {
                mode == "standard" && clean -> Profile.STANDARD
                mode == "custom" && override -> Profile.LIMIT
                mode == "standard" && override -> Profile.INACTIVE
                else -> Profile.OTHER
            }
        }
        val current = read()
        if (current == Profile.STANDARD) {
            if (owned) save(false)
            if (action == "restore") return reply(true, false, "已确认恢复系统标准模式")
            if (action == "status") return reply(true, false, "系统标准模式。可申请将此游戏限制为每秒 30 帧。")
            // Persist before the mutating command. A dropped acknowledgement must
            // not remove the recovery path. Re-read on every operation.
            save(true)
            execute("cmd game set --user $user --fps 30 $pkg")
            val after = read()
            if (after == Profile.STANDARD) save(false)
            if (after != Profile.LIMIT) return error("未确认 30 帧设置生效，请重新查看并检查是否需要恢复")
            return reply(true, true, "已核对系统 30 帧设置。部分设备或游戏仍可能按原帧率运行。")
        }
        if (!owned || current == Profile.OTHER) {
            return reply(false, false, "系统已有其他设置或无法核对原配置，已保留原设置。可在游戏内调整帧率。")
        }
        if (action == "restore") {
            execute("cmd game reset --user $user $pkg")
            if (read() != Profile.STANDARD) return error("未确认恢复标准模式，请重新查看，恢复记录已保留")
            save(false)
            return reply(true, false, "已核对系统标准模式，30 帧设置已移除")
        }
        if (action != "status") return error("游戏设置已变化，请重新查看")
        return reply(true, true, if (current == Profile.INACTIVE) "系统已切回标准模式，仍有本应用的限帧配置可清除。"
            else "系统已登记 30 帧限制。实际帧率由游戏和系统决定。")
    }

    private enum class Profile { STANDARD, LIMIT, INACTIVE, OTHER }
}
