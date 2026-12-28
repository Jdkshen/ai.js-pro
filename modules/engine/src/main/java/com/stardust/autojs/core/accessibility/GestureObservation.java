package com.stardust.autojs.core.accessibility;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;

import com.stardust.view.accessibility.AccessibilityService;

import com.stardust.util.MapBuilder;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One exclusive, revocable lease. Never write a global accessibility setting. */
public final class GestureObservation implements AutoCloseable {
    private static final Map<Integer, String> GESTURES = new MapBuilder<Integer, String>()
            .put(AccessibilityService.GESTURE_SWIPE_UP, "up")
            .put(AccessibilityService.GESTURE_SWIPE_DOWN, "down")
            .put(AccessibilityService.GESTURE_SWIPE_LEFT, "left")
            .put(AccessibilityService.GESTURE_SWIPE_RIGHT, "right")
            .put(AccessibilityService.GESTURE_SWIPE_LEFT_AND_RIGHT, "left_right")
            .put(AccessibilityService.GESTURE_SWIPE_RIGHT_AND_LEFT, "right_left")
            .put(AccessibilityService.GESTURE_SWIPE_UP_AND_DOWN, "up_down")
            .put(AccessibilityService.GESTURE_SWIPE_DOWN_AND_UP, "down_up")
            .put(AccessibilityService.GESTURE_SWIPE_LEFT_AND_UP, "left_up")
            .put(AccessibilityService.GESTURE_SWIPE_LEFT_AND_DOWN, "left_down")
            .put(AccessibilityService.GESTURE_SWIPE_RIGHT_AND_UP, "right_up")
            .put(AccessibilityService.GESTURE_SWIPE_RIGHT_AND_DOWN, "right_down")
            .put(AccessibilityService.GESTURE_SWIPE_UP_AND_LEFT, "up_left")
            .put(AccessibilityService.GESTURE_SWIPE_UP_AND_RIGHT, "up_right")
            .put(AccessibilityService.GESTURE_SWIPE_DOWN_AND_LEFT, "down_left")
            .put(AccessibilityService.GESTURE_SWIPE_DOWN_AND_RIGHT, "down_right")
            .build();

    public static String gestureName(int gestureId) { return GESTURES.get(gestureId); }

    private static final int FLAG = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
    private static final AtomicReference<GestureObservation> CURRENT = new AtomicReference<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CountDownLatch choice = new CountDownLatch(1);
    private final CountDownLatch ready = new CountDownLatch(1);
    private final AccessibilityService service;
    private final AccessibilityService.GestureListener listener;
    private volatile boolean allowed;
    private volatile boolean closed;
    private AlertDialog dialog;
    private boolean changed;

    public GestureObservation(AccessibilityService service, AccessibilityService.GestureListener listener) {
        this.service = service;
        this.listener = listener;
    }

    public void start() {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("请在脚本工作线程调用 observeGesture");
        if (Build.VERSION.SDK_INT < 26) throw new IllegalStateException("手势监听需要 Android 8 或更高版本");
        AccessibilityManager manager = service.getSystemService(AccessibilityManager.class);
        if (manager == null || manager.isTouchExplorationEnabled())
            throw new IllegalStateException("无法独占触摸探索，请检查是否已有读屏服务在运行");
        synchronized (this) {
            if (closed || !CURRENT.compareAndSet(null, this))
                throw new IllegalStateException("手势监听已取消或正在使用");
        }
        boolean started = false;
        AccessibilityManager.TouchExplorationStateChangeListener change = enabled -> {
            if (enabled) ready.countDown();
        };
        try {
            main.post(this::confirm);
            if (!choice.await(30, TimeUnit.SECONDS) || !allowed)
                throw new IllegalStateException("本次手势监听未获同意或已超时");
            manager.addTouchExplorationStateChangeListener(change, main);
            synchronized (this) {
                AccessibilityServiceInfo info = service.getServiceInfo();
                if (closed || info == null || manager.isTouchExplorationEnabled()
                        || (info.flags & FLAG) != 0 || (info.getCapabilities()
                        & AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_TOUCH_EXPLORATION) == 0)
                    throw new IllegalStateException("无障碍服务已变化或不支持触摸探索");
                changed = true;
                info.flags |= FLAG;
                service.setServiceInfo(info);
            }
            if (!manager.isTouchExplorationEnabled()) ready.await(2, TimeUnit.SECONDS);
            synchronized (this) {
                if (closed || !manager.isTouchExplorationEnabled())
                    throw new IllegalStateException("系统未启用触摸探索");
                service.getGestureEventDispatcher().addListener(listener);
                started = true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("手势监听已停止", e);
        } finally {
            if (!started) close();
            manager.removeTouchExplorationStateChangeListener(change);
        }
    }

    private void confirm() {
        if (closed) return;
        try {
            KeyguardManager lock = service.getSystemService(KeyguardManager.class);
            if (lock == null || lock.isKeyguardLocked()) {
                choice.countDown();
                return;
            }
            dialog = new AlertDialog.Builder(service, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("临时开启手势监听？")
                    .setMessage("当前脚本请求监听全机滑动方向。开启后单击选中、双击打开、双指滚动。停止监听或结束脚本后恢复。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("本次开启", (d, which) -> allowed = true).create();
            dialog.setOnDismissListener(d -> choice.countDown());
            Window w = dialog.getWindow();
            w.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        } catch (RuntimeException e) {
            android.util.Log.w("GestureObservation", "Cannot request gesture consent", e);
            choice.countDown();
        }
    }

    public static void disconnect(AccessibilityService service) {
        GestureObservation active = CURRENT.get();
        if (active != null && active.service == service) active.close();
    }

    public boolean isClosed() { return closed; }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        choice.countDown();
        ready.countDown();
        main.post(() -> { if (dialog != null && dialog.isShowing()) dialog.dismiss(); });
        try {
            if (changed) {
                service.getGestureEventDispatcher().removeListener(listener);
                AccessibilityServiceInfo info = service.getServiceInfo();
                if (info != null && (info.flags & FLAG) != 0) {
                    info.flags &= ~FLAG;
                    service.setServiceInfo(info);
                }
            }
        } catch (RuntimeException e) {
            android.util.Log.w("GestureObservation", "Service disconnected during cleanup", e);
        } finally {
            CURRENT.compareAndSet(this, null);
        }
    }
}
