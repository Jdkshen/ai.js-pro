package com.jdkshen.aijspro.vm

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Connects to an explicitly selected VMOS+ instance through its own ADB port. */
object VmosGuestVm {
    private const val PACKAGE = "com.vmos.plus"
    private const val DEFAULT_TIMEOUT = 12L
    private const val CONNECT_TIMEOUT = 30L
    private const val READY_MARKER = "vmos-android15-ready"
    private const val IDENTITY_COMMAND =
        "getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; " +
            "settings get secure android_id; " +
            "if [ \"\$(getprop sys.boot_completed)\" = 1 ] && [ \"\$(getprop ro.vmos.adb.open)\" = 1 ] && " +
            "[ -f /vendor/etc/init/zz-vmos-override.rc ] && [ -f /vendor/etc/vintf/manifest/vmos-audio.xml ]; " +
            "then printf '$READY_MARKER\\n'; fi"
    private val lock = Any()
    private var selection = 0L
    private var current: Instance? = null

    internal data class GuestIdentity(
        val model: String,
        val release: String,
        val androidId: String,
    )
    internal class Instance(val socket: Socket, val adb: GuestAdb, val identity: GuestIdentity) {
        // Never expose the device's android_id or rely on a reused TCP port.
        val connectionId: String = java.util.UUID.randomUUID().toString()
    }

    @JvmStatic
    fun status(): Map<String, Any?> = synchronized(lock) {
        val instance = current
        GuestCapabilities.status("vmos", mapOf(
            "state" to if (instance == null) "DISCONNECTED" else "RUNNING",
            "active" to (instance != null),
            "screenAvailable" to (instance != null),
            "port" to instance?.socket?.port,
            "connectionId" to instance?.connectionId,
            "adbTransport" to "local_tcp",
            "model" to instance?.identity?.model,
            "release" to instance?.identity?.release,
        ))
    }

    @JvmStatic
    fun connect(context: Context, port: Int): Map<String, Any?> {
        require(port in 1..65535) { "请输入 VMOS+ Android 15 实例的 ADB 端口" }
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            throw IllegalStateException("请在这台手机上安装并启动 VMOS+")
        }
        val requested = selectNewInstance()
        val socket = connectToLocalAddress(port, localAddresses(context))
        try {
            val adb = GuestAdb(socket.getInputStream(), socket.getOutputStream(), { socket.soTimeout = it }, deadline(CONNECT_TIMEOUT))
            adb.connect { GuestAdbIdentity.load(context, "vmos-guest-adb.key") }
            val identity = readIdentity(adb)
            return synchronized(lock) {
                check(requested == selection) { "实例连接选项已改变，请重试" }
                current = Instance(socket, adb, identity)
                status()
            }
        } catch (failure: Exception) {
            runCatching { socket.close() }
            throw failure
        }
    }

    @JvmStatic
    @JvmOverloads
    fun disconnect(connectionId: String? = null): Map<String, Any?> {
        selectNewInstance(connectionId)
        return status()
    }

    @JvmStatic
    @JvmOverloads
    fun screen(context: Context, connectionId: String? = null): ByteArray =
        withAdb(context, instance(connectionId), DEFAULT_TIMEOUT, GuestAdb::screenshot)

    @JvmStatic
    @JvmOverloads
    fun tap(context: Context, x: Int, y: Int, connectionId: String? = null) {
        require(x >= 0 && y >= 0) { "点击坐标必须是非负整数" }
        sendInput(context, connectionId, "input tap $x $y")
    }

    @JvmStatic
    @JvmOverloads
    fun swipe(context: Context, x: Int, y: Int, endX: Int, endY: Int, connectionId: String? = null) {
        require(minOf(x, y, endX, endY) >= 0 && (x != endX || y != endY)) { "请使用客体截图中的不同起止坐标" }
        sendInput(context, connectionId, "input swipe $x $y $endX $endY 300")
    }

    @JvmStatic
    @JvmOverloads
    fun key(context: Context, key: String, connectionId: String? = null) {
        val keyCode = when (key) {
            "enter" -> "KEYCODE_ENTER"
            "back" -> "KEYCODE_BACK"
            "home" -> "KEYCODE_HOME"
            "power" -> "KEYCODE_POWER"
            "volume_up" -> "KEYCODE_VOLUME_UP"
            "volume_down" -> "KEYCODE_VOLUME_DOWN"
            else -> throw IllegalArgumentException("未知的虚拟机按键：$key")
        }
        sendInput(context, connectionId, "input keyevent $keyCode")
    }

    internal fun requireConnection(expected: String?, actual: String?) {
        check(expected == null || expected.isNotBlank() && expected == actual) {
            "VMOS+ 连接已变化，请刷新状态"
        }
    }

    internal fun instance(connectionId: String? = null): Instance = synchronized(lock) {
        requireConnection(connectionId, current?.connectionId)
        checkNotNull(current) { "请先在工具链连接 VMOS+ 实例" }
    }

    internal fun <T> withAdb(context: Context, instance: Instance, timeoutSeconds: Long, action: (GuestAdb) -> T): T =
        synchronized(instance) {
            requireCurrent(instance)
            val adb = instance.adb
            adb.renewDeadline(deadline(timeoutSeconds))
            try {
                check(instance.socket.inetAddress in localAddresses(context)) { "手机的本机地址已改变，请重新连接 VMOS+" }
                check(readIdentity(adb) == instance.identity) { "VMOS+ 实例已改变，请重新连接" }
                requireCurrent(instance)
                action(adb)
            } catch (failure: IOException) {
                closeInstance(instance)
                throw failure
            } catch (failure: IllegalStateException) {
                closeInstance(instance)
                throw failure
            }
        }

    private fun selectNewInstance(connectionId: String? = null): Long {
        val (requested, previous) = synchronized(lock) {
            requireConnection(connectionId, current?.connectionId)
            val previous = current
            current = null
            ++selection to previous
        }
        if (previous != null) runCatching { previous.socket.close() }
        return requested
    }

    private fun closeInstance(instance: Instance) {
        synchronized(lock) {
            if (current === instance) current = null
        }
        runCatching { instance.socket.close() }
    }

    private fun requireCurrent(instance: Instance) {
        synchronized(lock) { check(current === instance) { "VMOS+ 连接已改变，请重试" } }
    }

    private fun sendInput(context: Context, connectionId: String?, command: String) {
        val result = withAdb(context, instance(connectionId), DEFAULT_TIMEOUT) { it.shell(command) }
        if (result.exitCode != 0) throw IOException(result.stderr.ifBlank { "VMOS+ 输入失败" })
    }

    private fun readIdentity(adb: GuestAdb): GuestIdentity = verifiedIdentity(adb.shell(IDENTITY_COMMAND))

    internal fun verifiedIdentity(response: GuestAdb.ShellResult): GuestIdentity {
        val lines = response.stdout.trimEnd().lines()
        check(response.exitCode == 0 && !response.truncated &&
            lines.size == 5 && lines[0].isNotBlank() && lines[1] == "15" && lines[2] == "35" &&
            lines[4] == READY_MARKER) {
            "无法确认这是 VMOS+ Android 15 客体，请检查实例和端口"
        }
        val androidId = lines[3]
        check(androidId.matches(Regex("[0-9a-fA-F]{1,16}")) && androidId.any { it != '0' }) {
            "VMOS+ 尚未返回实例标识，请稍后重试"
        }
        return GuestIdentity(lines[0], lines[1], androidId)
    }

    private fun localAddresses(context: Context): List<InetAddress> {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val current = network?.activeNetwork?.let { network.getLinkProperties(it) }
        return (listOf(InetAddress.getByName("127.0.0.1"), InetAddress.getByName("::1")) +
            current?.linkAddresses.orEmpty().map { it.address }).distinct()
    }

    private fun connectToLocalAddress(port: Int, addresses: List<InetAddress>): Socket {
        var lastFailure: IOException? = null
        for (address in addresses) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), 1500)
                return socket
            } catch (failure: IOException) {
                runCatching { socket.close() }
                lastFailure = failure
            }
        }
        throw IOException("无法连接 VMOS+ ADB，请确认实例正在运行且已启用 ADB", lastFailure)
    }

    private fun deadline(timeoutSeconds: Long): Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
}
