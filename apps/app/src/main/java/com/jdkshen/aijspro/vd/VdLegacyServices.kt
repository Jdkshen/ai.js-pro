package com.jdkshen.aijspro.vd

import android.os.SystemClock
import com.stardust.autojs.runtime.api.ShizukuShell
import org.json.JSONArray
import org.json.JSONObject

/**
 * Migration for pre-lease external UserServices left by APK replacements.
 * Explicit phone action only. No work on ordinary refresh, vdstop, or app startup.
 */
internal object VdLegacyServices {
    data class Old(val pid: Int, val ticks: Long) {
        init { require(pid > 1 && ticks > 0) { "旧服务标识无效" } }
    }

    private const val UNKNOWN = "部分服务归属无法核验，未清理。请保存工作后重启手机"
    private const val CHANGED = "虚拟屏或服务状态已变化，请重新检查"
    private const val REMAINS = "仍有未确认归属的虚拟屏，请保存工作后重启手机"

    // The original external service ran as shell, never as the application.
    // A stale service must still have our previous APK open. Android may replace
    // the directory name with a random UUID, so check its manifest, not its path.
    private val identify = """
        # Only retired AI.js Pro Shizuku UserServices loaded from a replaced APK.
        # No name-only fallback, no root processes, no shell server or current APK.
        legacy_ticks() {
            p=/proc/${'$'}1
            [ -r "${'$'}p/status" ] || return 1
            grep -qE '^PPid:[[:space:]]+1${'$'}' "${'$'}p/status" || return 1
            grep -qE '^Uid:([[:space:]]+2000){4}${'$'}' "${'$'}p/status" || return 1
            [ "${'$'}(tr '\000' '\n' < "${'$'}p/cmdline" | head -1)" = 'com.jdkshen.aijspro:vd' ] || return 1
            grep -qhE '^vd-looper(-[123])?${'$'}' "${'$'}p"/task/*/comm || return 1
            found=no
            for fd in ${'$'}(ls -l "${'$'}p/fd" | awk '/\/base\.apk \(deleted\)${'$'}/ {print ${'$'}(NF-3)}'); do
                case "${'$'}fd" in ''|*[!0-9]*) continue;; esac
                link="${'$'}p/fd/${'$'}fd"
                case "${'$'}(readlink "${'$'}link")" in
                    /data/app/*/base.apk' (deleted)') ;;
                    *) continue;;
                esac
                if unzip -p "${'$'}link" AndroidManifest.xml | tr -d '\000' | grep -aFq 'com.jdkshen.aijspro.vd.VdPipActivity'; then
                    found=yes
                    break
                fi
            done
            [ "${'$'}found" = yes ] || return 1
            cut -d ' ' -f22 "${'$'}p/stat"
        }
    """.trimIndent() + "\n"

    internal fun parse(raw: String): List<Old> {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        check(lines.lastOrNull() == "END") { "旧服务检查未完成" }
        val result = lines.dropLast(1).map {
            val fields = it.split(' ')
            check(fields.size == 3 && fields[0] == "OLD") { UNKNOWN }
            Old(fields[1].toIntOrNull() ?: error(UNKNOWN), fields[2].toLongOrNull() ?: error(UNKNOWN))
        }
        check(result.distinctBy { it.pid }.size == result.size) { UNKNOWN }
        return result.sortedBy { it.pid }
    }

    private fun run(body: String): String {
        val result = ShizukuShell.execute(identify + body, 25_000, 16_384)
        check(result.code == 0) {
            when (result.code) {
                11 -> CHANGED
                12 -> "旧服务拒绝退出，请保存工作后重启手机"
                else -> "无法核验旧服务，请检查当前连接（退出码 ${result.code}）"
            }
        }
        return result.output
    }

    private fun inspect(current: Set<Int>): List<Old> {
        val command = """
            command -v pidof >/dev/null || exit 10
            pids=${'$'}(pidof com.jdkshen.aijspro:vd)
            [ ${'$'}? -le 1 ] || exit 10
            for pid in ${'$'}pids; do
                case " ${current.joinToString(" ")} " in *" ${'$'}pid "*) continue;; esac
                if ticks=${'$'}(legacy_ticks "${'$'}pid"); then
                    echo "OLD ${'$'}pid ${'$'}ticks"
                elif [ -d "/proc/${'$'}pid" ]; then
                    echo UNKNOWN
                fi
            done
            echo END
        """.trimIndent()
        return parse(run(command))
    }

    internal fun confirm(args: JSONObject, ids: List<Int>, services: List<Old>) {
        require(args.opt("confirm") == true) { "请先确认清理旧服务" }
        val targets = args.optJSONArray("displayIds") ?: error(CHANGED)
        val previous = args.optJSONArray("legacyServices") ?: error(CHANGED)
        val displays = List(targets.length()) { targets.opt(it) as? Int ?: error(CHANGED) }
        val expected = List(previous.length()) {
            val row = previous.getJSONObject(it)
            Old(row.opt("pid") as? Int ?: error(CHANGED),
                (row.opt("startTicks") as? String)?.toLongOrNull() ?: error(CHANGED))
        }
        check(ids == displays.sorted() && services == expected.sortedBy { it.pid }) { CHANGED }
        check(services.isNotEmpty()) { REMAINS }
    }

    private fun retire(services: List<Old>) {
        // Only numbers from a *fresh* local inspection enter this command. Repeat
        // identity and start time checks immediately before signalling each process.
        val receipt = run(buildString {
            for ((pid, ticks) in services) {
                appendLine("[ \"$(legacy_ticks $pid)\" = '$ticks' ] || exit 11")
                appendLine("kill -TERM $pid || exit 12")
            }
            appendLine("echo SENT")
        })
        check(receipt.trim() == "SENT") { "未收到退出请求回执，请重新检查" }
        val stopped = run(buildString {
            appendLine("for i in 1 2 3 4 5 6 7 8 9 10; do")
            appendLine("busy=0")
            for ((pid, ticks) in services) {
                appendLine("[ \"$(cut -d ' ' -f22 /proc/$pid/stat 2>/dev/null)\" = '$ticks' ] && busy=1")
            }
            appendLine("[ \$busy = 0 ] && { echo EXITED; exit 0; }")
            appendLine("sleep 0.15")
            appendLine("done")
        })
        check(stopped.trim() == "EXITED") { "旧服务尚未退出，请稍后重新检查" }
    }

    private fun idleInventory(): Pair<List<Int>, Set<Int>> {
        val inventory = VdHost.listScreens()
        val system = inventory.getAsJsonObject("systemCheck")
        check(system["verified"].asBoolean) { "系统显示设备未核验，已取消清理" }
        val screens = inventory.getAsJsonArray("screens").map { it.asJsonObject }
        check(screens.size == IVdVirtualDisplay.MAX_SCREENS &&
            screens.all { !it["active"].asBoolean && it["displayId"].asInt == -1 }) {
            "请先保存并停止正在使用的虚拟屏"
        }
        val ids = system.getAsJsonArray("residuals").map { it.asJsonObject["displayId"].asInt }
        check(ids.none { VdScriptTasks.list(it).isNotEmpty() || VdFloatingPreview.isRunning(it) ||
            VdPipActivity.previewDisplayId() == it }) { "请先退出虚拟屏预览并停止关联脚本" }
        return ids to screens.mapNotNull { it["servicePid"]?.asInt }.toSet()
    }

    /** Caller holds the same lifecycle lock as start/stop and backend changes. */
    fun handle(args: JSONObject): JSONArray {
        val (ids, current) = idleInventory()
        val old = inspect(current)
        if (args.optString("op") == "cleanup") {
            confirm(args, ids, old)
            check(idleInventory().first == ids) { CHANGED }
            retire(old)
            val deadline = SystemClock.elapsedRealtime() + 1500
            var after = idleInventory()
            while (after.first.isNotEmpty() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(75)
                after = idleInventory()
            }
            check(after.first.isEmpty()) { REMAINS }
            check(inspect(after.second).isEmpty()) { "仍有旧服务，请重新检查" }
            return JSONArray()
        }
        check(idleInventory().first == ids) { CHANGED }
        return JSONArray().apply {
            old.forEach { put(JSONObject().put("pid", it.pid).put("startTicks", it.ticks.toString())) }
        }
    }
}
