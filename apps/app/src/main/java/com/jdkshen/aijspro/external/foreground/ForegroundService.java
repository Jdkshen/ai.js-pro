package com.jdkshen.aijspro.external.foreground;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.widget.RemoteViews;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.ui.main.MainActivity;
import com.stardust.autojs.execution.ScriptProcessIdentity;

public class ForegroundService extends Service {


    private static final String TAG = "ForegroundService";
    static final int NOTIFICATION_ID = 1;
    static final String CHANEL_ID = ForegroundService.class.getName() + ".foreground";
    /** 通知栏「停止」按钮的 action：只停脚本，不动普通的前台保活启动流程。 */
    public static final String ACTION_STOP_ALL_SCRIPTS =
            ForegroundService.class.getName() + ".action.STOP_ALL_SCRIPTS";
    private static final String ACTION_REQUEST_IDLE_STOP =
            ForegroundService.class.getName() + ".action.REQUEST_IDLE_STOP";
    private static final long IDLE_STOP_DELAY_MS = 2500L;
    private static final Object LEASE_LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable IDLE_STOP = ForegroundService::stopIfIdle;
    private static int sExecutionLeases;
    // These fields are only used in the service's owning (application) process.
    private static ForegroundService sService;
    private static boolean sStartPending;
    private static boolean sExplicitIdleStop;
    private static long sIdleStopGeneration;
    private RunningScriptNotifications runningNotifications;
    private int mLastStartId;
    private boolean mPromoted;

    public static void start(Context context) {
        if (!isServiceProcess(context)) {
            requestStart(context);
            return;
        }
        synchronized (LEASE_LOCK) {
            MAIN.removeCallbacks(IDLE_STOP);
            sExplicitIdleStop = false;
            sIdleStopGeneration++;
            if (sService != null || sStartPending) return;
            sStartPending = true;
            try {
                requestStart(context);
            } catch (RuntimeException error) {
                sStartPending = false;
                throw error;
            }
        }
    }

    private static void requestStart(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(new Intent(context, ForegroundService.class));
        } else {
            context.startService(new Intent(context, ForegroundService.class));
        }
    }

    public static void stop(Context context) {
        if (isServiceProcess(context)) {
            scheduleIdleStop(!(context instanceof ForegroundService));
            return;
        }
        // An isolated process does not own the service or its start IDs.
        try {
            context.startService(new Intent(context, ForegroundService.class)
                    .setAction(ACTION_REQUEST_IDLE_STOP));
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot forward foreground idle-stop request", error);
        }
    }

    private static boolean isServiceProcess(Context context) {
        return ScriptProcessIdentity.suffix(context).isEmpty();
    }

    private static void scheduleIdleStop(boolean explicit) {
        synchronized (LEASE_LOCK) {
            if (sExecutionLeases != 0 || (sService == null && !sStartPending)) return;
            sExplicitIdleStop |= explicit;
            sIdleStopGeneration++;
            MAIN.removeCallbacks(IDLE_STOP);
            MAIN.postDelayed(IDLE_STOP, IDLE_STOP_DELAY_MS);
        }
    }

    private static void stopIfIdle() {
        long generation;
        synchronized (LEASE_LOCK) {
            if (sExecutionLeases != 0 || (!sExplicitIdleStop && Pref.isForegroundServiceEnabled())) return;
            generation = sIdleStopGeneration;
        }
        boolean hasTasks = HostScripts.runningNotificationTasks().length() != 0;
        synchronized (LEASE_LOCK) {
            if (sExecutionLeases != 0 || generation != sIdleStopGeneration
                    || (!sExplicitIdleStop && Pref.isForegroundServiceEnabled())) return;
            ForegroundService service = sService;
            if (service == null || !service.mPromoted) return;
            // A newer start can be queued in Android before onStartCommand sees it.
            // stopSelfResult leaves that request alive, unlike Context.stopService.
            if (!hasTasks && service.stopSelfResult(service.mLastStartId)) {
                sService = null;
                sExplicitIdleStop = false;
            } else {
                scheduleIdleStop(sExplicitIdleStop);
            }
        }
    }

    /**
     * Keeps script work in Android's foreground scheduling group while it is running. On MIUI,
     * a script-only process otherwise becomes background-restricted as soon as the launcher or a
     * target game covers the workspace, which can more than double OpenCV DNN latency.
     */
    public static boolean acquireExecutionLease(Context context) {
        ensureNotificationPermission(context);
        synchronized (LEASE_LOCK) {
            if (sExecutionLeases == 0) {
                try {
                    start(context.getApplicationContext());
                } catch (RuntimeException error) {
                    // A background-only timed task can run even when Android rejects promotion.
                    Log.w(TAG, "Cannot acquire script foreground lease", error);
                    return false;
                }
            }
            sExecutionLeases++;
            return true;
        }
    }

    /**
     * task-183：Android 13+ 通知权限被关时 FGS 仍能启动但通知被系统隐藏，
     * 用户只看到系统的「正在其他应用上层显示」告警。运行脚本前主动请求/引导开启通知权限。
     */
    private static void ensureNotificationPermission(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            String permission = "android.permission.POST_NOTIFICATIONS";
            if (app.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (context instanceof android.app.Activity) {
                ((android.app.Activity) context).requestPermissions(new String[]{permission}, 0x2A31);
                return;
            }
            Intent intent = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, app.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(intent);
        } catch (Throwable error) {
            Log.w(TAG, "request notification permission failed", error);
        }
    }

    public static void releaseExecutionLease(Context context) {
        synchronized (LEASE_LOCK) {
            if (sExecutionLeases == 0) return;
            sExecutionLeases--;
            // The main process also sees isolated runs through the notification task registry.
            if (sExecutionLeases == 0 && isServiceProcess(context) && !Pref.isForegroundServiceEnabled()) {
                scheduleIdleStop(false);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // P0（接力文档 §4.12）：startForegroundService() 之后系统只给 **5 秒**。
        // 原来这里直接 startForeground()（内部 buildNotification 做 RemoteViews / PendingIntent /
        // 通知渠道等重活），一旦抛异常就只 stopSelf()、**从未成功 startForeground**，
        // 系统 5 秒后判 ForegroundServiceDidNotStartInTime ⇒ 直接杀进程（crash buffer 那条 FATAL）。
        // 现在：先用**不碰 RemoteViews 的极简通知**占位，保证 5 秒内一定合法；
        // 正式通知失败只影响「通知好不好看」，服务照常跑，**绝不再 stopSelf()**。
        ensureForeground();
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
            mPromoted = true;
            runningNotifications=new RunningScriptNotifications(this);
            runningNotifications.start();
        } catch (Throwable error) {
            // 已经在前台（极简通知），这里失败只是通知不够好看，服务继续跑。
            Log.w(TAG, "rich notification failed (already in foreground, continue)", error);
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground();
        synchronized (LEASE_LOCK) {
            sService = this;
            sStartPending = false;
            mLastStartId = startId;
        }
        if (intent != null && ACTION_REQUEST_IDLE_STOP.equals(intent.getAction())) {
            scheduleIdleStop(true);
            return START_NOT_STICKY;
        }
        if (!Pref.isForegroundServiceEnabled()) scheduleIdleStop(false);
        if(runningNotifications!=null&&runningNotifications.handle(intent))return START_STICKY;
        if (intent != null && ACTION_STOP_ALL_SCRIPTS.equals(intent.getAction())) {
            stopAllScriptsFromNotification();
            // 只处理这一次点击：普通启动（acquireExecutionLease / startForegroundService）仍走
            // super 的默认 START_STICKY 行为，保活语义不变。
            return START_NOT_STICKY;
        }
        return super.onStartCommand(intent, flags, startId);
    }

    private void ensureForeground() {
        if (mPromoted) return;
        try {
            startForeground(NOTIFICATION_ID, minimalNotification());
            mPromoted = true;
        } catch (Throwable error) {
            Log.w(TAG, "minimal startForeground failed", error);
        }
    }

    /**
     * 通知栏「停止」：Phase1 脚本默认在 :script 宿主进程里，必须先停宿主进程任务
     * （:script + Phase0 :native），再用主进程旧引擎 stopAll 兜底（auto 模式/回退路径的脚本）。
     */
    private void stopAllScriptsFromNotification() {
        try {
            // task-165：统一入口（宿主 :script/:native + 主进程引擎 + Node UI 覆盖 Activity + lease）。
            HostScripts.stopAllScripts(this);
        } catch (Throwable error) {
            Log.w(TAG, "停止宿主进程脚本失败", error);
        }
        try {
            AutoJs autojs = AutoJs.getInstance();
            if (autojs != null && autojs.getScriptEngineService() != null) {
                autojs.getScriptEngineService().stopAll();
            }
        } catch (Throwable error) {
            Log.w(TAG, "停止主进程脚本失败", error);
        }
        if (!Pref.isForegroundServiceEnabled()) {
            // 用户点「停止」= 不想再看到前台通知；设置里「常开前台服务」的原有行为保持不变。
            stop(this);
        }
    }

    private void startForeground() {
        startForeground(NOTIFICATION_ID, buildNotification());
    }

    /**
     * 极简通知：只建渠道 + 标题/正文/小图标，**不碰 RemoteViews / PendingIntent / Action**（那些是重活，也是抛异常源）。
     * 用于 onCreate 里 5 秒内先占位保证合法，之后再换成正式通知。
     */
    private Notification minimalNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatchingChannel();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return new Notification.Builder(this, CHANEL_ID)
                    .setContentTitle(getText(R.string.app_name))
                    .setContentText("后台服务已开启")
                    .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
                    .setWhen(System.currentTimeMillis())
                    .build();
        }
        return new NotificationCompat.Builder(this, CHANEL_ID)
                .setContentTitle(getText(R.string.app_name))
                .setContentText("后台服务已开启")
                .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private void runCatchingChannel() {
        try { createNotificationChannel(); } catch (Throwable error) { Log.w(TAG, "channel failed: " + error); }
    }

    Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel();
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, ScriptStatusActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopAllIntent = PendingIntent.getService(this, 1,
                new Intent(this, ForegroundService.class).setAction(ACTION_STOP_ALL_SCRIPTS),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        NotificationCompat.Action stopAllAction = new NotificationCompat.Action.Builder(
                R.drawable.ic_close_white_48dp, getString(R.string.text_stop), stopAllIntent).build();
        // task-165：HyperOS/MIUI 会把通知 Action 藏在展开态（用户反馈看不到「停止脚本」），
        // 因此再给通知加一个自定义 RemoteViews，把「停止脚本」按钮画进通知内容区；
        // Action 仍然保留，AOSP/其它 ROM 走原生按钮。
        RemoteViews contentView = new RemoteViews(getPackageName(), R.layout.notification_running_script);
        contentView.setTextViewText(R.id.notif_title, getText(R.string.app_name));
        contentView.setTextViewText(R.id.notif_text, "后台服务已开启 · 点击查看运行任务");
        contentView.setOnClickPendingIntent(R.id.notif_root, contentIntent);
        contentView.setOnClickPendingIntent(R.id.notif_stop, stopAllIntent);
        return new NotificationCompat.Builder(this, CHANEL_ID)
                .setContentTitle(getText(R.string.app_name))
                .setContentText("后台服务已开启 · 点击查看运行任务")
                .setSmallIcon(R.drawable.ic_ai_js_pro_notification)
                .setWhen(System.currentTimeMillis())
                .setContentIntent(contentIntent)
                .setCustomContentView(contentView)
                .setCustomBigContentView(contentView)
                .setStyle(new NotificationCompat.DecoratedCustomViewStyle())
                .addAction(stopAllAction)
                .setOnlyAlertOnce(true)
                .setChannelId(CHANEL_ID)
                .setVibrate(new long[0])
                .build();
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private void createNotificationChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        assert manager != null;
        CharSequence name = getString(R.string.foreground_notification_channel_name);
        String description = getString(R.string.foreground_notification_channel_name);
        NotificationChannel channel = new NotificationChannel(CHANEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(description);
        channel.enableLights(false);
        manager.createNotificationChannel(channel);
    }

    @Override
    public void onDestroy() {
        synchronized (LEASE_LOCK) {
            if (sService == this) sService = null;
        }
        if(runningNotifications!=null)runningNotifications.close();
        stopForeground(true);
        super.onDestroy();

    }
}
