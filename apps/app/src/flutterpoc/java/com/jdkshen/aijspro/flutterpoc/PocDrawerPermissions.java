package com.jdkshen.aijspro.flutterpoc;

import android.Manifest;
import android.app.Activity;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.jdkshen.aijspro.tool.AccessibilityServiceTool;
import com.stardust.app.AppOpsKt;
import com.stardust.notification.NotificationListenerService;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Local drawer only. Reading a permission must never trigger a request or start a service. */
final class PocDrawerPermissions {
    static final int REQUEST_CODE = 0x53A8;
    private static final String TAG = "DrawerPermissions";
    private static final String PREFS = "drawer_permission_denials";
    private static final String APP_LIST = "com.android.permission.GET_INSTALLED_APPS";
    private static final String PROMOTED = "android.permission.POST_PROMOTED_NOTIFICATIONS";
    private static final String READ = Manifest.permission.READ_EXTERNAL_STORAGE;
    private static final String WRITE = Manifest.permission.WRITE_EXTERNAL_STORAGE;

    private PocDrawerPermissions() {}

    private static void requireHost(Activity activity) {
        // The log viewer subclasses GlassFlutterActivity and has no permission drawer.
        if (activity.getClass() != GlassFlutterActivity.class) {
            throw new UnsupportedOperationException("请在主界面侧栏管理权限");
        }
    }

    private static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static String status(boolean granted) {
        return granted ? "granted" : "denied";
    }

    interface Probe { String read() throws Exception; }

    static void read(JSONObject result, String key, Probe probe) throws JSONException {
        String value;
        try {
            value = probe.read();
        } catch (Exception | LinkageError failure) {
            Log.w(TAG, "无法读取权限 " + key, failure);
            value = "unknown";
        }
        if (value != null) result.put(key, value);
    }

    static JSONObject snapshot(Activity activity) throws JSONException {
        requireHost(activity);
        Context c = activity.getApplicationContext();
        PackageManager pm = c.getPackageManager();
        JSONObject result = new JSONObject();
        read(result, "storage", () -> storage(c));
        read(result, "overlay", () -> status(Settings.canDrawOverlays(c)));
        read(result, "notifications", () -> status(c.getSystemService(NotificationManager.class)
                .areNotificationsEnabled()));
        read(result, "listener", () -> status(NotificationListenerService.hasAccess(c)));
        read(result, "usage", () -> status(AppOpsKt.isOpPermissionGranted(c, AppOpsManager.OPSTR_GET_USAGE_STATS)));
        read(result, "battery", () -> status(batteryExempt(c)));
        read(result, "install", () -> status(pm.canRequestPackageInstalls()));
        read(result, "write", () -> status(Settings.System.canWrite(c)));
        read(result, "location", () -> locationState(granted(c, Manifest.permission.ACCESS_FINE_LOCATION),
                granted(c, Manifest.permission.ACCESS_COARSE_LOCATION)));
        read(result, "microphone", () -> status(granted(c, Manifest.permission.RECORD_AUDIO)));
        read(result, "phone", () -> status(granted(c, Manifest.permission.READ_PHONE_STATE)));
        read(result, "pip", () -> supportsPip(pm) ? status(c.getSystemService(AppOpsManager.class)
                .checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), c.getPackageName())
                == AppOpsManager.MODE_ALLOWED) : null);

        // Only expose optional capabilities when the installed (merged) manifest requests them.
        List<String> declared = declaredPermissions(c);
        if (declared.contains(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            read(result, "secure", () -> status(granted(c, Manifest.permission.WRITE_SECURE_SETTINGS)));
        }
        if (declared.contains(APP_LIST)) {
            read(result, "apps", () -> hasAppListPrompt(pm) ? status(granted(c, APP_LIST)) : null);
        }
        if (declared.contains(PROMOTED) && Build.VERSION.SDK_INT >= 36) {
            read(result, "promoted", () -> {
                if (promotedSettings(c) == null) return null;
                NotificationManager manager = c.getSystemService(NotificationManager.class);
                return status((Boolean) manager.getClass().getMethod("canPostPromotedNotifications").invoke(manager));
            });
        }
        return result;
    }

    private static List<String> declaredPermissions(Context context) {
        try {
            String[] names = context.getPackageManager().getPackageInfo(context.getPackageName(),
                    PackageManager.GET_PERMISSIONS).requestedPermissions;
            if (names != null) return Arrays.asList(names);
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            Log.w(TAG, "无法读取当前安装包的权限声明", failure);
        }
        return Collections.emptyList();
    }

    private static boolean supportsPip(PackageManager pm) {
        return pm.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private static boolean hasAppListPrompt(PackageManager pm) {
        try {
            PermissionInfo permission = pm.getPermissionInfo(APP_LIST, 0);
            return (permission.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE)
                    == PermissionInfo.PROTECTION_DANGEROUS;
        } catch (PackageManager.NameNotFoundException unsupported) {
            return false;
        }
    }

    private static boolean batteryExempt(Context c) {
        return c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
    }

    static String locationState(boolean fine, boolean coarse) {
        return fine ? "granted" : coarse ? "partial" : "denied";
    }

    static String storageState(int sdk, boolean manager, boolean read, boolean write) {
        if (sdk >= 30 && manager) return "granted";
        if (sdk >= 33) return status(read);
        return read && write ? "granted" : read || write ? "partial" : "denied";
    }

    static String storage(Context c) {
        int sdk = Build.VERSION.SDK_INT;
        return storageState(sdk, sdk >= 30 && Environment.isExternalStorageManager(),
                granted(c, READ), sdk < 33 && granted(c, WRITE));
    }

    /** target 28 uses legacy storage. A readable app-private script folder proves no permission. */
    static String[] requestable(String key, int sdk) {
        if ("storage".equals(key)) return sdk >= 33 ? new String[]{READ} : new String[]{READ, WRITE};
        if ("apps".equals(key)) return new String[]{APP_LIST};
        if ("location".equals(key)) return sdk >= 31
                ? new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        if ("microphone".equals(key)) return new String[]{Manifest.permission.RECORD_AUDIO};
        if ("phone".equals(key)) return new String[]{Manifest.permission.READ_PHONE_STATE};
        return new String[0];
    }

    static void rememberResult(Context c, String[] permissions, int[] results) {
        if (results.length == 0 || permissions.length != results.length) return;
        SharedPreferences.Editor editor = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        for (int i = 0; i < permissions.length; i++) {
            if (results[i] == PackageManager.PERMISSION_DENIED) editor.putBoolean(permissions[i], true);
            else editor.remove(permissions[i]);
        }
        editor.apply();
    }

    static boolean shouldRequest(boolean granted, boolean deniedBefore, boolean showRationale) {
        return !granted && (!deniedBefore || showRationale);
    }

    private static boolean request(Activity activity, String key, String[] permissions) {
        if ("storage".equals(key) && "granted".equals(storage(activity))) return false;
        SharedPreferences history = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean needed = false;
        for (String name : permissions) {
            if (granted(activity, name)) continue;
            if (!shouldRequest(false, history.getBoolean(name, false),
                    activity.shouldShowRequestPermissionRationale(name))) return false;
            needed = true;
        }
        if (!needed) return false;
        try {
            activity.requestPermissions(permissions, REQUEST_CODE);
            return true;
        } catch (RuntimeException unsupported) {
            Log.w(TAG, "系统无法显示授权窗口 " + key, unsupported);
            return false;
        }
    }

    private static Intent forApp(Context c, String action) {
        return new Intent(action, Uri.fromParts("package", c.getPackageName(), null));
    }

    private static Intent promotedSettings(Context c) {
        if (Build.VERSION.SDK_INT < 36) return null;
        // Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS was added after compileSdk 35.
        Intent intent = new Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS")
                .putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
        if (intent.resolveActivity(c.getPackageManager()) != null) return intent;
        // Also recognize the alternate entry used by the existing LiveUpdateSupport screen.
        intent = forApp(c, "android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS")
                .putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
        return intent.resolveActivity(c.getPackageManager()) != null ? intent : null;
    }

    private static boolean launch(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "系统设置入口不可用 " + intent.getAction(), error);
            return false;
        }
    }

    // Some ROMs publish a permission editor but reserve its use for Settings.
    // Resolve the handler before sending package and permission extras to it.
    static boolean accessibleEditor(boolean systemApp, boolean exported, boolean enabled,
                                    boolean callerAllowed) {
        return systemApp && exported && enabled && callerAllowed;
    }

    private static boolean launchEditor(Activity activity, Intent intent) {
        try {
            ResolveInfo resolved = activity.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            ActivityInfo info = resolved == null ? null : resolved.activityInfo;
            if (info == null || info.applicationInfo == null ||
                    !accessibleEditor((info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0,
                            info.exported, info.enabled && info.applicationInfo.enabled,
                            info.permission == null || granted(activity, info.permission))) return false;
            return launch(activity, intent.setClassName(info.packageName, info.name));
        } catch (RuntimeException unsupported) {
            Log.w(TAG, "无法读取系统权限入口 " + intent.getAction(), unsupported);
            return false;
        }
    }

    private static Intent permissionEditor(Activity activity, String action) {
        return new Intent(action).putExtra(Intent.EXTRA_PACKAGE_NAME, activity.getPackageName())
                .putExtra(Intent.EXTRA_USER, Process.myUserHandle());
    }

    static String runtimeEntry(String key, BooleanSupplier tryRequest, BooleanSupplier tryEditor) {
        // Some permission editors open successfully but omit legacy file access entirely.
        boolean storage = "storage".equals(key);
        if (storage && tryRequest.getAsBoolean()) return "request";
        if (tryEditor.getAsBoolean()) return "settings";
        if (!storage && tryRequest.getAsBoolean()) return "request";
        return null;
    }

    private static String runtimeRoute(Activity activity, String key) {
        String[] permissions = requestable(key, Build.VERSION.SDK_INT);
        String route = runtimeEntry(key,
                () -> request(activity, key, permissions),
                () -> launchEditor(activity, permissionEditor(activity, "android.intent.action.MANAGE_APP_PERMISSION")
                        .putExtra("android.intent.extra.PERMISSION_NAME", permissions[0])));
        if (route != null) return route;
        if (launchEditor(activity, new Intent("miui.intent.action.APP_PERM_EDITOR")
                .setPackage("com.miui.securitycenter").putExtra("extra_pkgname", activity.getPackageName()))
                || launchEditor(activity, permissionEditor(activity, "android.settings.APP_PERMISSIONS_SETTINGS"))
                || launchEditor(activity, permissionEditor(activity, "android.intent.action.MANAGE_APP_PERMISSIONS"))) {
            return "permissions";
        }
        return null;
    }

    static String hint(String key, String route) {
        if ("storage".equals(key) && !"request".equals(route)) {
            return "若无法读写且没有文件开关，可在 AI.js Pro 设置 → 脚本目录选择「应用专属目录」";
        }
        if ("list".equals(route)) return "请在列表中选择 AI.js Pro";
        if ("notifications".equals(route)) return "请在通知设置中选择「实况通知」";
        if ("details".equals(key) || !("details".equals(route) || "permissions".equals(route))) return null;
        String label;
        switch (key) {
            case "apps": label = "读取应用列表"; break;
            case "location": label = "位置信息"; break;
            case "microphone": label = "麦克风"; break;
            case "phone": label = "电话"; break;
            default: return "此系统未开放直达入口，请在系统设置中搜索该权限";
        }
        return "details".equals(route) ? "请点「权限」，再选择「" + label + "」"
                : "请在 AI.js Pro 权限中选择「" + label + "」";
    }

    static void openAccessibility(Activity activity) {
        String service = AccessibilityServiceTool.getAccessibilityServiceComponentName(activity);
        if (launchEditor(activity, new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                .putExtra(Intent.EXTRA_COMPONENT_NAME, service))) return;
        String highlight = ":settings:fragment_args_key";
        Bundle args = new Bundle();
        args.putString(highlight, service);
        if (!launch(activity, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(highlight, service).putExtra(":settings:show_fragment_args", args))) {
            throw new IllegalStateException("请在系统设置中打开无障碍服务");
        }
        Toast.makeText(activity, "请在无障碍服务中选择 AI.js Pro", Toast.LENGTH_LONG).show();
    }

    static JSONObject open(Activity activity, String key) throws JSONException {
        requireHost(activity);
        if (Looper.myLooper() != Looper.getMainLooper() || activity.isFinishing()
                || activity.isDestroyed() || !activity.hasWindowFocus()) {
            throw new IllegalStateException("请回到主界面再管理权限");
        }
        String route = openRoute(activity, key);
        // A successful launch says nothing about the user's decision. Re-read on resume/result.
        String hint = hint(key, route);
        if (hint != null) Toast.makeText(activity, hint, Toast.LENGTH_LONG).show();
        return new JSONObject().put("opened", true).put("route", route).put("hint", hint);
    }

    private static String openRoute(Activity activity, String key) {
        Intent intent = null;
        Intent fallback = null;
        switch (key) {
            case "location":
            case "microphone":
            case "phone":
            case "storage":
            case "apps":
                if ("apps".equals(key) && (!declaredPermissions(activity).contains(APP_LIST)
                        || !hasAppListPrompt(activity.getPackageManager()))) {
                    throw new UnsupportedOperationException("当前系统没有应用列表授权入口");
                }
                String route = runtimeRoute(activity, key);
                if (route != null) return route;
                break;
            case "details":
                break;
            case "overlay":
                intent = forApp(activity, Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                fallback = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                break;
            case "notifications":
                intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                break;
            case "promoted":
                intent = promotedSettings(activity);
                if (intent == null || !declaredPermissions(activity).contains(PROMOTED)) {
                    throw new UnsupportedOperationException("当前系统没有实况通知设置入口");
                }
                fallback = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                break;
            case "listener":
                if (Build.VERSION.SDK_INT >= 30) {
                    intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    new ComponentName(activity, NotificationListenerService.class).flattenToString());
                }
                fallback = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                break;
            case "usage":
                intent = forApp(activity, Settings.ACTION_USAGE_ACCESS_SETTINGS);
                fallback = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
                break;
            case "battery":
                if (!batteryExempt(activity)) {
                    intent = forApp(activity, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                } else {
                    intent = forApp(activity, "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL");
                }
                fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                break;
            case "install":
                intent = forApp(activity, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                fallback = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                break;
            case "write":
                intent = forApp(activity, Settings.ACTION_MANAGE_WRITE_SETTINGS);
                fallback = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                break;
            case "pip":
                if (!supportsPip(activity.getPackageManager())) {
                    throw new UnsupportedOperationException("当前设备不支持画中画");
                }
                intent = forApp(activity, "android.settings.PICTURE_IN_PICTURE_SETTINGS");
                fallback = new Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS");
                break;
            default:
                throw new IllegalArgumentException("不支持的权限项");
        }
        if (intent != null && launch(activity, intent)) {
            // Android 11+ may ignore the package URI for overlay permission.
            return "overlay".equals(key) && Build.VERSION.SDK_INT >= 30 ? "list" : "settings";
        }
        if (fallback != null && launch(activity, fallback)) {
            return "promoted".equals(key) ? "notifications" : "list";
        }
        if (launch(activity, forApp(activity, Settings.ACTION_APPLICATION_DETAILS_SETTINGS))) return "details";
        throw new IllegalStateException("无法打开系统权限设置，请在系统设置的应用管理中查看");
    }
}
