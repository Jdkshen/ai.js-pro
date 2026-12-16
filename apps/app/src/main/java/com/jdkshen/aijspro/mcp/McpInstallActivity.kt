package com.jdkshen.aijspro.mcp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider
import com.stardust.util.IntentUtil

/** Separate host for tracked MCP requests. Ordinary app/plugin updates keep their existing entry point. */
class McpInstallActivity : Activity() {
    companion object {
        private const val SETTINGS_REQUEST = 102
        fun startTracked(context: Context, id: String) {
            val intent = Intent(context, McpInstallActivity::class.java).putExtra("installationId", id)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private val id get() = intent.getStringExtra("installationId").orEmpty()
    var foreground = false
        private set

    override fun onResume() {
        super.onResume()
        foreground = true
    }

    override fun onPause() {
        foreground = false
        super.onPause()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (id.isBlank() || !ApkInstallTracker.attach(this, id, state != null)) {
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            if (state == null) {
                try {
                    startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")), SETTINGS_REQUEST)
                } catch (error: RuntimeException) {
                    ApkInstallTracker.fail(this, id, "permission_unavailable", "请在设置中允许 AI.js Pro 安装未知来源应用。")
                }
            }
        } else ApkInstallTracker.stage(this, id)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SETTINGS_REQUEST || isFinishing) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            ApkInstallTracker.fail(this, id, "permission_denied", "请先为 AI.js Pro 开启「安装未知应用」授权。")
        } else ApkInstallTracker.stage(this, id)
    }

    fun launchFallback(path: String) {
        check(!isFinishing && !isDestroyed)
        IntentUtil.installApk(this, path, AppFileProvider.AUTHORITY)
    }
}
