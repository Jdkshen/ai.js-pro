package com.jdkshen.aijspro.tool;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import com.jdkshen.aijspro.automation.AutomationConnectionState;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.stardust.app.GlobalAppContext;
import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.R;

import com.stardust.autojs.core.accessibility.AccessibilityService;
import com.google.android.accessibility.selecttospeak.SelectToSpeakService;
import com.stardust.autojs.core.util.ProcessShell;
import com.stardust.autojs.runtime.api.ShizukuShell;
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker;
import com.stardust.view.accessibility.AccessibilityServiceUtils;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Created by Stardust on 2017/1/26.
 */

public class AccessibilityServiceTool {

    private static final Class<? extends AccessibilityService> sAccessibilityServiceClass = SelectToSpeakService.class;
    private static final AtomicBoolean sFastEnableInProgress = new AtomicBoolean(false);
    private static volatile String sFastEnableError = "";

    static {
        // 检查（AccessibilityCheck）与启用（本类）必须指向同一个服务：
        // 漂移在这里立刻抛异常，而不是两处静默不一致（Pro 对齐 ② 的「同一份组件名」要求）。
        if (!AccessibilityCheck.SERVICE_CLASS_NAME.equals(sAccessibilityServiceClass.getName())) {
            throw new IllegalStateException("无障碍服务类名漂移：AccessibilityCheck.SERVICE_CLASS_NAME="
                    + AccessibilityCheck.SERVICE_CLASS_NAME + "，实际服务类=" + sAccessibilityServiceClass.getName());
        }
    }

    public static String getFastEnableError() { return sFastEnableError; }

    /** 系统设置里的服务组件名：唯一来源是 {@link AccessibilityCheck#componentName(String)}。 */
    public static String getAccessibilityServiceComponentName(Context context) {
        return AccessibilityCheck.componentName(context.getPackageName());
    }

    /**
     * 读取 {@link Settings.Secure#ENABLED_ACCESSIBILITY_SERVICES} 原文。
     *
     * <p><b>读失败原样抛异常（不吞）</b>：检查链路要靠它区分两件完全不同的事——
     * ①「读抛异常」（权限/ROM 限制 → `settings_unreadable`）；②「读成功但返回 null/空」
     * （系统里没有任何已启用服务 → `not_enabled`）。返回 null 只表示 ②，绝不表示 ①。
     */
    public static String readEnabledAccessibilityServices(Context context) {
        return Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    }

    /** 我们的服务走唯一来源；调用方显式传其它服务类时仍按调用方给的类拼（不改变既有重载语义）。 */
    private static String componentNameFor(Context context,
            Class<? extends android.accessibilityservice.AccessibilityService> accessibilityService) {
        if (accessibilityService == sAccessibilityServiceClass) {
            return getAccessibilityServiceComponentName(context);
        }
        return context.getPackageName() + "/" + accessibilityService.getName();
    }

    public static void enableAccessibilityService() {
        if (isFastEnableAvailable()) {
            enableAccessibilityServiceByShizukuInBackground();
            return;
        }
        if (Pref.shouldEnableAccessibilityServiceByRoot()) {
            if (!enableAccessibilityServiceByRoot(sAccessibilityServiceClass)) {
                goToAccessibilitySetting();
            }
        } else {
            goToAccessibilitySetting();
        }
    }

    private static void enableAccessibilityServiceByShizukuInBackground() {
        if (!sFastEnableInProgress.compareAndSet(false, true)) return;
        new Thread(() -> {
            boolean enabled;
            try {
                enabled = enableAccessibilityServiceByShizukuAndWaitFor(4_000, true);
            } catch (Throwable error) {
                sFastEnableError = "启用无障碍失败: " + error;
                Log.w("AccessibilityServiceTool", sFastEnableError, error);
                enabled = false;
            } finally {
                sFastEnableInProgress.set(false);
            }
            if (enabled) {
                GlobalAppContext.toast(R.string.text_enable_accessibility_service_fast_success);
            } else {
                GlobalAppContext.post(AccessibilityServiceTool::goToAccessibilitySetting);
            }
        }, "Accessibility-fast-enable").start();
    }

    public static void goToAccessibilitySetting() {
        Context context = GlobalAppContext.get();
        if (Pref.isFirstGoToAccessibilitySetting()) {
            GlobalAppContext.toast(context.getString(R.string.text_please_choose) + context.getString(R.string.app_name));
        }
        try {
            AccessibilityServiceUtils.INSTANCE.goToAccessibilitySetting(context);
        } catch (ActivityNotFoundException e) {
            GlobalAppContext.toast(context.getString(R.string.go_to_accessibility_settings) + context.getString(R.string.app_name));
        }
    }

    private static final String ENABLE_COMMAND =
            "enabled=$(settings get secure enabled_accessibility_services); " +
            "pkg='%s'; " +
            "case \"$enabled\" in " +
            "''|null) enabled=\"$pkg\" ;; " +
            "*\"$pkg\"*) ;; " +
            "*) enabled=\"$pkg:$enabled\" ;; " +
            "esac; " +
            "settings put secure enabled_accessibility_services \"$enabled\" && " +
            "settings put secure accessibility_enabled 1";

    private static String enableCommand(
            Class<? extends android.accessibilityservice.AccessibilityService> accessibilityService) {
        String serviceName = componentNameFor(GlobalAppContext.get(), accessibilityService);
        return String.format(Locale.US, ENABLE_COMMAND, serviceName);
    }

    // Enabling accessibility is not consent to persist a secure-settings grant.
    // Only use the permission if the user has already granted it separately.
    public static boolean hasSecureSettingsPermission() {
        return ContextCompat.checkSelfPermission(GlobalAppContext.get(),
                Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isFastEnableAvailable() {
        return hasSecureSettingsPermission() || ShizukuShell.isAvailable()
                || InternalAdbBroker.status(GlobalAppContext.get()).optBoolean("backendOnDemand");
    }

    private static boolean enableAccessibilityServiceDirectly(
            Class<? extends android.accessibilityservice.AccessibilityService> accessibilityService) {
        if (!hasSecureSettingsPermission()) return false;
        Context context = GlobalAppContext.get();
        String serviceName = componentNameFor(context, accessibilityService);
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (!AccessibilityServiceUtils.INSTANCE.settingsContainsComponent(enabled, serviceName)) {
                enabled = AccessibilityServiceComponents.enable(enabled, serviceName);
                if (!Settings.Secure.putString(context.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, enabled)) return false;
            }
            return Settings.Secure.putInt(context.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (SecurityException error) {
            return false;
        }
    }

    public static boolean enableAccessibilityServiceDirectlyAndWaitFor(long timeOut) {
        if (!enableAccessibilityServiceDirectly(sAccessibilityServiceClass)) return false;
        return com.jdkshen.aijspro.automation.AutomationConnectionState.awaitReady(GlobalAppContext.get(),timeOut);
    }

    public static boolean enableAccessibilityServiceByRoot(Class<? extends android.accessibilityservice.AccessibilityService> accessibilityService) {
        try {
            return TextUtils.isEmpty(ProcessShell.execCommand(
                    enableCommand(accessibilityService), true).error);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isShizukuAvailable() {
        return ShizukuShell.isAvailable();
    }

    public static boolean hasShizukuPermission() {
        return ShizukuShell.hasPermission();
    }

    /** Read only. The selected backend has already been paired and opted in on this device. */
    public static boolean accessibilityAdbOnDemand(Context context) {
        return ShizukuShell.isInternalSelected()
                && InternalAdbBroker.status(context).optBoolean("backendOnDemand");
    }

    /** Only an explicit user decision may reconnect an already paired backend. */
    public static boolean enableAfterConfirmation(Context context, long timeout,
            java.util.function.BooleanSupplier active) {
        long end = SystemClock.uptimeMillis() + timeout;
        if (!active.getAsBoolean()) return false;
        if (!hasSecureSettingsPermission() && !ShizukuShell.isAvailable() && accessibilityAdbOnDemand(context)) {
            try {
                InternalAdbBroker.connect(context, Math.min(remaining(end), 30000L));
            } catch (java.io.IOException | RuntimeException error) {
                sFastEnableError = "无法连接已配对的内置 ADB，请检查无线调试";
                return false;
            }
            if (!ShizukuShell.isInternalSelected()) {
                sFastEnableError = "连接方式已切换，请重试";
                return false;
            }
        }
        if (!active.getAsBoolean() || remaining(end) <= 0) {
            sFastEnableError = "本次申请已结束";
            return false;
        }
        return enableAccessibilityServiceByShizukuAndWaitFor(Math.min(8000L, remaining(end)), false)
                && isConnected(context);
    }

    /** Existing explicit settings action. Automatic status reads must never call this. */
    public static boolean enableAccessibilityServiceByShizukuAndWaitFor(
            long timeOut, boolean requestPermission) {
        sFastEnableError = "";
        Context context = GlobalAppContext.get();
        if (isConnected(context)) return true;
        if (hasSecureSettingsPermission()) {
            boolean enabled = enableAccessibilityServiceDirectlyAndWaitFor(timeOut);
            if (!enabled) sFastEnableError = "系统设置已请求启用，但无障碍服务尚未连接";
            return enabled;
        }
        final boolean internal = ShizukuShell.isInternalSelected();
        // Only a user-initiated request may wake a paired backend. Polling and
        // reading status must never create a shell process.
        if (internal && requestPermission && !ShizukuShell.isAvailable()
                && InternalAdbBroker.status(context).optBoolean("backendOnDemand")) {
            try {
                InternalAdbBroker.connect(context, 30_000L);
            } catch (java.io.IOException | RuntimeException error) {
                sFastEnableError = "内置 ADB 连接失败，请检查无线调试和配对状态";
                return false;
            }
        }
        if (internal != ShizukuShell.isInternalSelected()) {
            sFastEnableError = "连接方式已切换，请重试";
            return false;
        }
        if (!ShizukuShell.isAvailable()) {
            sFastEnableError = internal ? "内置 ADB 未连接，请检查连接设置" : "Shizuku 未运行或 Binder 未连接";
            return false;
        }
        if (!ShizukuShell.hasPermission()) {
            if (!requestPermission || !ShizukuShell.requestPermission(60_000)) {
                sFastEnableError = "尚未授予 AI.js Pro 的 Shizuku 权限";
                return false;
            }
        }
        long deadline = SystemClock.uptimeMillis() + Math.max(1L, timeOut);
        if (internal != ShizukuShell.isInternalSelected()) {
            sFastEnableError = "连接方式已切换，请重试";
            return false;
        }
        if (internal) {
            // ShizukuSettingsCommand is tied to the external Shizuku Binder.
            // Keep this request on the user's selected route; don't grant additional permissions.
            ShizukuShell.Result result = ShizukuShell.execute(
                    enableCommand(sAccessibilityServiceClass), (int) Math.min(5000L, remaining(deadline)), 8192);
            if (result.code != 0) {
                sFastEnableError = "内置 ADB 启用无障碍失败，" + commandError(result);
                return false;
            }
            if (com.jdkshen.aijspro.automation.AutomationConnectionState.awaitReady(context, remaining(deadline))) return true;
            sFastEnableError = "系统已接受启用请求，但无障碍服务尚未连接";
            return false;
        }
        String component = componentNameFor(context, sAccessibilityServiceClass);
        String binderError = "";
        boolean written = false;
        try {
            String before = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String enabled = AccessibilityServiceComponents.enable(before, component);
            String user = Integer.toString(android.os.Process.myUid() / 100000);
            ShizukuSettingsCommand.Result result = ShizukuSettingsCommand.execute(context, Math.min(2500L, remaining(deadline)),
                    "--user", user, "put", "secure", "enabled_accessibility_services", enabled);
            if (result.code == 0) result = ShizukuSettingsCommand.execute(context, Math.min(2500L, remaining(deadline)),
                    "--user", user, "put", "secure", "accessibility_enabled", "1");
            written = result.code == 0;
            if (!written) binderError = "exit=" + result.code + " " + (result.error + " " + result.output).trim();
        } catch (RuntimeException error) {
            binderError = error.toString();
        }
        // Compatibility for systems without settings shellCommand. The primary
        // path above does not depend on Shizuku's app_process/UserService startup.
        if (!written && remaining(deadline) > 0) {
            if (ShizukuShell.isInternalSelected()) {
                sFastEnableError = "连接方式已切换，请重试";
                return false;
            }
            ShizukuShell.Result result = ShizukuShell.execute(
                    enableCommand(sAccessibilityServiceClass), (int)Math.min(5000L, remaining(deadline)), 8192);
            written = result.code == 0;
            if (!written) {
                sFastEnableError = "写入无障碍系统设置失败: " + binderError + "; " + commandError(result);
                Log.w("AccessibilityServiceTool", sFastEnableError);
                return false;
            }
        }
        if (written && com.jdkshen.aijspro.automation.AutomationConnectionState.awaitReady(context, remaining(deadline))) return true;
        sFastEnableError = written ? "系统已接受启用请求，但无障碍服务尚未连接，请检查系统限制或重新启用服务"
                : "启用无障碍超时: " + binderError;
        Log.w("AccessibilityServiceTool", sFastEnableError);
        return false;
    }

    private static long remaining(long deadline) { return Math.max(0L, deadline - SystemClock.uptimeMillis()); }

    private static String commandError(ShizukuShell.Result result) {
        return "exit=" + result.code + " " + (result.error + " " + result.output).trim();
    }

    public static boolean enableAccessibilityServiceByRootAndWaitFor(long timeOut) {
        if (enableAccessibilityServiceByRoot(sAccessibilityServiceClass)) {
            return com.jdkshen.aijspro.automation.AutomationConnectionState.awaitReady(GlobalAppContext.get(),timeOut);
        }
        return false;
    }

    /** 授权与服务绑定是两件事。已关闭的设置优先于进程间的短时连接缓存。 */
    public static boolean isConnected(Context context) {
        return isAccessibilityServiceEnabled(context)
                && com.jdkshen.aijspro.automation.AutomationConnectionState.isReady(context);
    }

    /** Explicit OFF from the host. Never start ADB, open Settings, or write the global master flag. */
    public static boolean disableAndConfirm(Context context) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            throw new IllegalStateException("Worker required");
        String component = getAccessibilityServiceComponentName(context);
        boolean requested = AutomationConnectionState.requestDisableSelf(context);
        if (!requested && hasSecureSettingsPermission() && AutomationConnectionState.confirmedDisconnected(context)) {
            String current = readEnabledAccessibilityServices(context);
            String remaining = AccessibilityServiceComponents.disable(current, component);
            if (!TextUtils.equals(remaining, current)) {
                // A dangling setting can outlive its service. Only remove our exact component.
                if (!TextUtils.equals(current, readEnabledAccessibilityServices(context))) return false;
                if (!Settings.Secure.putString(context.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, remaining)) return false;
            }
        }
        long deadline = SystemClock.elapsedRealtime() + 4000L;
        do {
            if (!AccessibilityServiceUtils.INSTANCE.settingsContainsComponent(
                    readEnabledAccessibilityServices(context), component)
                    && AutomationConnectionState.confirmedDisconnected(context)) {
                Pref.setAccessibilityUserEnabled(false);
                return true;
            }
            if (!requested) return false;
            try {
                Thread.sleep(80L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    public static boolean isAccessibilityServiceEnabled(Context context) {
        return AccessibilityServiceUtils.INSTANCE.isAccessibilityServiceEnabled(context, sAccessibilityServiceClass);
    }

    /** task-54：当前是否允许悬浮窗（SYSTEM_ALERT_WINDOW / OVERLAY）。 */
    public static boolean canDrawOverlays(Context context) {
        if (context == null) {
            return false;
        }
        try {
            return Settings.canDrawOverlays(context);
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * task-54：Shizuku 已授权时，用 shell 身份执行
     * {@code appops set <pkg> SYSTEM_ALERT_WINDOW allow} 恢复悬浮窗权限，并以系统真实状态复查。
     *
     * <p>只在 Shizuku 已运行且 App 已授权时执行（不触发授权对话框）；失败返回 false，调用方回退提示。
     */
    public static boolean enableOverlayByShizukuAndVerify() {
        if (!ShizukuShell.isAvailable() || !ShizukuShell.hasPermission()) {
            return false;
        }
        Context context = GlobalAppContext.get();
        if (context == null) {
            return false;
        }
        try {
            String packageName = context.getPackageName();
            ShizukuShell.Result result = ShizukuShell.execute(
                    "appops set '" + packageName + "' SYSTEM_ALERT_WINDOW allow", 5_000, 4_096);
            if (result == null || result.code != 0) {
                return false;
            }
        } catch (Throwable error) {
            return false;
        }
        // MIUI 上 appops 写入后 canDrawOverlays 可能有一小段延迟，最多重试 3 次。
        for (int attempt = 0; attempt < 3; attempt++) {
            if (canDrawOverlays(context)) {
                return true;
            }
            try {
                Thread.sleep(120L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }
}
