package com.jdkshen.aijspro.vm

import android.content.Context
import android.provider.Settings
import org.json.JSONObject

/**
 * One adapter per bridge request. No global "current backend". A picker retains its
 * bound transfer rather than resolving the active instance again on completion.
 */
internal sealed class GuestBackend(protected val context: Context, val id: String) {
    fun capabilities(): Map<String, Any> = GuestCapabilities.capabilities(id)
    abstract fun status(): Map<String, Any?>
    abstract fun diagnose(): Map<String, Any?>
    abstract fun screen(): ByteArray
    abstract fun tap(x: Int, y: Int)
    abstract fun swipe(x: Int, y: Int, endX: Int, endY: Int)
    abstract fun key(key: String)
    abstract fun floating(show: Boolean)

    fun describe(state: Map<String, Any?> = status()): Map<String, Any?> {
        check(state["backend"] == id) { "虚拟机后端不一致，请刷新后重试" }
        return state + mapOf("floating" to GuestFloatWindow.isShowing(id),
            "overlayAllowed" to Settings.canDrawOverlays(context))
    }
    fun current() = describe()

    class Internal(context: Context, private val instanceId: String?, private val sessionId: String?) :
        GuestBackend(context, "internal") {
        init {
            require(instanceId == null || instanceId.isNotBlank()) { "实例标识为空" }
            require(sessionId == null || sessionId.isNotBlank()) { "会话标识为空" }
        }
        // The provider checks both identifiers again when the command is applied.
        val target by lazy { AndroidGuestVm.target(context, instanceId, sessionId) }
        override fun status() = AndroidGuestVm.status(context)
        override fun diagnose() = AndroidGuestVm.diagnostics(context)
        override fun screen() = AndroidGuestVm.screen(context, target)
        override fun tap(x: Int, y: Int) = AndroidGuestVm.tap(context, x, y, target)
        override fun swipe(x: Int, y: Int, endX: Int, endY: Int) =
            AndroidGuestVm.swipe(context, x, y, endX, endY, target)
        override fun key(key: String) = AndroidGuestVm.key(context, key, target)
        override fun floating(show: Boolean) {
            val pin = if (instanceId != null || sessionId != null) target else null
            if (show) GuestFloatWindow.show(context, id, pin) else GuestFloatWindow.hide(id, pin)
        }
        fun preview(since: Long, fast: Boolean) = AndroidGuestVm.preview(context, explicit(), since, fast)
        private fun explicit() = AndroidGuestVm.Target(instanceId.orEmpty(), sessionId.orEmpty())
        fun files() = LiteGuestFiles(context, explicit())
        fun download(action: String) = AndroidGuestVm.download(context, action)
        fun profile(action: String, profileId: String, name: String, localeMode: String?) =
            AndroidGuestVm.profile(context, action, profileId, name, localeMode)
        fun start(memory: Int?, resolution: String?, graphics: String?) =
            AndroidGuestVm.startGuest(context, memory, resolution, instanceId, graphics)
        fun session(action: String): Map<String, Any?> {
            require(action == "stop" || instanceId != null) { "暂停或继续需要指定实例" }
            return AndroidGuestVm.session(context, action, target)
        }
    }

    class Vmos(context: Context, val connectionId: String?) : GuestBackend(context, "vmos") {
        init { require(connectionId == null || connectionId.isNotBlank()) { "连接标识为空" } }
        override fun status() = VmosGuestVm.status()
        override fun diagnose() = GuestDiagnostics.probe(context, id, connectionId)
        override fun screen() = VmosGuestVm.screen(context, connectionId)
        override fun tap(x: Int, y: Int) = VmosGuestVm.tap(context, x, y, connectionId)
        override fun swipe(x: Int, y: Int, endX: Int, endY: Int) =
            VmosGuestVm.swipe(context, x, y, endX, endY, connectionId)
        override fun key(key: String) = VmosGuestVm.key(context, key, connectionId)
        override fun floating(show: Boolean) {
            if (show) GuestFloatWindow.show(context, id, null, connectionId)
            else GuestFloatWindow.hide(id, null, connectionId)
        }
        fun connect(port: Int) = VmosGuestVm.connect(context, port)
        fun disconnect() = VmosGuestVm.disconnect(connectionId)
        fun connection() = GuestTransfer.bind(context, id, connectionId)
        fun files() = GuestTransfer(connection())
    }

    companion object {
        private fun optional(args: JSONObject, key: String): String? {
            if (!args.has(key)) return null
            return (args.opt(key) as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("$key 需要有效标识")
        }
        @JvmStatic fun internalGuest(context: Context, args: JSONObject): Internal {
            require(!args.has("connectionId")) { "内置虚拟机不接受 VMOS+ 连接标识" }
            return Internal(context, optional(args, "instanceId"), optional(args, "sessionId"))
        }
        @JvmStatic fun vmos(context: Context, args: JSONObject): Vmos {
            require(!args.has("instanceId") && !args.has("sessionId")) { "VMOS+ 不接受内置虚拟机会话标识" }
            return Vmos(context, optional(args, "connectionId"))
        }
    }
}
