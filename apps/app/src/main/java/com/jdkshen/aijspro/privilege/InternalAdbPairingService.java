package com.jdkshen.aijspro.privilege;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import com.jdkshen.aijspro.R;
import com.stardust.autojs.components.ComponentRegistry;
import org.json.JSONObject;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** User-started notification input. This service never opens an Activity or clicks a dialog. */
public final class InternalAdbPairingService extends Service {
    public static final String CHANNEL_ID = "internal_adb_pairing_assistant";
    private static final int NOTIFICATION_ID = 1628, RESULT_NOTIFICATION_ID = 1629;
    private static final String START = "aijs.privilege.pairing.START", REPLY = "aijs.privilege.pairing.REPLY", STOP = "aijs.privilege.pairing.STOP";
    private static final String INPUT = "aijs.privilege.pairing.input";
    private static final Object LOCK = new Object();
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "internal-adb-pairing-assistant"); thread.setDaemon(true); return thread;
    });
    private static volatile Snapshot snapshot = new Snapshot(false, "idle", "尚未开始通知栏配对", "", 0, 0, false, false);
    private static Session current;
    private static volatile InternalAdbPairingService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean discoverySubscribed;
    private Session session;
    private PendingIntent inputPending, stopPending;
    private Notification.Action inputAction;
    private int inputPort = -1;
    private volatile boolean foreground, replyNotificationPosted;
    private boolean cleaned;

    /** Admission is active before Android schedules onCreate, so callers can open settings. */
    public static JSONObject startAssistant(Context context) throws Exception {
        if (context == null) throw new IllegalArgumentException("缺少应用Context");
        Context app = context.getApplicationContext();
        if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("通知栏无线配对需要 Android 11 及以上");
        ensureChannel(app);
        JSONObject notification = status(app);
        if (!notification.optBoolean("notificationsAllowed")) throw new IllegalStateException("请先开启 AI.js Pro 通知权限");
        if (!notification.optBoolean("channelAllowed")) throw new IllegalStateException("请先开启“无线调试配对”通知渠道");
        if (ComponentRegistry.activeOrNull(app, InternalAdbController.COMPONENT_ID) == null)
            throw new IllegalStateException("请先安装内置 ADB 组件");
        Session old;
        synchronized (LOCK) { old = current; }
        // A cancelled operation may outlive the service; only inspect it on an explicit
        // new start. status() never calls Controller and cannot recurse through state().
        if (old != null && old.inFlight && old.monitorEnded) {
            JSONObject state = InternalAdbController.state(app);
            if (!state.optBoolean("busy")) synchronized (LOCK) { if (current == old) old.inFlight = false; }
        }
        Session admitted;
        synchronized (LOCK) {
            if (snapshot.active && current != null && current.live()) return status(app);
            if (current != null && current.inFlight) throw new IllegalStateException("上次提交的操作仍在收尾，请稍后重试");
            if (instance != null || current != null && !current.serviceEntered)
                throw new IllegalStateException("配对助手正在停止，请稍后重试");
            admitted = new Session(app); current = admitted;
            snapshot = new Snapshot(true, "starting", "正在准备通知栏配对，请打开系统的配对码窗口并留在设置页", "", 0, admitted.started, false, false);
        }
        manager(app).cancel(RESULT_NOTIFICATION_ID);
        try {
            app.startForegroundService(new Intent(app, InternalAdbPairingService.class).setAction(START).putExtra("session", admitted.id));
        } catch (RuntimeException failure) {
            admitted.serviceEntered = true;
            admitted.cancel();
            publish(admitted, false, "error", "无法启动配对助手，请保持应用在前台并检查通知设置", "无法启动通知栏配对助手");
            throw new IllegalStateException("无法启动通知栏配对助手，请保持应用在前台并检查通知设置");
        }
        return status(app);
    }

    public static JSONObject stopAssistant(Context context) {
        Session cancelled;
        synchronized (LOCK) { cancelled = current; if (cancelled != null) cancelled.cancel(); }
        if (cancelled != null) publish(cancelled, false, "cancelled", cancelled.inFlight
                ? "已取消后续操作；已提交的操作仍在后台收尾，不会继续自动启动" : "已取消通知栏配对", "");
        InternalAdbPairingService service = instance;
        if (service != null) service.handler.post(() -> service.cleanupAndStop(false));
        // Do not stopService before a pending startForegroundService reaches onCreate.
        // onCreate foregrounds first and then rejects the cancelled admission itself.
        try { manager(context).cancel(RESULT_NOTIFICATION_ID); manager(context).cancel(NOTIFICATION_ID); } catch (RuntimeException ignored) { }
        return status(context);
    }

    /** Immediate cached session read plus notification switches; no Controller or file IO. */
    public static JSONObject status(Context context) {
        Snapshot value = snapshot;
        JSONObject out = new JSONObject();
        boolean notifications = false, channel = false;
        try {
            if (context != null && Build.VERSION.SDK_INT >= 30) {
                NotificationManager manager = manager(context);
                notifications = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33
                        || context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED);
                NotificationChannel existing = manager.getNotificationChannel(CHANNEL_ID);
                channel = existing == null || existing.getImportance() != NotificationManager.IMPORTANCE_NONE;
            }
        } catch (Exception ignored) { /* Notification setting failures are reported as unavailable. */ }
        try {
            InternalAdbPairingService service = instance;
            boolean active = value.active && (value.started == 0 || SystemClock.elapsedRealtime() < value.started + InternalAdbPairingPolicy.SESSION_MILLIS);
            boolean ready = active && notifications && channel && service != null && service.foreground
                    && service.replyNotificationPosted && service.session != null && service.session.started == value.started
                    && service.session.live() && !service.session.inFlight && "waiting_input".equals(value.phase)
                    && hasActiveReplyNotification(context, service.inputPending);
            out.put("supported", Build.VERSION.SDK_INT >= 30).put("notificationsAllowed", notifications)
                    .put("channelAllowed", channel).put("channelId", CHANNEL_ID)
                    .put("notificationReady", ready).put("active", active)
                    .put("phase", value.phase).put("message", value.message)
                    .put("error", value.error).put("connectPort", value.connectPort)
                    .put("operationInFlight", value.inFlight).put("cancelled", value.cancelled)
                    .put("deadlineElapsed", value.started == 0 ? 0 : value.started + InternalAdbPairingPolicy.SESSION_MILLIS);
            JSONObject discovered = InternalAdbController.discoveryState(context);
            for (String key : new String[]{"deviceIp", "localAddresses", "discovery", "services", "executionHost"}) out.put(key, discovered.get(key));
            out.put("pairPort", service != null && service.session != null && service.session.started == value.started ? service.session.pairPort : 0);
        } catch (Exception ignored) { /* Metadata failures never reveal RemoteInput or transport data. */ }
        return out;
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        synchronized (LOCK) { session = current; if (session != null) session.serviceEntered = true; }
        try {
            ensureChannel(this);
            // Even a stale getForegroundService PendingIntent must foreground before
            // validation, otherwise Android can kill the host for the FGS deadline.
            boolean acceptingInput = session != null && session.live() && !session.inFlight && !session.pairSucceeded;
            if (acceptingInput) {
                try {
                    JSONObject discovered = InternalAdbController.discoveryState(this);
                    session.pairPort = discovered.optInt("pairPort"); session.connectPort = discovered.optInt("connectPort");
                } catch (Exception ignored) { }
            }
            if (acceptingInput) publish(session, true, "waiting_input", "留在系统配对码窗口，从这条通知输入六位码；未发现端口时输入“端口 六位码”", "");
            // ActivityManager can publish this notification asynchronously after a
            // later notify() update. The first foreground payload must already carry
            // the same usable reply action, including in a fast R8 release startup.
            Notification foregroundNotification = notification(acceptingInput);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, foregroundNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIFICATION_ID, foregroundNotification);
            }
            foreground = true;
            replyNotificationPosted = acceptingInput && inputAction != null;
        } catch (RuntimeException failure) {
            if (session != null) { session.cancel(); publish(session, false, "error", "配对助手无法显示通知，请检查系统通知与前台服务设置", "无法显示配对通知"); }
            cleanupAndStop(false);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foreground || intent == null || session == null) { cleanupAndStop(false); return START_NOT_STICKY; }
        String action = intent.getAction();
        if (START.equals(action)) {
            if (!session.id.equals(intent.getStringExtra("session")) || !session.live()) { cleanupAndStop(false); return START_NOT_STICKY; }
            if (!discoverySubscribed) {
                publish(session, true, "waiting_input", "留在系统配对码窗口，从这条通知输入六位码；未发现端口时输入“端口 六位码”", "");
                updateNotification(); startDiscovery();
                handler.postDelayed(() -> expire(session), Math.max(1, session.deadline() - SystemClock.elapsedRealtime()));
            }
        } else if (STOP.equals(action)) {
            if (validIntentSession(intent)) stopAssistant(this);
            else if (!session.live()) cleanupAndStop(false);
        } else if (REPLY.equals(action)) {
            receiveInput(intent);
        } else if (!session.live()) cleanupAndStop(false);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (session != null && !session.cancelled && !session.finished) {
            boolean expired = session.gate.expired(SystemClock.elapsedRealtime());
            session.cancel(); publish(session, false, expired ? "timed_out" : "cancelled",
                    session.inFlight ? "助手已停止；已提交操作仍在后台收尾，不会继续自动启动"
                            : expired ? "通知栏配对会话已超时，请重新开始" : "通知栏配对助手已停止", "");
        }
        cleanup();
        if (instance == this) instance = null;
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }

    private void receiveInput(Intent intent) {
        Uri data = intent.getData();
        long revision = data == null ? -1 : parseRevision(data.getQueryParameter("revision"));
        if (!validIntentSession(intent) || !session.live() || session.inFlight
                || !session.gate.consume(session.id, revision, SystemClock.elapsedRealtime())) {
            intent.setClipData(null);
            if (!session.live()) cleanupAndStop(false);
            return;
        }
        Bundle results = null;
        InternalAdbPairingPolicy.Input supplied;
        try {
            results = RemoteInput.getResultsFromIntent(intent);
            CharSequence raw = results == null ? null : results.getCharSequence(INPUT);
            supplied = InternalAdbPairingPolicy.parse(raw, session.pairPort);
            if (supplied.port == session.connectPort) throw new IllegalArgumentException("CONNECT_PORT_IS_NOT_PAIR_PORT");
        } catch (RuntimeException invalid) {
            String message = "PAIR_PORT_REQUIRED".equals(invalid.getMessage())
                    ? "尚未发现配对端口，请输入配对弹窗中的“端口 六位码”"
                    : "CONNECT_PORT_IS_NOT_PAIR_PORT".equals(invalid.getMessage())
                    ? "请输入配对码弹窗中的配对端口，不能使用无线调试主页的连接端口"
                    : "请输入六位配对码，或“端口 六位码”；不要关闭系统配对码窗口";
            discardInputAction(); publish(session, true, "waiting_input", message, "输入格式或配对端口不正确"); updateNotification();
            return;
        } finally {
            if (results != null) results.clear();
            intent.setClipData(null);
        }
        discardInputAction();
        Session owner = session;
        WORKER.execute(() -> dispatch(owner, "pair", supplied.port, supplied.code));
    }

    private static void dispatch(Session owner, String action, int port, String code) {
        try {
            JSONObject request = new JSONObject().put("action", action).put("host", "127.0.0.1").put("port", port);
            if ("pair".equals(action)) request.put("code", code);
            final JSONObject response;
            synchronized (LOCK) {
                if (current != owner || !owner.live() || owner.inFlight) return;
                owner.inFlight = true;
                publish(owner, true, "pair".equals(action) ? "pairing" : "activating", "pair".equals(action)
                        ? "正在配对，请保持系统配对码窗口打开" : "配对成功，正在通过已发现的连接端口启动内置 ADB", "");
                refresh(owner);
                // Only admission is synchronous. Linearize it with cancel so a
                // cancelled queued Runnable cannot submit a later auto-activation.
                // Controller.state -> status reads the volatile snapshot, not LOCK.
                response = InternalAdbController.call(owner.app, request, true);
            }
            request.remove("code");
            String id = response.optString("acceptedOperationId", response.optString("operationId", ""));
            poll(owner, action, id, SystemClock.elapsedRealtime() + 35_000);
        } catch (Throwable ignored) {
            owner.inFlight = false;
            if ("pair".equals(action) && retryPair(owner, "未能提交配对，请确认没有其他操作正在进行，然后从通知重新输入")) return;
            complete(owner, false, "error", "pair".equals(action) ? "未能提交配对，请检查是否有其他操作正在进行后重试" : "配对成功，但启动未能提交；请回应用检查连接端口", "操作未能提交");
        }
    }

    private static void poll(Session owner, String action, String operationId, long operationDeadline) {
        try {
            JSONObject state = InternalAdbController.state(owner.app);
            InternalAdbPairingPolicy.Operation result = InternalAdbPairingPolicy.operation(operationId, state.optString("operationId", ""),
                    state.optBoolean("busy"), state.optString("operationError"), state.optString("operationOutcome"),
                    "pair".equals(action) ? state.optBoolean("paired") : state.optBoolean("available") && state.optInt("backendUid", -1) == 2000);
            if (result == InternalAdbPairingPolicy.Operation.WAITING) {
                if (SystemClock.elapsedRealtime() >= operationDeadline) {
                    owner.monitorEnded = true; owner.cancel();
                    complete(owner, false, "cleanup_pending", "已提交操作仍在后台收尾，结果尚未确认；请稍后在应用中查看", "操作结果未确认");
                } else WORKER.schedule(() -> poll(owner, action, operationId, operationDeadline), 250, TimeUnit.MILLISECONDS);
                return;
            }
            owner.inFlight = false;
            if (!owner.live()) {
                publish(owner, false, owner.gate.expired(SystemClock.elapsedRealtime()) ? "timed_out" : "cancelled",
                        "activate".equals(action) && result == InternalAdbPairingPolicy.Operation.SUCCESS
                                ? "已取消后续操作；此前已提交的启动已完成，请在应用中查看服务状态"
                                : "已取消后续操作，已提交的操作已结束；不会继续自动启动", "");
                return;
            }
            if (result != InternalAdbPairingPolicy.Operation.SUCCESS) {
                if (result == InternalAdbPairingPolicy.Operation.FAILURE && "pair".equals(action)
                        && retryPair(owner, "配对失败，请保持系统配对码窗口打开，从通知重新输入；端口变化时输入“端口 六位码”")) return;
                complete(owner, false, "error", result == InternalAdbPairingPolicy.Operation.REPLACED
                        ? "操作已被其他任务接管，助手不会继续启动；请回应用检查"
                        : "pair".equals(action) ? "配对失败，请重新打开系统配对码窗口后重试" : "配对成功但启动失败，请回应用核对无线调试连接端口", "本轮操作未成功");
                return;
            }
            if ("activate".equals(action)) {
                boolean available = state.optBoolean("available") && state.optInt("backendUid", -1) == 2000;
                complete(owner, available, available ? "complete" : "error", available
                        ? "配对并启动成功，内置 ADB 已通过 UID 2000 验证"
                        : "启动未通过 UID 2000 验证，请回应用查看", available ? "" : "服务身份未确认");
            } else {
                owner.pairSucceeded = true;
                publish(owner, true, "waiting_connect", "配对成功，正在查找无线调试连接端口", "");
                InternalAdbPairingService service = instance;
                if (service != null && service.session == owner) service.handler.post(() -> {
                    service.updateNotification(); service.maybeActivate();
                    service.handler.postDelayed(() -> {
                        if (owner.live() && !owner.inFlight && !owner.activationSent)
                            complete(owner, true, "paired", "配对成功，但未发现连接端口；请回应用输入无线调试主页的连接端口", "");
                    }, 5000);
                });
            }
        } catch (Throwable ignored) {
            owner.cancel(); owner.monitorEnded = true;
            complete(owner, false, "cleanup_pending", "无法确认已提交操作的结果，助手不会继续自动启动；请回应用查看", "操作状态不可用");
        }
    }

    private static boolean retryPair(Session owner, String message) {
        InternalAdbPairingService service = instance;
        if (!owner.live() || service == null || service.session != owner) return false;
        publish(owner, true, "waiting_input", message, "本次配对未成功，请重新输入");
        service.handler.post(() -> {
            if (owner.live() && !owner.inFlight) { service.discardInputAction(); service.updateNotification(); }
        });
        return true;
    }

    private void maybeActivate() {
        if (session != null && session.live() && session.pairSucceeded && !session.inFlight && !session.activationSent
                && InternalAdbPairingPolicy.validPort(session.connectPort)) {
            session.activationSent = true;
            Session owner = session; int port = owner.connectPort;
            WORKER.execute(() -> dispatch(owner, "activate", port, null));
        }
    }

    private static void expire(Session owner) {
        if (owner.cancelled || owner.finished) return;
        owner.cancel();
        publish(owner, false, "timed_out", owner.inFlight ? "配对助手已超时；已提交操作仍在收尾，不会继续自动启动"
                : "配对助手已超时，请重新开始并保持系统配对码窗口打开", "会话已超时");
        InternalAdbPairingService service = instance;
        if (service != null && service.session == owner) service.cleanupAndStop(false);
    }

    private static void complete(Session owner, boolean success, String phase, String message, String error) {
        boolean cancelled = owner.cancelled;
        owner.finished = true; owner.gate.cancel();
        if (cancelled && !"cleanup_pending".equals(phase)) { phase = "cancelled"; message = "已取消后续操作；已提交的操作已结束，不会继续自动启动"; }
        publish(owner, false, phase, message, error);
        InternalAdbPairingService service = instance;
        if (service != null && service.session == owner) {
            String finalMessage = message;
            service.handler.post(() -> {
                if (!owner.cancelled) service.resultNotification(success, finalMessage);
                service.cleanupAndStop(true);
            });
        }
    }

    private static void refresh(Session owner) {
        InternalAdbPairingService service = instance;
        if (service != null && service.session == owner) service.handler.post(service::updateNotification);
    }

    private static void publish(Session owner, boolean active, String phase, String message, String error) {
        synchronized (LOCK) {
            if (current != owner) return;
            if (active && owner.cancelled) {
                active = false; phase = "cancelled";
                message = "已取消后续操作；已提交的操作仍在后台收尾，不会继续自动启动";
            }
            snapshot = new Snapshot(active && owner.live(), phase, message, error, owner.connectPort, owner.started, owner.inFlight, owner.cancelled);
        }
    }

    private static final class Session {
        final String id = UUID.randomUUID().toString();
        final long started = SystemClock.elapsedRealtime();
        final InternalAdbPairingPolicy.ReplyGate gate = new InternalAdbPairingPolicy.ReplyGate(id, started);
        final Context app;
        volatile boolean cancelled, finished, inFlight, monitorEnded, pairSucceeded, activationSent, serviceEntered;
        volatile int pairPort, connectPort;
        Session(Context app) { this.app = app; }
        long deadline() { return started + InternalAdbPairingPolicy.SESSION_MILLIS; }
        boolean live() { return !cancelled && !finished && !gate.expired(SystemClock.elapsedRealtime()); }
        void cancel() { cancelled = true; gate.cancel(); }
    }

    private static final class Snapshot {
        final boolean active, inFlight, cancelled;
        final String phase, message, error;
        final int connectPort;
        final long started;
        Snapshot(boolean active, String phase, String message, String error, int port, long started, boolean inFlight, boolean cancelled) {
            this.active = active; this.phase = phase; this.message = message; this.error = error; connectPort = port;
            this.started = started; this.inFlight = inFlight; this.cancelled = cancelled;
        }
    }

    private static NotificationManager manager(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) throw new IllegalStateException("系统通知服务不可用");
        return manager;
    }

    private static void ensureChannel(Context context) {
        NotificationManager manager = manager(context);
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "无线调试配对", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("留在系统配对码窗口，通过通知栏手动输入配对码并启动内置 ADB");
            channel.setSound(null, null); channel.enableVibration(false); channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            manager.createNotificationChannel(channel);
        }
    }

    /** Own active notifications only; status never posts or repairs a notification. */
    private static boolean hasActiveReplyNotification(Context context, PendingIntent expected) {
        if (context == null || expected == null) return false;
        try {
            for (StatusBarNotification posted : manager(context).getActiveNotifications()) {
                if (posted.getId() != NOTIFICATION_ID || posted.getTag() != null
                        || !context.getPackageName().equals(posted.getPackageName())) continue;
                Notification actual = posted.getNotification();
                if (actual == null || actual.actions == null) continue;
                for (Notification.Action action : actual.actions) {
                    if (action == null || !expected.equals(action.actionIntent)) continue;
                    RemoteInput[] inputs = action.getRemoteInputs();
                    if (inputs != null) for (RemoteInput input : inputs)
                        if (input != null && INPUT.equals(input.getResultKey())) return true;
                }
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    private Notification notification(boolean allowInput) {
        Snapshot state = snapshot;
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ai_js_pro_notification).setContentTitle("无线调试配对助手")
                .setContentText(state.message).setStyle(new Notification.BigTextStyle().bigText(state.message))
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PRIVATE);
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (session != null && session.live()) {
            if (stopPending == null) stopPending = PendingIntent.getForegroundService(this, NOTIFICATION_ID + 1,
                    intent(STOP, 0), PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "取消配对", stopPending).build());
            builder.setDeleteIntent(stopPending);
            if (allowInput && !session.inFlight && !session.pairSucceeded) {
                Notification.Action action = inputAction();
                if (action != null) builder.addAction(action);
            }
        }
        return builder.build();
    }

    private Notification.Action inputAction() {
        if (inputAction != null && inputPort == session.pairPort) return inputAction;
        discardInputAction();
        long revision = session.gate.issue(SystemClock.elapsedRealtime());
        if (revision < 0) return null;
        int flags = PendingIntent.FLAG_ONE_SHOT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        inputPending = PendingIntent.getForegroundService(this, NOTIFICATION_ID + 2, intent(REPLY, revision), flags);
        inputPort = session.pairPort;
        String label = InternalAdbPairingPolicy.validPort(inputPort) ? "六位配对码，或 端口 六位码" : "配对端口 六位配对码";
        RemoteInput input = new RemoteInput.Builder(INPUT).setLabel(label).setAllowFreeFormInput(true).build();
        Notification.Action.Builder action = new Notification.Action.Builder(android.R.drawable.ic_menu_edit,
                InternalAdbPairingPolicy.validPort(inputPort) ? "输入配对码" : "输入端口和配对码", inputPending)
                .addRemoteInput(input).setAllowGeneratedReplies(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            action.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY);
        }
        if (Build.VERSION.SDK_INT >= 31) action.setAuthenticationRequired(true);
        inputAction = action.build();
        return inputAction;
    }

    private Intent intent(String action, long revision) {
        Uri data = new Uri.Builder().scheme("aijspro").authority("internal-adb-pairing")
                .appendPath(session.id).appendQueryParameter("revision", String.valueOf(revision)).build();
        return new Intent(this, InternalAdbPairingService.class).setAction(action).setData(data);
    }

    private boolean validIntentSession(Intent intent) {
        Uri data = intent.getData();
        return data != null && "aijspro".equals(data.getScheme()) && "internal-adb-pairing".equals(data.getAuthority())
                && data.getPathSegments().size() == 1 && session.id.equals(data.getLastPathSegment());
    }
    private static long parseRevision(String value) {
        try { return Long.parseLong(value); } catch (NumberFormatException ignored) { return -1; }
    }
    private void discardInputAction() {
        replyNotificationPosted = false;
        if (inputPending != null) inputPending.cancel();
        inputPending = null; inputAction = null; inputPort = -1;
    }
    private void updateNotification() {
        if (!foreground || cleaned || session == null || !session.live()) return;
        try {
            manager(this).notify(NOTIFICATION_ID, notification(true));
            replyNotificationPosted = inputAction != null && !session.inFlight && !session.pairSucceeded;
        }
        catch (RuntimeException ignored) {
            session.cancel(); publish(session, false, "error", "通知已被系统关闭，助手不会继续自动启动", "配对通知不可用"); cleanupAndStop(false);
        }
    }
    private void resultNotification(boolean success, String message) {
        try {
            manager(this).notify(RESULT_NOTIFICATION_ID, new Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_ai_js_pro_notification).setContentTitle(success ? "无线调试操作已完成" : "无线调试操作未完成")
                    .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                    .setAutoCancel(true).setTimeoutAfter(20_000).setVisibility(Notification.VISIBILITY_PRIVATE).build());
        } catch (RuntimeException ignored) { }
    }

    private void cleanupAndStop(boolean keepResult) {
        cleanup();
        if (!keepResult) try { manager(this).cancel(RESULT_NOTIFICATION_ID); } catch (RuntimeException ignored) { }
        stopSelf();
    }
    private void cleanup() {
        if (cleaned) return;
        cleaned = true;
        handler.removeCallbacksAndMessages(null);
        if (session != null) InternalAdbController.unsubscribeDiscovery(session);
        discoverySubscribed = false;
        discardInputAction();
        if (stopPending != null) stopPending.cancel();
        stopPending = null;
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        try { manager(this).cancel(NOTIFICATION_ID); } catch (RuntimeException ignored) { }
        // Shared discovery is owned by Controller; stopping the helper does not
        // clear a still-active page scan or let old callbacks restart this session.
    }

    private void startDiscovery() {
        if (discoverySubscribed || session == null || !session.live()) return;
        discoverySubscribed = true;
        Session owner = session;
        InternalAdbController.subscribeDiscovery(this, owner, Math.max(1, owner.deadline() - SystemClock.elapsedRealtime()),
                () -> handler.post(() -> refreshPorts(owner)));
        refreshPorts(owner);
    }

    private void refreshPorts(Session owner) {
        if (cleaned || session != owner || !owner.live()) return;
        try {
            JSONObject discovered = InternalAdbController.discoveryState(this);
            int oldPair = owner.pairPort;
            owner.pairPort = discovered.optInt("pairPort", 0);
            owner.connectPort = discovered.optInt("connectPort", 0);
            Snapshot value = snapshot;
            publish(owner, value.active, value.phase, value.message, value.error);
            if (!owner.inFlight && !owner.pairSucceeded && oldPair != owner.pairPort) {
                discardInputAction();
                publish(owner, true, "waiting_input", owner.pairPort > 0
                        ? "已找到本机配对端口，请留在配对码窗口并从通知输入六位码"
                        : "未找到唯一配对端口，请从通知输入配对弹窗中的“端口 六位码”", "");
                updateNotification();
            }
            maybeActivate();
        } catch (Exception ignored) { /* Discovery metadata never contains a code. Manual input remains available. */ }
    }
}
