package com.jdkshen.aijspro.vm

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Display
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Private bridge to the runtime provider. The verified ARM64 payload is installed on demand.
 * All calls run on the caller's worker. The guest owns its instances and session lifetimes.
 */
object AndroidGuestVm {
    internal const val RUNTIME_VERSION = 5
    internal const val MIN_RUNTIME_VERSION = RUNTIME_VERSION
    private const val AUTHORITY = "com.jdkshen.aijspro.lite.internal"
    private val endpoint get() = Uri.parse("content://$AUTHORITY")

    @Suppress("DEPRECATION")
    private fun providerVersion(context: Context): Int {
        if (android.os.Build.VERSION.SDK_INT < 29 || !android.os.Process.is64Bit() ||
            "arm64-v8a" !in android.os.Build.SUPPORTED_64_BIT_ABIS) return 0
        val provider = context.packageManager.resolveContentProvider(AUTHORITY, 0) ?: return 0
        check(provider.authority == AUTHORITY && provider.packageName == context.packageName &&
            provider.applicationInfo.packageName == context.packageName &&
            provider.applicationInfo.uid == android.os.Process.myUid() &&
            !provider.exported && provider.enabled && provider.applicationInfo.enabled) {
            "内置运行环境身份不匹配，已拒绝连接"
        }
        return RUNTIME_VERSION
    }

    internal fun call(context: Context, action: String, args: JSONObject = JSONObject(), extras: Bundle? = null): Bundle {
        check(providerVersion(context) >= MIN_RUNTIME_VERSION) { "内置运行环境不可用，请确认使用 Android 10 或以上的 ARM64 系统" }
        return invokeVerified(context, action, args, extras)
    }

    private fun invokeVerified(context: Context, action: String, args: JSONObject, extras: Bundle? = null): Bundle {
        val response = context.contentResolver.call(endpoint, action, args.toString(), extras)
            ?: throw IOException("轻量运行时无响应，请刷新确认状态")
        response.getString("error")?.takeIf { it.isNotBlank() }?.let { throw IllegalStateException(it) }
        return response
    }

    internal fun reply(response: Bundle): JSONObject {
        val raw = response.getString("json") ?: throw IOException("轻量运行时未返回状态")
        return try {
            JSONObject(raw).also {
                if (it.optString("state").isBlank()) throw IOException("轻量运行时未返回状态")
            }
        } catch (e: JSONException) {
            throw IOException("无法解析轻量运行时状态", e)
        }
    }

    // Preserve nested objects, lists, primitive types and nulls in both the Flutter and MCP bridges.
    internal fun fields(value: JSONObject): Map<String, Any?> =
        value.keys().asSequence().associateWith { unpack(value.get(it)) }

    private fun unpack(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> fields(value)
        is JSONArray -> List(value.length()) { unpack(value.get(it)) }
        else -> value
    }

    // Match the main phone display, including system bars. The caller can be an MCP
    // service, a small overlay or an Activity on another display.
    @Suppress("DEPRECATION")
    private fun phonePixels(context: Context): Pair<Int, Int>? = try {
        context.applicationContext.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.takeIf { it.isValid }?.let { display ->
                val point = Point()
                display.getRealSize(point)
                point.x to point.y
            }
    } catch (_: RuntimeException) {
        null
    }

    private fun describe(context: Context, result: JSONObject, version: Int = providerVersion(context)): Map<String, Any?> {
        val phone = phonePixels(context)?.let { (w, h) -> GuestHardware.phoneSize(w, h) }
        val state = result.getString("state")
        val available = version >= MIN_RUNTIME_VERSION
        result.put("runtimeIncluded", false)
            .put("runtimeAvailable", available)
            .put("runtimeInstalled", available && result.opt("runtimeInstalled") == true)
            .put("runtimeVersion", version)
            .put("runtimeLatestVersion", RUNTIME_VERSION)
            .put("runtimeUpdateAvailable", false)
            .put("preview", available && result.opt("preview") == true)
            .put("controlTransport", "internal_provider")
            .put("legacyCount", LegacyGuestInventory.count(File(context.noBackupFilesDir, "andvm")))
            .put("phoneResolution", phone ?: JSONObject.NULL)
            .put("active", state in setOf("STARTING", "RUNNING", "PAUSED", "STOPPING"))
            .put("bootFinished", result.optBoolean("bootCompleted"))
            .put("displayWidth", result.optInt("width"))
            .put("displayHeight", result.optInt("height"))
        LiteDownloads.decorate(result)
        return fields(result)
    }

    @JvmStatic
    fun status(context: Context): Map<String, Any?> {
        val version = providerVersion(context)
        if (version < MIN_RUNTIME_VERSION) {
            return describe(context, JSONObject().put("state", "NO_RUNTIME")
                .put("imageInstalled", false).put("instances", JSONArray())
                .put("bootCompleted", false).put("canPause", false)
                .put("screenAvailable", false), version)
        }
        return describe(context, reply(invokeVerified(context, "status", JSONObject())), version)
    }

    @JvmStatic
    fun download(context: Context, action: String): Map<String, Any?> {
        val component = action == "install_runtime"
        require(component || action == "download_rom") { "未知的虚拟机下载操作" }
        val runtime = reply(call(context, "status"))
        if (component && runtime.opt("runtimeInstalled") == true) {
            return describe(context, runtime) + mapOf("alreadyInstalled" to true, "downloadStarted" to false)
        }
        if (!component) check(!runtime.optBoolean("imageInstalled")) { "系统镜像已安装，可直接新建实例" }
        check(runtime.getString("state") in setOf("NO_IMAGE", "STOPPED", "FAILED")) { "请先停机并等待当前任务结束" }
        LiteDownloads.request(context, component)
        return status(context)
    }

    @JvmStatic
    fun importImage(context: Context, uri: Uri): Map<String, Any?> {
        require(uri.scheme == "content") { "请通过系统文件选择器选择 .vrom 镜像" }
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("无法读取所选镜像")
        return fd.use { importRom(context, it) }
    }

    /** The caller owns the read descriptor. The runtime retains its own copy for asynchronous import. */
    @JvmStatic
    fun importRom(context: Context, fd: ParcelFileDescriptor): Map<String, Any?> {
        val extras = Bundle().apply { putParcelable("rom", fd) }
        return describe(context, reply(call(context, "import", extras = extras)))
    }

    @JvmStatic
    fun diagnostics(context: Context): Map<String, Any?> {
        val current = reply(call(context, "status"))
        val id = current.optString("instanceId")
        check(id.isNotBlank()) { "请先选择实例" }
        val session = current.optString("sessionId")
        val result = call(context, "diagnostics", JSONObject().put("instanceId", id).put("sessionId", session))
        val log = result.getString("diag") ?: throw IOException("运行时未返回诊断信息")
        val evidence = reply(result)
        return mapOf("instanceId" to id, "log" to log, "health" to evidence.optString("health"),
            "lastError" to evidence.optString("lastError").take(512),
            "servicesReady" to evidence.opt("servicesReady"), "screenAvailable" to evidence.optBoolean("screenAvailable"),
            "ueventConfigBytes" to evidence.opt("ueventConfigBytes"))
    }

    @JvmStatic
    @JvmOverloads
    fun profile(context: Context, action: String, id: String, name: String, localeMode: String? = null): Map<String, Any?> {
        require(action in setOf("select", "rename", "remove", "create")) { "未知的实例操作" }
        val args = JSONObject()
        if (localeMode != null) {
            require(action == "create" && localeMode in GuestHardware.initialLocales) { "仅新建实例时可选择支持的首次语言" }
            args.put("localeMode", localeMode)
        }
        if (action != "create") {
            require(id.isNotBlank()) { "请选择实例" }
            args.put("id", id)
        }
        if (action == "remove") {
            val selected = reply(call(context, "status")).optString("instanceId")
            check(id != selected) { "请先切换至其他实例" }
            args.put("instanceId", selected)
        }
        if (action == "rename" || action == "create") {
            val title = name.trim()
            require(title.length in 1..40 && title.none { it.isISOControl() }) { "请填写 1～40 个字符的实例名" }
            args.put("name", title)
        }
        return describe(context, reply(call(context, action, args)))
    }

    @JvmStatic
    fun startGuest(context: Context, memoryMiB: Int?, resolution: String?, instanceId: String?, graphics: String?): Map<String, Any?> {
        val driver = graphics ?: "auto"
        require(driver in GuestHardware.graphicsOptions) { "图形渲染仅支持 auto、software、gfxstream" }
        val selected = reply(call(context, "status"))
        check(selected.opt("runtimeInstalled") == true) { "请先下载并校验运行组件（install_runtime）" }
        val id = selected.optString("instanceId")
        check(selected.optBoolean("imageInstalled") && id.isNotBlank()) { "请先导入系统镜像并选择实例" }
        check(instanceId == null || id == instanceId) { "当前实例已切换，请刷新后再启动" }
        check(selected.getString("state") in setOf("STOPPED", "FAILED")) { "请先停止当前实例或等待操作完成" }
        val hardware = GuestHardware.resolve(memoryMiB, resolution) { phonePixels(context) }
        val args = JSONObject().put("instanceId", id).put("width", hardware.width).put("height", hardware.height).put("graphics", driver)
            .put("dpi", hardware.density(context.resources.displayMetrics.densityDpi)).put("memoryMiB", hardware.memoryMiB)
        return describe(context, reply(call(context, "start", args)))
    }

    /** The provider compares both values under its lock before acting. Never retarget a stale screen. */
    data class Target(val instanceId: String, val sessionId: String) {
        init {
            require(instanceId.isNotBlank() && sessionId.isNotBlank()) { "实例或会话标识不能为空" }
        }

        fun args() = JSONObject().put("instanceId", instanceId).put("sessionId", sessionId)

        companion object {
            internal fun from(status: JSONObject, instanceId: String? = null, sessionId: String? = null): Target {
                val id = status.opt("instanceId") as? String
                val session = status.opt("sessionId") as? String
                check(!id.isNullOrBlank() && !session.isNullOrBlank()) { "虚拟机当前没有活动会话" }
                check((instanceId == null || instanceId == id) && (sessionId == null || sessionId == session)) {
                    "实例或会话已变化，请刷新后重试"
                }
                return Target(id, session)
            }
        }
    }

    @JvmStatic
    fun target(context: Context, instanceId: String?, sessionId: String?): Target {
        if (instanceId != null && sessionId != null) return Target(instanceId, sessionId)
        return Target.from(reply(call(context, "status")), instanceId, sessionId)
    }

    internal fun floatingSession(context: Context): Pair<Target, Boolean> {
        val status = reply(call(context, "status"))
        check(status.optBoolean("screenAvailable") && status.optString("state") != "PAUSED") { "虚拟机画面尚不可用" }
        return Target.from(status) to (status.opt("preview") == true)
    }

    @JvmStatic
    fun session(context: Context, action: String, expected: Target): Map<String, Any?> {
        require(action == "stop" || action == "pause" || action == "resume") { "不支持该会话操作" }
        return describe(context, reply(call(context, action, expected.args())))
    }

    // Private Flutter transports. None are exposed through the public MCP action list.
    @JvmStatic
    fun guestSettings(context: Context, action: String, target: Target, op: String, pkg: String): JSONObject {
        require(action == "guest_apps" || action == "guest_phone") { "未知的虚拟机设置" }
        val args = target.args().put("op", op)
        if (action == "guest_apps" && pkg.isNotEmpty()) args.put("packageName", pkg)
        return JSONObject(call(context, action, args).getString("json") ?: throw IOException("未收到客体设置"))
    }

    @JvmStatic
    fun guestAdmin(context: Context, target: Target, op: String): JSONObject {
        val response = call(context, "guest_admin", target.args().put("op", op))
        return JSONObject(response.getString("json") ?: throw IOException("客体管理未返回结果"))
    }

    @JvmStatic
    fun surfacePreview(context: Context, target: Target, sinkId: String, width: Int, height: Int,
                       sinceSeq: Long, surface: android.view.Surface?): Bundle {
        val extras = surface?.let { Bundle().apply { putParcelable("surface", it) } }
        return call(context, "surface_preview", target.args().put("sinkId", sinkId)
            .put("width", width).put("height", height).put("sinceSeq", sinceSeq), extras)
    }

    @JvmStatic
    fun releaseSurface(context: Context, sinkId: String) {
        call(context, "surface_release", JSONObject().put("sinkId", sinkId))
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun screen(context: Context, expected: Target): ByteArray {
        val result = call(context, "screen", expected.args())
        val fd = result.getParcelable<ParcelFileDescriptor>("png") ?: throw IOException("虚拟机没有返回截图")
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use(GuestPng::read)
    }

    /** Both formats absent means the previous frame in this session is still current. */
    data class Preview(val frameSeq: Long, val png: ByteArray?, val jpeg: ByteArray? = null)

    private fun readFastFrame(input: java.io.InputStream): ByteArray {
        val b = GuestPng.readBounded(input, 32 * 1024 * 1024)
        if (b.size < 16 || b[0] != 0xff.toByte() || b[1] != 0xd8.toByte() ||
            b[b.lastIndex - 1] != 0xff.toByte() || b.last() != 0xd9.toByte()) {
            throw IOException("虚拟机 JPEG 预览帧不完整")
        }
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, info)
        if (info.outMimeType != "image/jpeg" || info.outWidth !in 1..4096 ||
            info.outHeight !in 1..4096 || info.outWidth * info.outHeight > 9_000_000) {
            throw IOException("虚拟机预览帧尺寸或格式异常")
        }
        return b
    }

    internal fun previewSequence(sinceSeq: Long, unchanged: Any?, seq: Any?, hasPng: Boolean): Long {
        require(sinceSeq >= -1L) { "画面序号无效" }
        val frameSeq = when (seq) {
            is Long -> seq
            is Int -> seq.toLong()
            else -> throw IOException("未收到客体画面序号")
        }
        if (frameSeq < 0L || unchanged !is Boolean || unchanged == hasPng ||
            (unchanged && frameSeq != sinceSeq)) throw IOException("虚拟机预览帧状态不一致")
        return frameSeq
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    @JvmOverloads
    fun preview(context: Context, expected: Target, sinceSeq: Long, fast: Boolean = false): Preview {
        require(sinceSeq >= -1L) { "画面序号无效" }
        val args = expected.args().put("preview", true).put("sinceSeq", sinceSeq).put("fast", fast)
        val result = call(context, "screen", args)
        return result.getParcelable<ParcelFileDescriptor>("png").use { png ->
            result.getParcelable<ParcelFileDescriptor>("jpeg").use { jpeg ->
                if (jpeg != null && (!fast || png != null)) throw IOException("虚拟机预览格式不一致")
                val seq = previewSequence(sinceSeq, result.get("unchanged"), result.get("frameSeq"), png != null || jpeg != null)
                Preview(seq, png?.let { ParcelFileDescriptor.AutoCloseInputStream(it).use(GuestPng::read) },
                    jpeg?.let { ParcelFileDescriptor.AutoCloseInputStream(it).use(::readFastFrame) })
            }
        }
    }

    private fun dispatch(context: Context, action: String, args: JSONObject) {
        check(call(context, action, args).getBoolean("dispatched")) { "客体未确认收到操作" }
    }

    @JvmStatic
    fun tap(context: Context, x: Int, y: Int, expected: Target) {
        require(x >= 0 && y >= 0) { "坐标不能为负" }
        dispatch(context, "tap", expected.args().put("x", x).put("y", y))
    }

    @JvmStatic
    fun swipe(context: Context, x: Int, y: Int, endX: Int, endY: Int, expected: Target) {
        require(minOf(x, y, endX, endY) >= 0 && (x != endX || y != endY)) { "请提供有效的滑动坐标" }
        dispatch(context, "swipe", expected.args()
            .put("x1", x).put("y1", y).put("x2", endX).put("y2", endY).put("durationMs", 240))
    }

    @JvmStatic
    fun key(context: Context, key: String, expected: Target) {
        val code = when (key) {
            "back" -> KeyEvent.KEYCODE_BACK
            "home" -> KeyEvent.KEYCODE_HOME
            "power" -> KeyEvent.KEYCODE_POWER
            "volume_up" -> KeyEvent.KEYCODE_VOLUME_UP
            "volume_down" -> KeyEvent.KEYCODE_VOLUME_DOWN
            "enter" -> KeyEvent.KEYCODE_ENTER
            else -> throw IllegalArgumentException("未知的客体按键")
        }
        dispatch(context, "key", expected.args().put("code", code))
    }
}
