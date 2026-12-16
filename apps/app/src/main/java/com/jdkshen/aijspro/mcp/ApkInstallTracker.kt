package com.jdkshen.aijspro.mcp

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.UUID
import com.jdkshen.aijspro.mcp.ApkInstallPolicy as Policy

/**
 * Only requests explicitly submitted for tracking are recorded. The MCP service, host
 * activity and private result receiver all run in the application process.
 */
object ApkInstallTracker {
    private const val PREFS = "mcp.apk.install.v1"
    private const val MAX_ROWS = 50
    private val staging = mutableSetOf<String>()
    private val hosts = mutableMapOf<String, WeakReference<McpInstallActivity>>()
    private val confirmations = mutableMapOf<String, Intent>()
    private var queued: Boolean? = null
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun read(context: Context, id: String): JSONObject? =
        prefs(context).getString(id, null)?.let { value ->
            runCatching { JSONObject(value) }.getOrNull()?.takeIf {
                it.optString("installationId") == id && it.has("startedAt") && it.has("stageStartedAt") && it.has("status")
            }
        }
    private val JSONObject.id get() = getString("installationId")
    private val JSONObject.stage get() = getString("status")
    private val JSONObject.session get() = optInt("sessionId", -1)
    private fun rows(context: Context) = prefs(context).all.keys.mapNotNull { read(context, it) }
        .sortedByDescending { it.getLong("startedAt") }

    private fun save(context: Context, row: JSONObject, stage: String, reason: String? = null, hint: String? = null) {
        val now = System.currentTimeMillis()
        if (row.optString("status") != stage) {
            row.put("stageStartedAt", now)
            row.put("status", stage)
        }
        row.put("updatedAt", now).put("pending", Policy.pending(stage))
            .put("errorCode", reason).put("hint", hint)
        check(prefs(context).edit().putString(row.id, row.toString()).commit()) { "无法保存安装结果" }
        queued = if (stage == Policy.QUEUED) true else null
        if (!Policy.pending(stage) || stage == Policy.CONFIRM) {
            confirmations.remove(row.id)
            hosts.remove(row.id)?.get()?.let { host -> host.runOnUiThread { host.finish() } }
        }
    }

    private fun abandon(context: Context, session: Int): Boolean = session < 0 || runCatching {
        context.packageManager.packageInstaller.abandonSession(session)
    }.isSuccess

    private fun refresh(context: Context, row: JSONObject): JSONObject {
        if (!Policy.pending(row.stage)) return row
        val info = if (row.session < 0) null else runCatching {
            context.packageManager.packageInstaller.mySessions.firstOrNull { it.sessionId == row.session }
        }
        val exists = info?.takeIf { it.isSuccess }?.let { it.getOrNull() != null }
        val active = info?.getOrNull()
        val age = System.currentTimeMillis() - row.getLong("stageStartedAt")
        if (row.stage == Policy.CONFIRM && active?.isActive == true &&
            active.progress > row.optDouble("progressAtConfirmation", 1.0) + 0.0001) {
            save(context, row, Policy.INSTALLING)
            return row
        }
        val next = Policy.reconcile(row.stage, age, exists, row.id in staging)
        if (next != row.stage) {
            val expired = next == Policy.EXPIRED && abandon(context, row.session)
            save(context, row, if (expired) Policy.EXPIRED else Policy.UNCERTAIN,
                if (exists == false) "session_missing" else "stage_timeout",
                if (expired) "等待已过期，可再次提交。" else "系统会话或回调不可用，请核对已安装版本后再试。")
        }
        return row
    }

    @JvmStatic @Synchronized
    fun submit(context: Context, apk: File, packageName: String, version: Long,
               versionName: String?, sha256: String): JSONObject {
        val records = rows(context).map { refresh(context, it) }
        records.firstOrNull { Policy.pending(it.stage) }?.let {
            throw IllegalStateException("请先完成或取消上一项安装，installationId=" + it.id)
        }
        if (records.size >= MAX_ROWS) {
            val editor = prefs(context).edit()
            records.drop(MAX_ROWS - 1).forEach { editor.remove(it.id) }
            check(editor.commit()) { "无法清理旧安装记录" }
        }
        val row = JSONObject().put("installationId", UUID.randomUUID().toString())
            .put("startedAt", System.currentTimeMillis()).put("apkPath", apk.absolutePath)
            .put("packageName", packageName).put("versionCode", version).put("versionName", versionName.orEmpty())
            .put("sha256", sha256)
        save(context, row, Policy.QUEUED)
        try {
            McpInstallActivity.startTracked(context, row.id)
        } catch (error: RuntimeException) {
            save(context, row, Policy.FAILED, "installer_unavailable", error.message ?: "系统安装界面不可用。")
        }
        return row
    }

    /** Android can defer an activity launch from a background service. Retry only on returning to the app. */
    @Synchronized
    fun resume(activity: Activity) {
        if (activity.isFinishing) return
        if (queued == false) return
        val row = rows(activity).firstOrNull { it.stage == Policy.QUEUED }
        queued = row != null
        if (row == null) return
        if (refresh(activity, row).stage != Policy.QUEUED) return
        try {
            if (row.session >= 0) {
                val confirmation = confirmations[row.id]
                if (confirmation != null) confirm(activity, row, confirmation)
                else {
                    abandon(activity, row.session)
                    save(activity, row, Policy.UNCERTAIN, "confirmation_lost", "请核对系统安装状态后再次提交。")
                }
            } else if (activity !is McpInstallActivity) {
                McpInstallActivity.startTracked(activity, row.id)
            }
        } catch (error: RuntimeException) {
            save(activity, row, Policy.FAILED, "installer_unavailable", error.message)
        }
    }

    @JvmStatic @Synchronized
    fun records(context: Context): List<JSONObject> = rows(context).map { refresh(context, it) }

    @JvmStatic @Synchronized
    fun status(context: Context, id: String): JSONObject =
        refresh(context, requireNotNull(read(context, id)) { "找不到安装记录：$id" })

    @JvmStatic @Synchronized
    fun cancel(context: Context, id: String): JSONObject {
        val row = status(context, id)
        if (Policy.pending(row.stage)) {
            if (abandon(context, row.session)) {
                save(context, row, Policy.CANCELLED, "cancel_requested", "已撤销安装请求，系统确认页可能需要手动关闭。")
            } else {
                row.put("hint", "系统暂时无法撤销会话，请在确认页取消或稍后再次查询状态。")
            }
        }
        return row.put("cancelled", row.stage == Policy.CANCELLED)
    }

    @Synchronized
    fun clear(context: Context): Int {
        val ended = records(context).filterNot { Policy.pending(it.stage) }
        val editor = prefs(context).edit()
        ended.forEach { editor.remove(it.id) }
        check(editor.commit()) { "无法清除安装记录" }
        return ended.size
    }

    @JvmStatic @Synchronized
    fun attach(activity: McpInstallActivity, id: String, restored: Boolean): Boolean {
        val row = read(activity, id)?.let { refresh(activity, it) } ?: return false
        if (row.stage != Policy.QUEUED && !(restored && row.stage == Policy.PERMISSION)) return false
        if (row.session >= 0) return false
        hosts[id] = WeakReference(activity)
        save(activity, row, Policy.PERMISSION)
        return true
    }

    @JvmStatic @Synchronized
    fun fail(context: Context, id: String?, code: String, hint: String) {
        if (id == null) return
        val row = read(context, id) ?: return
        if (Policy.pending(row.stage)) save(context, row, Policy.FAILED, code, hint)
    }

    @JvmStatic @Synchronized
    fun stage(activity: McpInstallActivity, id: String) {
        val row = read(activity, id)?.let { refresh(activity, it) }
        if (row == null || row.stage != Policy.PERMISSION || !staging.add(id)) {
            activity.finish()
            return
        }
        save(activity, row, Policy.STAGING)
        val context = activity.applicationContext
        kotlin.concurrent.thread(name = "apk-stage") {
            try {
                val installer = context.packageManager.packageInstaller
                val apk = File(row.getString("apkPath"))
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setSize(apk.length())
                params.setAppPackageName(row.getString("packageName"))
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                val session = installer.createSession(params)
                try {
                    synchronized(this) {
                        check(read(context, id)?.stage == Policy.STAGING)
                        save(context, row.put("sessionId", session), Policy.STAGING)
                    }
                    installer.openSession(session).use { handle ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        handle.openWrite("base.apk", 0, apk.length()).use { output ->
                            java.security.DigestInputStream(apk.inputStream(), digest).use { it.copyTo(output, 65536) }
                            handle.fsync(output)
                        }
                        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                        if (actual != row.getString("sha256")) {
                            fail(context, id, "apk_changed", "提交后 APK 内容已变化，请重新选择文件。")
                            abandon(context, session)
                            return@thread
                        }
                        val callback = Intent(context, ApkInstallResultReceiver::class.java)
                            .setData(Uri.parse("aijs-install://result/$id"))
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val sender = PendingIntent.getBroadcast(context, session, callback, flags).intentSender
                        synchronized(this) {
                            check(read(context, id)?.stage == Policy.STAGING)
                            save(context, row, Policy.INSTALLING)
                            handle.commit(sender)
                        }
                    }
                } catch (error: Exception) {
                    abandon(context, session)
                    throw error
                }
            } catch (error: Exception) {
                val unchanged = runCatching { ToolkitIo.sha(File(row.getString("apkPath"))) == row.getString("sha256") }
                    .getOrDefault(false)
                if (unchanged) activity.runOnUiThread { fallback(activity, id, error) }
                else fail(context, id, "apk_changed", "APK 已变化或无法读取，请重新选择。")
            } finally {
                synchronized(this) {
                    if (read(context, id)?.stage != Policy.STAGING) staging.remove(id)
                }
                Handler(Looper.getMainLooper()).postDelayed({ if (!activity.isFinishing) activity.finish() }, 15_000L)
            }
        }
    }

    @Synchronized
    private fun fallback(activity: McpInstallActivity, id: String, error: Exception) {
        staging.remove(id)
        val row = read(activity, id) ?: return
        when (row.stage) {
            Policy.STAGING -> try {
                row.remove("sessionId")
                activity.launchFallback(row.getString("apkPath"))
                save(activity, row, Policy.UNCERTAIN, "external_installer",
                    "外部安装器没有可靠回调，请手动核对版本。")
            } catch (failure: RuntimeException) {
                save(activity, row, Policy.FAILED, "installer_unavailable", failure.message)
            }
            Policy.INSTALLING -> save(activity, row, Policy.UNCERTAIN, "commit_error", error.message)
        }
    }

    private fun confirm(context: Context, row: JSONObject, intent: Intent) {
        val progress = runCatching {
            context.packageManager.packageInstaller.getSessionInfo(row.session)?.progress
        }.getOrNull()
        progress?.let { row.put("progressAtConfirmation", it.toDouble()) }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            save(context, row, Policy.CONFIRM)
        } catch (error: RuntimeException) {
            abandon(context, row.session)
            save(context, row, Policy.FAILED, "confirmation_unavailable", error.message)
        }
    }

    @Synchronized
    internal fun receive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        val row = read(context, id) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (status == Int.MIN_VALUE || !Policy.acceptCallback(
                row.stage, row.session, session, status == PackageInstaller.STATUS_SUCCESS)) return
        row.put("androidStatus", status)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                val host = hosts[id]?.get()?.takeIf { it.foreground && !it.isFinishing && !it.isDestroyed }
                if (confirmation == null) {
                    abandon(context, row.session)
                    save(context, row, Policy.FAILED, "confirmation_missing", "未收到系统确认页，请重新提交。")
                } else if (host == null) {
                    confirmations[id] = confirmation
                    save(context, row, Policy.QUEUED)
                } else confirm(host, row, confirmation)
            }
            PackageInstaller.STATUS_SUCCESS -> save(context, row, Policy.INSTALLED)
            PackageInstaller.STATUS_FAILURE_ABORTED -> save(context, row, Policy.CANCELLED, "user_cancelled")
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(360)
                val (reason, hint) = Policy.failure(message, status == PackageInstaller.STATUS_FAILURE_BLOCKED)
                save(context, row.put("message", message), Policy.FAILED, reason, hint)
            }
        }
    }
}

/** Explicit, non-exported broadcast target survives destruction of the transient activity. */
class ApkInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ApkInstallTracker.receive(context, intent)
    }
}
