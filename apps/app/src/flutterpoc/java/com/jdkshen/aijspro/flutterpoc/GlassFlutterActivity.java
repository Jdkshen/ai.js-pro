package com.jdkshen.aijspro.flutterpoc;

import android.content.SharedPreferences;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.util.Log;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.mcp.McpTaskEventSink;
import com.jdkshen.aijspro.timing.TimedTask;
import com.jdkshen.aijspro.timing.TimedTaskManager;
import com.jdkshen.aijspro.tool.AccessibilityCheck;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.execution.ScriptExecutionListener;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.theme.HostUiAppearance;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;

import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.BasicMessageChannel;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.StringCodec;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Main Flutter workspace launched by SplashActivity in Flutter-enabled builds.
 *
 * <p>加载 runtime.json 锁定的引擎（libflutter.so）+ 配套 AOT（libapp.so）+ flutter_assets，
 * 注册 {@code autojs.local.bridge} 这一条 JSON 通道。
 */
public class GlassFlutterActivity extends FlutterActivity {
    private GuestTextureBridge guestTexture;

    GuestTextureBridge guestTexture() {
        if (guestTexture == null) throw new IllegalStateException("预览引擎已断开");
        return guestTexture;
    }


    private static final String TAG = "GlassFlutterPoc";
    /** task-91：返回键协商通道（Dart 侧 task-90 注册同名 handler）。 */
    private static final String BACK_CHANNEL = "com.jdkshen.aijspro/back";
    /** 事件轮询/异步回调都在主线程。 */
    private Handler mBackHandler;
    private MethodChannel mBackChannel;
    private BasicMessageChannel<String> mLocalChannel;
    private FlutterBridgeProtocol mBridgeProtocol;
    private ConsoleLogEvents mLogEvents;
    /** F2（task-48）：原生→Dart 的状态推送（5 个事件，150ms 合并，只在 Flutter 存活时发）。 */
    private FlutterBridgeEvents mBridgeEvents;
    private final McpTaskEventSink.Listener taskListener = (reason, path, state) -> {
        FlutterBridgeEvents events = mBridgeEvents;
        if (events != null) events.taskChanged(reason, path, state);
    };
    private SharedPreferences mPrefs;
    private SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener;
    private ScriptExecutionListener mScriptListener;
    /** task-50：TimedTask 变更流（复用既有 ModelChange Observable，不改 TimedTaskManager）。 */
    private io.reactivex.disposables.Disposable mTimedTaskSubscription;
    private String mLastAccessibilityKey;
    private static java.lang.ref.WeakReference<GlassFlutterActivity> sVisible =
            new java.lang.ref.WeakReference<>(null);

    /** F2：给 PocBridge 等调用点用（Flutter 不存活时是 no-op，不产生开销）。 */
    static void emitDebugConnectionState(String state, String detail) {
        GlassFlutterActivity activity = sVisible.get();
        if (activity == null || activity.mBridgeEvents == null) return;
        activity.mBridgeEvents.debugConnectionState(state, detail);
    }

    public static boolean revealLogsIfVisible() {
        GlassFlutterActivity activity = sVisible.get();
        if (activity == null || activity.isFinishing() || activity.mLocalChannel == null) return false;
        if (activity instanceof UnifiedLogFlutterActivity) return true;
        activity.getSharedPreferences("flutter-glass", MODE_PRIVATE).edit()
                .putString("pending_action", "{\"action\":\"log\"}").apply();
        activity.mLocalChannel.send("{\"event\":\"pendingAction\"}");
        return true;
    }

    // uiMode changes are handled in place. Repaint the area outside Flutter's surface, too.
    private final AppThemeRepository.ThemeListener mWindowThemeListener =
            palette -> updateWindowBackground(palette.isDark);

    @Override protected void onResume() {
        super.onResume();
        AppThemeRepository themes = AppThemeRepository.get(this);
        themes.addListener(mWindowThemeListener);
        updateWindowBackground(themes.isDark());
        sVisible = new java.lang.ref.WeakReference<>(this);
        if (!(this instanceof UnifiedLogFlutterActivity)) {
            com.jdkshen.aijspro.vd.VdFloatingPreview.hostVisible(this);
            com.jdkshen.aijspro.privilege.InternalAdbController.onHostVisible(this);
        }
        com.jdkshen.aijspro.vd.VdFloatingPreview.INSTANCE.setOnCollapsedChanged((displayId, collapsed) -> {
            GlassFlutterActivity current = sVisible.get();
            if (current != null && !current.isFinishing() && current.mLocalChannel != null) {
                current.mLocalChannel.send("{\"event\":\"vdPreviewHidden\",\"displayId\":" + displayId
                        + ",\"collapsed\":" + collapsed + "}");
            }
            return kotlin.Unit.INSTANCE;
        });
        com.jdkshen.aijspro.vd.VdFloatingPreview.INSTANCE.setOnShown(displayId -> {
            GlassFlutterActivity current = sVisible.get();
            if (current != null && !current.isFinishing() && current.mLocalChannel != null) {
                current.mLocalChannel.send("{\"event\":\"vdPreviewHidden\",\"shown\":true,\"displayId\":" + displayId + "}");
            }
            return kotlin.Unit.INSTANCE;
        });
        com.jdkshen.aijspro.vd.VdFloatingPreview.INSTANCE.setOnHidden(displayId -> {
            GlassFlutterActivity current = sVisible.get();
            if (current != null && !current.isFinishing() && current.mLocalChannel != null) {
                current.mLocalChannel.send("{\"event\":\"vdPreviewHidden\",\"displayId\":" + displayId + "}");
            }
            return kotlin.Unit.INSTANCE;
        });
        if (!(this instanceof UnifiedLogFlutterActivity)) McpTaskEventSink.setListener(taskListener);
        if (!isFinishing()) PocFloatingBar.resumePermission(this);
        // F2：进程回到前台 + 无障碍状态（用户可能刚从系统设置回来）——都只在变化时发。
        if (mBridgeEvents != null) mBridgeEvents.processResumed();
        if (!(this instanceof UnifiedLogFlutterActivity)) observeAccessibility();
        scheduleAccessibilityRefresh();
    }

    private android.database.ContentObserver accessibilityObserver;
    private final Runnable accessibilityRecheck = this::emitAccessibilityIfChanged;

    private void scheduleAccessibilityRefresh() {
        mMain.removeCallbacks(accessibilityRecheck);
        emitAccessibilityIfChanged();
        // Secure settings can change before :script binds or the cross-process cache expires.
        mMain.postDelayed(accessibilityRecheck, 350L);
        mMain.postDelayed(accessibilityRecheck, 1200L);
    }

    private void observeAccessibility() {
        if (accessibilityObserver != null) return;
        accessibilityObserver = new android.database.ContentObserver(mMain) {
            @Override public void onChange(boolean selfChange) {
                if (this == accessibilityObserver) scheduleAccessibilityRefresh();
            }
        };
        try {
            getContentResolver().registerContentObserver(android.net.Uri.parse(
                    "content://" + getPackageName() + ".automation.state/connection"), false, accessibilityObserver);
            for (String name : new String[] { android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED }) {
                getContentResolver().registerContentObserver(android.provider.Settings.Secure.getUriFor(name),
                        false, accessibilityObserver);
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Accessibility settings observer unavailable", error);
        }
    }

    private void stopObservingAccessibility() {
        mMain.removeCallbacks(accessibilityRecheck);
        if (accessibilityObserver == null) return;
        try {
            getContentResolver().unregisterContentObserver(accessibilityObserver);
        } catch (RuntimeException error) {
            Log.w(TAG, "Accessibility observer cleanup failed", error);
        }
        accessibilityObserver = null;
    }

    /** F2：无障碍状态变化（判据**复用** AccessibilityCheck，不另写一套）。 */
    private void emitAccessibilityIfChanged() {
        if (mBridgeEvents == null) return;
        try {
            AccessibilityCheck.AccessibilityCheckResult result = AccessibilityCheck.INSTANCE.checkNow();
            boolean connected = result instanceof AccessibilityCheck.AccessibilityCheckResult.Success;
            String reason;
            boolean automationReady = false;
            Boolean settingsContains = null;
            long elapsedMs = 0L;
            if (connected) {
                reason = AccessibilityCheck.REASON_CONNECTED;
            } else {
                AccessibilityCheck.AccessibilityCheckResult.Failure failure =
                        (AccessibilityCheck.AccessibilityCheckResult.Failure) result;
                reason = failure.getReason();
                automationReady = failure.getAutomationConnectionReady();
                settingsContains = failure.getSettingsContainsComponent();
                elapsedMs = failure.getElapsedMs();
            }
            boolean listed = com.jdkshen.aijspro.tool.AccessibilityServiceTool.isAccessibilityServiceEnabled(this);
            if (!listed && connected) {
                connected = false;
                reason = AccessibilityCheck.REASON_NOT_ENABLED;
            }
            settingsContains = listed;
            String key = connected + "|" + reason + "|" + listed + "|"
                    + com.jdkshen.aijspro.automation.AutomationConnectionState.isReady(this);
            if (key.equals(mLastAccessibilityKey)) return;
            mLastAccessibilityKey = key;
            mBridgeEvents.accessibilityState(connected, reason, connected ? "enabled" : "disabled",
                    automationReady, settingsContains, elapsedMs);
        } catch (Throwable error) {
            Log.w(TAG, "accessibility state emit failed", error);
        }
    }

    @Override protected void onStop() {
        com.jdkshen.aijspro.vd.VdFloatingPreview.hostStopped(this);
        super.onStop();
    }

    @Override protected void onPause() {
        stopObservingAccessibility();
        AppThemeRepository.get(this).removeListener(mWindowThemeListener);
        if (sVisible.get() == this) {
            sVisible.clear();
            com.jdkshen.aijspro.privilege.InternalAdbController.onHostHidden();
        }
        super.onPause();
    }
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.atomic.AtomicBoolean sOrphanCleanupChecked =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        // Use the saved app mode before Flutter draws its first frame.
        try {
            getWindow().setBackgroundDrawable(new ColorDrawable(
                    HostUiAppearance.surface(AppThemeRepository.get(this).isDark())));
        } catch (Throwable ignored) {
        }
        super.onCreate(savedInstanceState);
        try {
            updateWindowBackground(AppThemeRepository.get(this).isDark());
        } catch (Throwable ignored) {
        }
        // task-86：启动时清理上次进程/脚本留下的孤儿浮窗（十字坐标线等）。
        if (!(this instanceof UnifiedLogFlutterActivity)) {
            new Thread(() -> FloatyOrphanCleanup.cleanup("activity-create"), "floaty-orphan-start").start();
        }
    }

    // Flutter can leave the system-bar area outside its surface. Match that
    // window area to the active theme as well as updating Dart's overlay style.
    void updateWindowBackground(boolean dark) {
        HostUiAppearance.apply(getWindow(), dark);
    }

    /** task-92：pref 开启过 + overlay 权限在 → 恢复悬浮控制条；从未开启则不弹。 */
    private void restoreFloatingMenuIfEnabled() {
        try {
            if (!Pref.isFloatingMenuShown()) {
                Log.i(TAG, "floating menu restore skipped: user disabled");
                return;
            }
            mMain.postDelayed(() -> {
                try {
                    if (FloatyWindowManger.isCircularMenuShowing()) {
                        Log.i(TAG, "floating menu already showing");
                        return;
                    }
                    if (!android.provider.Settings.canDrawOverlays(this)) {
                        Log.i(TAG, "floating menu restore skipped: overlay permission missing");
                        return;
                    }
                    boolean shown = FloatyWindowManger.showCircularMenu();
                    Log.i(TAG, "floating menu restore attempted shown=" + shown);
                } catch (Throwable error) {
                    Log.w(TAG, "floating menu restore failed", error);
                }
            }, 1200L);
        } catch (Throwable error) {
            Log.w(TAG, "floating menu restore setup failed", error);
        }
    }


    /** 旧 fallback：popRoute 让 Flutter 先处理，300ms 后仍未 finishing 就 finish。 */
    private void fallbackBack() {
        try {
            FlutterEngine engine = getFlutterEngine();
            if (engine != null) {
                engine.getNavigationChannel().popRoute();
            }
        } catch (Throwable error) {
            Log.w(TAG, "popRoute failed", error);
        }
        mMain.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) {
                finish();
            }
        }, 300L);
    }


    @Override
    public void configureFlutterEngine(FlutterEngine flutterEngine) {
        super.configureFlutterEngine(flutterEngine);
        if (guestTexture != null) guestTexture.close();
        guestTexture = new GuestTextureBridge(getApplicationContext(), flutterEngine.getRenderer());
        BasicMessageChannel<String> channel = new BasicMessageChannel<>(
                flutterEngine.getDartExecutor().getBinaryMessenger(),
                PocBridge.CHANNEL, StringCodec.INSTANCE);
        detachLocalChannel();
        mLocalChannel = channel;
        FlutterBridgeProtocol protocol = new FlutterBridgeProtocol();
        mBridgeProtocol = protocol;
        mLogEvents = new ConsoleLogEvents(flutterEngine.getDartExecutor().getBinaryMessenger());
        // F2（task-48）：状态推送分发器。存活守卫 = 通道存在 + 未 finishing/destroyed（没有 Flutter 界面就零开销）。
        mBridgeEvents = new FlutterBridgeEvents(new FlutterBridgeEvents.Sender() {
            @Override public boolean alive() {
                return mLocalChannel != null && !isFinishing() && !isDestroyed();
            }
            @Override public void send(String json) {
                try {
                    if (mLocalChannel != null) mLocalChannel.send(json);
                } catch (Throwable error) {
                    Log.w(TAG, "bridge event send failed", error);
                }
            }
            @Override public void log(String line) { Log.i(TAG, line); }
            @Override public long now() { return SystemClock.uptimeMillis(); }
            @Override public void postDelayed(Runnable runnable, long delayMs) { mMain.postDelayed(runnable, delayMs); }
            @Override public void removeCallbacks(Runnable runnable) { mMain.removeCallbacks(runnable); }
        });
        registerPrefsEvents();
        registerScriptEvents();
        registerTimedTaskEvents();
        channel.setMessageHandler((message, reply) -> {
            FlutterBridgeReply guard = new FlutterBridgeReply();
            protocol.handle(message, json -> {
                Runnable deliver = () -> {
                    if (!guard.deliver(() -> mLocalChannel == channel && !isFinishing() && !isDestroyed(),
                            reply::reply, json)) {
                        Log.d(TAG, "Dropped late or duplicate bridge reply");
                    }
                };
                if (Looper.myLooper() == Looper.getMainLooper()) deliver.run();
                else mMain.post(deliver);
            }, (request, response) -> PocBridge.handle(this, request, response));
        });
        Log.i(TAG, "glass bridge registered on " + PocBridge.CHANNEL);
        mBackHandler = new Handler(Looper.getMainLooper());
        mBackChannel = new MethodChannel(flutterEngine.getDartExecutor().getBinaryMessenger(), BACK_CHANNEL);
        mBackChannel.setMethodCallHandler((call, result) -> {
            if ("finish".equals(call.method)) {
                mBackHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        finish();
                    }
                });
                result.success(true);
            } else {
                result.notImplemented();
            }
        });
        Log.i(TAG, "back channel registered on " + BACK_CHANNEL);
    }

    /** F2：偏好变化 → prefsChanged（**只给 key**，值可能含密钥/路径，绝不出通道）。 */
    private void registerPrefsEvents() {
        try {
            mPrefs = PreferenceManager.getDefaultSharedPreferences(this);
            mPrefsListener = (prefs, key) -> {
                if (mBridgeEvents != null && key != null) mBridgeEvents.prefsChanged(key);
            };
            mPrefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
        } catch (Throwable error) {
            Log.w(TAG, "prefs event registration failed", error);
        }
    }

    /** F2：脚本/任务启停 → taskChanged（全局执行监听；引擎没起来时静默降级）。 */
    private void registerScriptEvents() {
        try {
            mScriptListener = new ScriptExecutionListener() {
                @Override public void onStart(ScriptExecution execution) {
                    taskChanged("script_started", execution, "running");
                }
                @Override public void onSuccess(ScriptExecution execution, Object result) {
                    taskChanged("script_finished", execution, "finished");
                }
                @Override public void onException(ScriptExecution execution, Throwable error) {
                    taskChanged("script_failed", execution, "failed");
                }
            };
            AutoJs.getInstance().getScriptEngineService()
                    .registerGlobalScriptExecutionListener(mScriptListener);
        } catch (Throwable error) {
            Log.w(TAG, "script execution listener registration failed", error);
        }
    }

    /**
     * task-50（②）：TimedTask 增删改 → task_added/task_updated/task_removed。
     * 复用既有的 ModelChange 流（TimedTaskManager.getTimeTaskChanges），不改 TimedTaskManager；
     * 拿不到 path 就传 null（codec 会**省略字段**）。
     */
    private void registerTimedTaskEvents() {
        try {
            mTimedTaskSubscription = TimedTaskManager.getInstance().getTimeTaskChanges()
                    .subscribe(change -> {
                        if (mBridgeEvents == null || change == null) return;
                        String reason = FlutterBridgeEventCodec.timedTaskReason(change.getAction());
                        if (reason.isEmpty()) return;
                        String path = null;
                        Object data = change.getData();
                        if (data instanceof TimedTask) path = ((TimedTask) data).getScriptPath();
                        mBridgeEvents.taskChanged(reason, path, FlutterBridgeEventCodec.timedTaskState(reason));
                    }, error -> Log.w(TAG, "timed task events failed", error));
        } catch (Throwable error) {
            Log.w(TAG, "timed task event registration failed", error);
        }
    }

    private void taskChanged(String reason, ScriptExecution execution, String state) {
        if (mBridgeEvents == null) return;
        String path = null;
        try {
            if (execution != null && execution.getSource() != null) {
                path = String.valueOf(execution.getSource());
            }
        } catch (Throwable ignored) {
        }
        mBridgeEvents.taskChanged(reason, path, state);
    }

    @Override
    public void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (mLocalChannel != null) mLocalChannel.send("{\"event\":\"pendingAction\"}");
    }

    @Override
    public void cleanUpFlutterEngine(FlutterEngine flutterEngine) {
        detachLocalChannel();
        super.cleanUpFlutterEngine(flutterEngine);
    }

    private void detachLocalChannel() {
        if (mBridgeProtocol != null) mBridgeProtocol.close();
        mBridgeProtocol = null;
        BasicMessageChannel<String> channel = mLocalChannel;
        mLocalChannel = null;
        if (channel != null) channel.setMessageHandler(null);
    }

    @Override
    protected void onDestroy() {
        com.jdkshen.aijspro.vd.own.OwnDisplayControl.detach(this);
        detachLocalChannel();
        PocFloatingBar.forgetPermission(this);
        if (mLogEvents != null) mLogEvents.dispose();
        if (mBridgeEvents != null) mBridgeEvents.dispose();
        if (mPrefs != null && mPrefsListener != null) {
            try {
                mPrefs.unregisterOnSharedPreferenceChangeListener(mPrefsListener);
            } catch (Throwable ignored) {
            }
        }
        if (mScriptListener != null) {
            try {
                AutoJs.getInstance().getScriptEngineService()
                        .unregisterGlobalScriptExecutionListener(mScriptListener);
            } catch (Throwable ignored) {
            }
        }
        // task-50：撤掉 MCP/TimedTask 两条来源，避免界面销毁后还往旧引用发事件。
        try {
            McpTaskEventSink.clearListener(taskListener);
        } catch (Throwable ignored) {
        }
        if (mTimedTaskSubscription != null) {
            try {
                mTimedTaskSubscription.dispose();
            } catch (Throwable ignored) {
            }
            mTimedTaskSubscription = null;
        }
        mBridgeEvents = null;
        if (guestTexture != null) {
            guestTexture.close();
            guestTexture = null;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PocDrawerPermissions.REQUEST_CODE) {
            PocDrawerPermissions.rememberResult(this, permissions, grantResults);
            // Some vendor dialogs do not pause the Activity. Refresh from the system either way.
            if (mBridgeEvents != null) mBridgeEvents.processResumed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        if (PocIntegration.onActivityResult(this, requestCode, resultCode, data)) {
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }
}
