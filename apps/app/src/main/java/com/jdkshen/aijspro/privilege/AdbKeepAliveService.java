package com.jdkshen.aijspro.privilege;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.service.notification.StatusBarNotification;

import com.jdkshen.aijspro.R;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Visible lifetime of a locally requested session. Never initiates a connection or restores one. */
public final class AdbKeepAliveService extends Service {
    private static final String CHANNEL = "internal_adb_keep_alive";
    private static final int NOTIFICATION_ID = 1860;
    private static final String START = "aijs.privilege.keepalive.START";
    private static final String STOP = "aijs.privilege.keepalive.STOP.";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static volatile Session current;

    private static final class Session {
        final String token = UUID.randomUUID().toString();
        final CountDownLatch ready = new CountDownLatch(1);
        volatile boolean visible;
        volatile String failure;
        AdbKeepAliveService service; // Main thread only.
    }

    private Session owner;
    private int lastStartId;
    private PendingIntent stopAction;
    private final Runnable monitor = this::checkNotification;

    /** Called on a worker only after the user enables continuous mode in local settings. */
    public static void startChecked(Context context) {
        if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("内置 ADB 保活需要 Android 11 或更高版本");
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("请在工作线程启动内置 ADB 保活");
        Context app = context.getApplicationContext();
        try {
            checkChannel(app, true);
        } catch (IllegalStateException unavailable) {
            throw unavailable;
        } catch (RuntimeException denied) {
            throw new IllegalStateException("系统拒绝创建内置 ADB 保活通知，请检查系统通知设置", denied);
        }
        final Session session;
        final boolean launch;
        synchronized (LOCK) {
            launch = current == null;
            if (launch) current = new Session();
            session = current;
        }
        if (launch) {
            try {
                Intent intent = new Intent(app, AdbKeepAliveService.class)
                        .setAction(START).putExtra("session", session.token);
                if (app.startForegroundService(intent) == null) {
                    cancel(session, "系统未启动内置 ADB 保活服务，请返回应用后重试");
                }
            } catch (RuntimeException denied) {
                cancel(session, "系统拒绝启动内置 ADB 保活，请保持应用在前台并检查通知权限");
            }
        }
        try {
            if (!session.ready.await(4, TimeUnit.SECONDS)) {
                cancel(session, "未能确认保活通知已显示，请检查系统通知设置后重试");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cancel(session, "启动内置 ADB 保活已中断");
        }
        if (current != session || !session.visible) {
            throw new IllegalStateException(session.failure == null ? "启动内置 ADB 保活已取消" : session.failure);
        }
    }

    public static boolean running() {
        Session session = current;
        return session != null && session.visible;
    }

    public static void stop(Context context) {
        cancel(current, "内置 ADB 保活已结束");
    }

    private static boolean retire(Session session, String reason) {
        synchronized (LOCK) {
            if (session == null || session != current) return false;
            session.failure = reason;
            current = null;
            session.ready.countDown();
            return true;
        }
    }

    private static void cancel(Session session, String reason) {
        if (!retire(session, reason)) return;
        // A pending start must still reach startForeground. Never stop a newer session.
        MAIN.post(() -> {
            AdbKeepAliveService service = session.service;
            if (service != null && service.owner == session) service.finish(reason, false, false);
        });
    }

    private static NotificationManager checkChannel(Context context, boolean create) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) throw new IllegalStateException("系统通知服务不可用");
        if ((Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) || !manager.areNotificationsEnabled()) {
            throw new IllegalStateException("请先允许 AI.js Pro 发送通知，再开启内置 ADB 保活");
        }
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        if (channel == null && create) {
            channel = new NotificationChannel(CHANNEL, "内置 ADB 保活", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            channel = manager.getNotificationChannel(CHANNEL);
        }
        if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            throw new IllegalStateException("请在系统通知设置中打开“内置 ADB 保活”通知类别");
        }
        return manager;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        String action = intent == null ? null : intent.getAction();
        if (START.equals(action)) {
            String token = intent.getStringExtra("session");
            Session next = current;
            if (next == null || !next.token.equals(token)) {
                if (owner == null) {
                    // The worker may have timed out while Android was dispatching this start.
                    try { promote(token); } catch (RuntimeException ignored) { }
                    finish("启动已取消", false, false);
                }
            } else if (owner != next) {
                clearCallbacks();
                owner = next;
                next.service = this;
                try {
                    promote(token);
                    MAIN.post(monitor);
                } catch (RuntimeException denied) {
                    finish("系统拒绝显示保活前台通知，请检查通知权限及系统前台服务限制", false, false);
                }
            }
        } else if (owner != null && (STOP + owner.token).equals(action)) {
            finish("已从通知结束保活", true, false);
        } else if (owner == null) {
            stopSelfResult(startId);
        }
        return START_NOT_STICKY;
    }

    private void promote(String token) {
        Intent stop = new Intent(this, AdbKeepAliveService.class).setAction(STOP + token);
        stopAction = PendingIntent.getService(this, NOTIFICATION_ID, stop, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
                .setContentTitle("内置 ADB 持续模式")
                .setContentText("结束保活将关闭自动重连，正在运行的任务和屏幕不受影响。")
                .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setDeleteIntent(stopAction)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,
                        "结束保活", stopAction).build());
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, builder.build());
        }
    }

    private boolean hasStopAction() {
        for (StatusBarNotification posted : checkChannel(this, false).getActiveNotifications()) {
            if (posted.getId() != NOTIFICATION_ID || posted.getTag() != null
                    || !getPackageName().equals(posted.getPackageName())) continue;
            Notification notification = posted.getNotification();
            if (!CHANNEL.equals(notification.getChannelId()) || notification.actions == null) continue;
            for (Notification.Action action : notification.actions) {
                if (action != null && stopAction.equals(action.actionIntent)) return true;
            }
        }
        return false;
    }

    private void checkNotification() {
        Session session = owner;
        if (session == null || session != current) return;
        try {
            if (!hasStopAction()) {
                if (!session.visible) MAIN.postDelayed(monitor, 150);
                else finish("内置 ADB 保活通知已消失", false, false);
                return;
            }
        } catch (RuntimeException failure) {
            finish("无法确认内置 ADB 保活通知：" + failure.getMessage(), false, false);
            return;
        }
        synchronized (LOCK) {
            if (current != session) return;
            session.visible = true;
            session.ready.countDown();
        }
        MAIN.postDelayed(monitor, 5_000);
    }

    private void clearCallbacks() {
        MAIN.removeCallbacks(monitor);
        if (stopAction != null) stopAction.cancel();
        stopAction = null;
        if (owner != null) owner.service = null;
        owner = null;
    }

    private void finish(String reason, boolean byUser, boolean destroying) {
        Session session = owner;
        boolean notify = retire(session, reason);
        clearCallbacks();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (!destroying) stopSelfResult(lastStartId);
        if (notify && byUser) InternalAdbKeepAlive.stopFromNotification(getApplicationContext());
        else if (notify && session.visible) InternalAdbKeepAlive.notificationLost(getApplicationContext());
    }

    @Override public void onDestroy() {
        if (owner != null) finish("内置 ADB 保活服务已停止", false, true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
