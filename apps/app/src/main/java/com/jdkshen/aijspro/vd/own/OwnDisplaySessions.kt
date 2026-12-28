package com.jdkshen.aijspro.vd.own

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.UUID

/** Only the fixed, app-owned test card can be opened. No target or content comes from Dart. */
internal interface OwnScreen : AutoCloseable {
    val id: Int
    val uid: Int
    val alive: Boolean
    val step: Int
    fun advance()
    fun frame(): ByteArray?
}

internal const val SHELL = "shell"
internal const val OWN = "own"

internal data class OwnRequest(val op: String, val mode: String = "", val token: String = "") {
    companion object {
        fun read(args: JSONObject): OwnRequest {
            val op = args.opt("op") as? String ?: error("缺少自有屏操作")
            val fields = when (op) {
                "status", "start" -> setOf("op")
                "select" -> setOf("op", "mode")
                "advance", "frame", "stop" -> setOf("op", "sessionId")
                else -> error("不支持的自有屏操作")
            }
            require(args.keys().asSequence().toSet() == fields) { "自有屏仅支持内置验证界面" }
            val mode = args.opt("mode") as? String ?: ""
            val token = args.opt("sessionId") as? String ?: ""
            if ("mode" in fields) require(mode == SHELL || mode == OWN) { "未知虚拟屏模式" }
            if ("sessionId" in fields) require(token.isNotBlank()) { "缺少自有屏会话" }
            return OwnRequest(op, mode, token)
        }
    }
}

/** A missing or partial inventory cannot authorize switching away from the old screens. */
internal fun checkShellIdle(inventory: JsonObject) {
    val unknown = "无法确认三个虚拟屏均已停止，请刷新"
    check(inventory["ok"] == JsonPrimitive(true) && !inventory.has("error")) { unknown }
    val slots = mutableSetOf(1, 2, 3)
    for (item in inventory.getAsJsonArray("screens") ?: error(unknown)) {
        val screen = item.asJsonObject
        val slot = screen["slot"]?.toString()?.toIntOrNull() ?: error(unknown)
        check(slots.remove(slot)) { unknown }
        check(!screen.has("error") && screen["active"] == JsonPrimitive(false) &&
            screen["displayId"] == JsonPrimitive(-1)) {
            "屏 $slot 尚未停止，请保存任务并停止后再切换"
        }
    }
    check(slots.isEmpty()) { unknown }
    val system = inventory.getAsJsonObject("systemCheck") ?: error(unknown)
    check(!system.has("error") && system["verified"] == JsonPrimitive(true) &&
        system.getAsJsonArray("residuals")?.size() == 0) {
        "系统尚未确认虚拟屏已释放，请检查后刷新"
    }
}

/** Main-thread session state. Never use a display number as the authority to mutate a session. */
internal class OwnDisplaySessions {
    private class Live(owner: Any, val screen: OwnScreen) {
        val owner = WeakReference(owner)
        val token = UUID.randomUUID().toString()
    }

    private var live: Live? = null
    private var retiring = -1

    fun detach(owner: Any) {
        if (live?.owner?.get() === owner) release()
    }

    private fun release() {
        val previous = live ?: return
        live = null
        retiring = previous.screen.id
        previous.screen.close()
    }

    private fun confirmRemoval(present: (Int) -> Boolean) {
        if (retiring < 0) return
        check(!present(retiring)) { "自有屏正在释放，请稍后刷新" }
        retiring = -1
    }

    fun handle(
        owner: Any, request: OwnRequest, selected: String, uid: Int,
        present: (Int) -> Boolean, save: (String) -> Unit, open: () -> OwnScreen
    ): Pair<JSONObject, ByteArray?> {
        var mode = selected
        var image: ByteArray? = null
        val existing = live
        if (existing != null) {
            val attached = existing.owner.get()
            if (attached == null || !existing.screen.alive) {
                try {
                    // The component retains the reason for a failed frame after closing.
                    if (attached === owner && request.token == existing.token &&
                        (request.op == "frame" || request.op == "advance")) existing.screen.frame()
                } finally {
                    release()
                }
            } else check(attached === owner) { "自有屏正在另一个页面使用" }
        }
        confirmRemoval(present)
        if (request.op == "select") {
            if (request.mode != mode) {
                check(live == null) { "请先停止当前自有屏" }
                save(request.mode)
                mode = request.mode
            }
        } else if (request.op != "status") {
            check(mode == OWN) { "请先手动选择应用自身 UID 模式" }
            if (request.op == "start") {
                check(live == null) { "自有屏已经启动，请刷新" }
                val screen = open()
                try {
                    check(screen.id > 0 && screen.uid == uid && screen.alive) { "自有屏身份或状态异常" }
                    live = Live(owner, screen)
                } catch (failure: Throwable) {
                    retiring = screen.id.takeIf { it > 0 } ?: -1
                    screen.close()
                    throw failure
                }
            } else {
                val current = live
                check(current != null && current.token == request.token) { "自有屏会话已结束，请刷新" }
                when (request.op) {
                    "stop" -> {
                        release()
                        confirmRemoval(present)
                    }
                    "advance" -> current.screen.advance()
                    "frame" -> image = current.screen.frame()
                    else -> error("不支持的自有屏操作")
                }
            }
        }
        val response = JSONObject().put("ok", true).put("mode", mode).put("active", live != null)
        live?.let { session ->
            response.put("sessionId", session.token).put("displayId", session.screen.id)
                .put("uid", session.screen.uid).put("step", session.screen.step)
                .put("width", 540).put("height", 840).put("dpi", 240)
        }
        return response to image
    }
}
