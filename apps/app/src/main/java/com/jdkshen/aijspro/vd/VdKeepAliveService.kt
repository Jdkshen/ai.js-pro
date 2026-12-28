package com.jdkshen.aijspro.vd

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jdkshen.aijspro.R

/**
 * Main-process foreground keepalive for virtual displays.
 *
 * Declared without android:process in AndroidManifest.xml on purpose: the service, the
 * virtual display host token (VdHost.attachHost) and the internal ADB broker connection
 * must all live in the main app process. An ongoing notification + partial wake lock
 * keeps that process alive after screen off; it is started/stopped by VdHost only while
 * at least one virtual screen is active.
 */
class VdKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val recheck = object : Runnable {
        override fun run() {
            if (VdHost.hasActiveScreens()) handler.postDelayed(this, RECHECK_MS)
            else stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundForVirtualDisplay()
        acquireWakeLock()
        handler.postDelayed(recheck, RECHECK_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(recheck)
        if (!VdHost.hasActiveScreens()) {
            stopSelf()
            return START_NOT_STICKY
        }
        handler.postDelayed(recheck, RECHECK_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(recheck)
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundForVirtualDisplay() {
        val channel = NotificationChannel(CHANNEL, "虚拟屏运行中", NotificationManager.IMPORTANCE_LOW).apply {
            description = "虚拟屏与 ADB 连接的主进程保活"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val entry = Intent()
            .setClassName(this, "com.jdkshen.aijspro.flutterpoc.GlassFlutterActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(this, 31, entry, flags)
        val preview = PendingIntent.getActivity(this, 32,
            Intent(this, VdPreviewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
            // The system-generated bundle for unrelated ADB/MCP notifications opens
            // the launcher instead of this screen. Keep a separate VD entry.
            .setGroup(CHANNEL)
            .setContentTitle("AI.js Pro · 虚拟屏运行中")
            .setContentText("系统隐藏小窗时，轻点这里在应用内继续操作")
            .setOngoing(true)
            .setContentIntent(preview)
            .addAction(R.drawable.ic_ai_js_pro_notification, "应用内预览", preview)
            .addAction(R.drawable.ic_ai_js_pro_notification, "打开 AI.js Pro", content)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aijspro:vd-keepalive").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    companion object {
        const val CHANNEL = "autojs_vd_keepalive"
        const val NOTIFICATION_ID = 1861
        private const val RECHECK_MS = 30_000L
    }
}

/** Starts/stops the main-process keepalive service; safe to call on every VD lifecycle end. */
internal object VdKeepAliveBridge {
    @Synchronized
    fun sync(context: Context, active: Boolean) {
        val app = context.applicationContext
        if (active) {
            try {
                ContextCompat.startForegroundService(app, Intent(app, VdKeepAliveService::class.java))
            } catch (error: RuntimeException) {
                // Android 12+ can reject a background FGS start; retry on the next VD operation.
                android.util.Log.w("VdKeepAlive", "start failed: " + error.javaClass.simpleName)
            }
        } else {
            runCatching { app.stopService(Intent(app, VdKeepAliveService::class.java)) }
        }
    }
}
