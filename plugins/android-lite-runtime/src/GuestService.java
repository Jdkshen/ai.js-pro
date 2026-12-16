// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

public final class GuestService extends Service {
    private String lease;
    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("guest", "独立 Android", NotificationManager.IMPORTANCE_LOW));
        startForeground(0x4c4954, new Notification.Builder(this, "guest")
                .setSmallIcon(android.R.drawable.ic_menu_view).setOngoing(true)
                .setContentTitle("AI.js Pro · 轻量 Android")
                .setContentText("可在 AI.js Pro 的虚拟机页面查看进度或停止实例").build());
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) lease = intent.getStringExtra(LiteProvider.LEASE);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        super.onDestroy();
        final String ended = lease;
        if (ended != null) new Thread(() -> LiteProvider.stopIfOrphaned(ended), "lite-shutdown").start();
    }
}
