package com.jdkshen.aijspro.vm

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.jdkshen.aijspro.network.UpdateSourceSettings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Downloads only the two pinned VM assets. Never forward update-feed tokens or follow redirects. */
internal object LiteDownloads {
    private val worker = Executors.newSingleThreadExecutor()
    private data class Progress(
        val component: Boolean, val note: String, val done: Long, val total: Long, val failed: Boolean = false
    )
    internal data class Pin(val name: String, val size: Long, val sha256: String) {
        fun verify(length: Long, digest: String) {
            check(length == size && digest == sha256) { "$name 长度或 SHA-256 校验失败" }
        }
    }

    internal fun runtimePin(lock: JSONObject): Pin {
        val size = lock.opt("size")
        val version = lock.opt("version")
        val digest = lock.optString("sha256")
        check(version == AndroidGuestVm.RUNTIME_VERSION && (size is Int || size is Long) &&
            (size as Number).toLong() in 1L..96L * 1024 * 1024 && digest.matches(Regex("[a-f0-9]{64}"))) {
            "运行组件清单无效"
        }
        return Pin("AIjsPro-AndroidLite-$version.zip", (size as Number).toLong(), digest)
    }

    @Volatile private var progress: Progress? = null

    internal fun urlFor(configured: String, name: String): String {
        val uri = runCatching { URI(configured.trim()) }.getOrNull() ?: return ""
        val host = uri.host?.lowercase() ?: return ""
        val ip = host.split('.').mapNotNull { it.toIntOrNull() }
        val local = ip.size == 4 && host == ip.joinToString(".") && ip.all { it in 0..255 } &&
            (ip[0] == 10 || ip[0] == 192 && ip[1] == 168 || ip[0] == 172 && ip[1] in 16..31)
        if (!local && !host.endsWith(".local") && !host.endsWith(".lan") &&
            !host.startsWith("[fc") && !host.startsWith("[fd") && !host.startsWith("[fe80:")) return ""
        if (uri.rawUserInfo != null || uri.scheme !in setOf("http","https") || uri.port == 0 || uri.port > 65535) return ""
        val relative = if (uri.path.endsWith("/components/components.json")) "../" else ""
        return uri.resolve(relative + "android-lite/" + name).toASCIIString()
    }

    fun decorate(status: JSONObject) {
        val p = progress ?: return
        if (status.optBoolean("active") || status.optString("state") == "IMPORTING") return
        if (p.failed && status.optBoolean(if (p.component) "runtimeInstalled" else "imageInstalled")) {
            synchronized(this) { if (progress === p) progress = null }
            return
        }
        if (p.failed) {
            status.put("lastError",p.note).put("state","FAILED")
        } else {
            status.put("state","IMPORTING").put("archiveNote",p.note)
                .put("archiveKind", if (p.component) "runtime" else "rom")
                .put("archiveDone",p.done).put("archiveTotal",p.total)
        }
    }

    @Synchronized fun request(context: Context, component: Boolean) {
        check(progress?.failed != false) { "正在下载，请等当前任务结束" }
        val app = context.applicationContext
        check(android.os.Build.VERSION.SDK_INT >= 29 && "arm64-v8a" in android.os.Build.SUPPORTED_64_BIT_ABIS) {
            "轻量 Android 需要 Android 10 或更高版本及 64 位 ARM 系统"
        }
        val pin = if (component) {
            app.assets.open("licenses/android-lite/embedded.json").bufferedReader().use {
                runtimePin(JSONObject(it.readText()))
            }
        } else Pin("android13-arm64-1.vrom", 955243114L,
            "ee227c9fdd17e4f4426e373c98e3fd0da8f4fb642b3663a58db0d104005ece47")
        val url = urlFor(UpdateSourceSettings.customUrl(app), pin.name)
        check(url.isNotEmpty()) { "请先设置局域网更新源" }
        val note = if (component) "下载运行组件" else "下载 Android 13 系统镜像"
        val cache = File(app.cacheDir, "updates").apply { mkdirs() }
        val reserve = if (component) 96L * 1024 * 1024 else 5400000000L
        check(cache.usableSpace > pin.size + reserve) { "存储空间不足" }
        val temp = File.createTempFile(pin.name, ".part", cache)
        progress = Progress(component, note, 0, pin.size)
        worker.execute {
            try {
                val connection = URI(url).toURL().openConnection() as HttpURLConnection
                val digest = MessageDigest.getInstance("SHA-256")
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 7000
                    connection.readTimeout = 30000
                    connection.setRequestProperty("Accept-Encoding","identity")
                    check(connection.responseCode == 200) { "局域网下载失败 HTTP ${connection.responseCode}" }
                    val total = connection.contentLengthLong
                    check(total == pin.size) { "下载文件大小异常" }
                    connection.inputStream.use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(256 * 1024)
                            var done = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                done += n
                                check(done <= total) { "文件超出声明长度" }
                                digest.update(buffer,0,n)
                                output.write(buffer,0,n)
                                progress = Progress(component, note, done, total)
                            }
                            check(done == total) { "文件下载不完整" }
                            output.fd.sync()
                        }
                    }
                } finally { connection.disconnect() }
                val sha = digest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
                pin.verify(temp.length(), sha)
                ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    if (component) {
                        progress = Progress(true, "核验并安装运行组件", pin.size, pin.size)
                        val extras = Bundle().apply { putParcelable("runtime", fd) }
                        val result = AndroidGuestVm.call(app, "install_runtime", extras = extras)
                        check(AndroidGuestVm.reply(result).opt("runtimeInstalled") == true) {
                            "运行组件安装结果未确认，请刷新重试"
                        }
                    } else AndroidGuestVm.importRom(app, fd)
                }
                progress = null
            } catch (e: Exception) {
                progress = Progress(component, e.message ?: "下载失败", 0, 0, true)
            } finally { temp.delete() }
        }
    }
}
