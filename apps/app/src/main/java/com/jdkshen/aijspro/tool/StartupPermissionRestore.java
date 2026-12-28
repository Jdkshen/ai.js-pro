package com.jdkshen.aijspro.tool;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;
import com.stardust.app.GlobalAppContext;

import java.util.concurrent.atomic.AtomicBoolean;

/** 恢复悬浮菜单。手动关闭的无障碍只能由用户再次开启。 */
public final class StartupPermissionRestore {

    private static final String TAG = "PermissionRestore";

    /** 悬浮窗恢复前的延迟：等首页首帧/Application 初始化完成，避免和启动抢主线程。 */
    private static final long OVERLAY_RESTORE_DELAY_MS = 1_200L;

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private StartupPermissionRestore() {
    }

    /** 主进程启动时调用；重复调用无副作用。 */
    public static void restoreOnStartup(Application application) {
        if (application == null || !STARTED.compareAndSet(false, true)) {
            return;
        }
        Context context = application.getApplicationContext();
        // 悬浮窗要主线程操作（FloatyService/WindowManager），延后一点等启动稳定。
        GlobalAppContext.postDelayed(() -> restoreOverlay(context), OVERLAY_RESTORE_DELAY_MS);
    }

    // ------------------------------------------------------------------
    // 悬浮窗
    // ------------------------------------------------------------------

    private static void restoreOverlay(Context context) {
        try {
            if (!Pref.isFloatingMenuShown()) {
                return;
            }
            if (FloatyWindowManger.isCircularMenuShowing()) {
                return;
            }
            if (AccessibilityServiceTool.canDrawOverlays(context)) {
                if (FloatyWindowManger.showCircularMenu()) {
                    Pref.setOverlayRevokedPrompted(false);
                    Log.i(TAG, "已按上次状态恢复悬浮菜单");
                }
                return;
            }
            // 权限被系统/MIUI 覆盖安装撤销：Shizuku 已授权时后台尝试 appops 恢复（不弹授权框）。
            // Shizuku 命令最坏几秒，绝不能在主线程同步跑（启动 ANR）。
            if (AccessibilityServiceTool.isShizukuAvailable()
                    && AccessibilityServiceTool.hasShizukuPermission()) {
                Thread worker = new Thread(() -> {
                    boolean healed = false;
                    try {
                        healed = AccessibilityServiceTool.enableOverlayByShizukuAndVerify();
                    } catch (Throwable error) {
                        Log.w(TAG, "通过 Shizuku 恢复悬浮窗权限失败", error);
                    }
                    final boolean restored = healed;
                    GlobalAppContext.post(() -> {
                        if (restored && FloatyWindowManger.showCircularMenu()) {
                            Pref.setOverlayRevokedPrompted(false);
                            Log.i(TAG, "已通过 Shizuku 恢复悬浮窗权限并重新显示悬浮菜单");
                            toastAfterSplash("已通过 Shizuku 恢复悬浮窗权限");
                        } else {
                            clearOverlayIntentAndPrompt();
                        }
                    });
                }, "permission-restore-overlay");
                worker.setDaemon(true);
                worker.start();
                return;
            }
            // 没有 Shizuku：清除「希望显示」的意图，只提示一次，避免每次启动都弹。
            clearOverlayIntentAndPrompt();
        } catch (Throwable error) {
            Log.w(TAG, "恢复悬浮窗状态失败", error);
        }
    }

    /** 悬浮窗权限确实恢复不了：清掉显示意图并只提示一次。 */
    private static void clearOverlayIntentAndPrompt() {
        try {
            Pref.setFloatingMenuShown(false);
            if (!Pref.isOverlayRevokedPrompted()) {
                Pref.setOverlayRevokedPrompted(true);
                Log.i(TAG, "悬浮窗权限已被撤销，清除显示意图并提示");
                GlobalAppContext.toast("悬浮窗权限已被系统重置，请重新开启「悬浮窗」");
            }
        } catch (Throwable error) {
            Log.w(TAG, "清理悬浮窗意图失败", error);
        }
    }

    /**
     * FusionIDE 启动屏（约 1.1s）期间不弹提示，避免盖住品牌画面/版本号；
     * 延后到进入主界面之后再弹。
     */
    private static void toastAfterSplash(final String message) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> GlobalAppContext.toast(message), 1900);
    }
}
