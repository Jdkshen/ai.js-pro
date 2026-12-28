package com.stardust.autojs.runtime.api;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import android.util.Log;

import com.stardust.autojs.annotation.ScriptInterface;
import com.stardust.util.IntentUtil;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.mozilla.javascript.Scriptable;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;

/**
 * Created by Stardust on 2017/4/2.
 */

public class AppUtils {

    private Context mContext;
    private AppUtils activitySource;
    private com.stardust.autojs.execution.ScriptUiDisplay scriptDisplay;

    public AppUtils forScriptDisplay(com.stardust.autojs.execution.ScriptUiDisplay target) {
        // IntentUtil launches file viewers and Settings via its supplied context, too.
        Context scoped = new android.content.ContextWrapper(mContext) {
            @Override public void startActivity(Intent intent) { target.launch(getBaseContext(), intent); }
            @Override public void startActivity(Intent intent, android.os.Bundle options) {
                target.launch(getBaseContext(), intent);
            }
        };
        AppUtils copy = new AppUtils(scoped, mFileProviderAuthority);
        copy.scriptDisplay = target;
        copy.activitySource = this;
        return copy;
    }
    private volatile WeakReference<Activity> mCurrentActivity = new WeakReference<>(null);
    /**
     * AI.js Pro 的 top activity：与 currentActivity 不同——它在重叠 Activity 切换时不被
     * pause 清空，只在被记录的 Activity 被销毁时置空（见 AI.js Pro 的生命周期回调）。
     */
    private volatile WeakReference<Activity> mTopActivity = new WeakReference<>(null);
    private final String mFileProviderAuthority;

    public AppUtils(Context context) {
        mContext = context;
        mFileProviderAuthority = null;
    }

    public AppUtils(Context context, String fileProviderAuthority) {
        mContext = context;
        mFileProviderAuthority = fileProviderAuthority;
    }

    @ScriptInterface
    public boolean launchPackage(String packageName) {
        if (scriptDisplay != null) return scriptDisplay.launch(mContext, packageName);
        try {
            PackageManager packageManager = mContext.getPackageManager();
            mContext.startActivity(packageManager.getLaunchIntentForPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception e) {
            return false;
        }

    }

    @ScriptInterface
    public void sendLocalBroadcastSync(Intent intent) {
        LocalBroadcastManager.getInstance(mContext).sendBroadcastSync(intent);
    }

    @ScriptInterface
    public boolean launchApp(String appName) {
        String pkg = getPackageName(appName);
        if (pkg == null)
            return false;
        return launchPackage(pkg);
    }

    @ScriptInterface
    public String getPackageName(String appName) {
        PackageManager packageManager = mContext.getPackageManager();
        List<ApplicationInfo> installedApplications = packageManager.getInstalledApplications(PackageManager.GET_META_DATA);
        for (ApplicationInfo applicationInfo : installedApplications) {
            if (packageManager.getApplicationLabel(applicationInfo).toString().equals(appName)) {
                return applicationInfo.packageName;
            }
        }
        return null;
    }

    @ScriptInterface
    public String getAppName(String packageName) {
        PackageManager packageManager = mContext.getPackageManager();
        try {
            ApplicationInfo applicationInfo = packageManager.getApplicationInfo(packageName, 0);
            CharSequence appName = packageManager.getApplicationLabel(applicationInfo);
            return appName == null ? null : appName.toString();
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /**
     * 已安装应用列表。注意：**不要**改回 getInstalledPackages —— 脚本侧的 `app.getInstalledPackages()`
     * 需要返回 JS 数组（见 `__app__.js`），而 Java 方法名被占位后 JS 层就无法覆盖同名成员。
     */
    @ScriptInterface
    public List<PackageInfo> getInstalledPackageList() {
        return getInstalledPackageList(0);
    }

    @ScriptInterface
    public List<ApplicationInfo> getInstalledApplicationList(int flags) {
        PackageManager pm = mContext.getPackageManager();
        List<ApplicationInfo> result = new java.util.ArrayList<>();
        for (ApplicationInfo info : pm.getInstalledApplications(flags)) {
            result.add(new LabeledApplicationInfo(info, pm));
        }
        return result;
    }

    @ScriptInterface
    public List<PackageInfo> getInstalledPackageList(int flags) {
        PackageManager packageManager = mContext.getPackageManager();
        List<PackageInfo> packages = packageManager.getInstalledPackages(flags);
        for (PackageInfo info : packages) {
            if (info != null && info.applicationInfo != null) {
                info.applicationInfo = new LabeledApplicationInfo(info.applicationInfo, packageManager);
            }
        }
        return packages;
    }

    /**
     * AI.js Pro 的 `app.getApkInfo(path)`：解析 APK 文件返回 PackageInfo。
     * 已补上 sourceDir/publicSourceDir，因此 `apkInfo.applicationInfo.label`、
     * `apkInfo.applicationInfo.loadIcon(pm)` 都能直接拿到。
     *
     * @param path APK 文件路径
     * @return 解析失败时返回 null
     */
    @ScriptInterface
    public PackageInfo getApkInfo(String path) {
        PackageManager packageManager = mContext.getPackageManager();
        PackageInfo info = packageManager.getPackageArchiveInfo(path, 0);
        if (info != null && info.applicationInfo != null) {
            info.applicationInfo.sourceDir = path;
            info.applicationInfo.publicSourceDir = path;
            info.applicationInfo = new LabeledApplicationInfo(info.applicationInfo, packageManager);
        }
        return info;
    }

    /**
     * Android 的 ApplicationInfo 只有 `loadLabel(pm)`，而 AI.js Pro 的脚本习惯直接读
     * `applicationInfo.label`；这里给 applicationInfo 挂上一个带 `getLabel()` 的子类。
     */
    public static class LabeledApplicationInfo extends ApplicationInfo {

        private final PackageManager mPackageManager;

        LabeledApplicationInfo(ApplicationInfo source, PackageManager packageManager) {
            super(source);
            mPackageManager = packageManager;
        }

        /** 对应 Pro 示例里的 `apkInfo.applicationInfo.label`。 */
        public CharSequence getLabel() {
            return loadLabel(mPackageManager);
        }
    }

    @ScriptInterface
    public boolean openAppSetting(String packageName) {
        return IntentUtil.goToAppDetailSettings(mContext, packageName);
    }

    @ScriptInterface
    public String getFileProviderAuthority() {
        return mFileProviderAuthority;
    }

    @ScriptInterface
    public String getAppInfo(String packageName) {
        org.json.JSONObject info = new org.json.JSONObject();
        try {
            info.put("packageName", packageName);
            PackageManager pm = mContext.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            info.put("label", pm.getApplicationLabel(ai).toString());
            android.content.pm.PackageInfo packageInfo = pm.getPackageInfo(packageName, 0);
            info.put("versionName", packageInfo.versionName == null ? "" : packageInfo.versionName);
            info.put("versionCode", packageInfo.versionCode);
        } catch (Exception e) {
            try {
                info.put("packageName", packageName);
                info.put("label", "");
            } catch (org.json.JSONException ignored) {
            }
        }
        return info.toString();
    }

    @SuppressWarnings("deprecation")
    private Activity onTarget(Activity activity) {
        return activity != null && activity.getWindowManager().getDefaultDisplay().getDisplayId() == scriptDisplay.getId()
                ? activity : null;
    }

    @Nullable
    public Activity getCurrentActivity() {
        if (activitySource != null) return onTarget(activitySource.getCurrentActivity());
        Log.d("App", "getCurrentActivity: " + mCurrentActivity.get());
        return mCurrentActivity.get();
    }

    /**
     * AI.js Pro 的同名方法：返回当前 top Activity（无则为 null）。
     * 语义与 Pro 一致：created/resumed/started 时更新，仅在其被销毁时清空。
     */
    @ScriptInterface
    public Activity getTopActivity() {
        if (activitySource != null) return onTarget(activitySource.getTopActivity());
        return mTopActivity.get();
    }

    /**
     * AI.js Pro 的同名方法（内部注入用，脚本可调）。
     */
    public void setTopActivity(Activity activity) {
        mTopActivity = new WeakReference<>(activity);
    }

    /**
     * AI.js Pro 的 app.getPathFromUri(uri)：把 content:// 等 Uri 解析为文件路径（失败为 null）。
     */
    @Nullable
    @ScriptInterface
    public String getPathFromUri(Uri uri) {
        if (uri == null) {
            return null;
        }
        if ("file".equals(uri.getScheme())) {
            return uri.getPath();
        }
        try (android.database.Cursor cursor = mContext.getContentResolver().query(uri,
                new String[]{android.provider.MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(android.provider.MediaStore.MediaColumns.DATA);
                if (index >= 0) {
                    String path = cursor.getString(index);
                    if (path != null && new java.io.File(path).exists()) {
                        return path;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String uriPath = uri.getPath();
        if (uriPath != null) {
            int index = uriPath.indexOf("external_files");
            if (index >= 0) {
                String suffix = uriPath.substring(index + "external_files".length());
                if (suffix.startsWith("/")) {
                    suffix = suffix.substring(1);
                }
                java.io.File file = new java.io.File(android.os.Environment.getExternalStorageDirectory(), suffix);
                if (file.exists() && file.canRead()) {
                    return file.getPath();
                }
            }
        }
        return null;
    }

    /**
     * 字符串版重载：脚本常直接传字符串（否则 Rhino 无法把 String 转成 Uri）。
     */
    @Nullable
    @ScriptInterface
    public String getPathFromUri(String uri) {
        return uri == null ? null : getPathFromUri(Uri.parse(uri));
    }

    @ScriptInterface
    public void uninstall(String packageName) {
        mContext.startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @ScriptInterface
    public void viewFile(String path) {
        if (path == null)
            throw new NullPointerException("path == null");
        IntentUtil.viewFile(mContext, path, mFileProviderAuthority);
    }

    /**
     * app.viewFile(path, {fresh:true}) 的 Rhino 入口。
     *
     * <p>无第二参时仍走上面的旧方法；带 options 时返回 ViewerResult：
     * Rhino 可读 getter（viewerKey/fallback/fallbackReason/opened/path），复制失败会回退原路径并标记。
     */
    @Keep
    @ScriptInterface
    public IntentUtil.ViewerResult viewFile(String path, Object options) {
        if (path == null)
            throw new NullPointerException("path == null");
        boolean fresh = parseFreshOption(options);
        return IntentUtil.viewFileResult(mContext, path, null, mFileProviderAuthority, fresh);
    }

    private static boolean parseFreshOption(Object options) {
        if (options == null) {
            throw new IllegalArgumentException("app.viewFile 第二参 options 必须是对象，例如 {fresh:true}");
        }
        Object value = null;
        if (options instanceof Scriptable) {
            Scriptable scriptable = (Scriptable) options;
            value = ScriptableObjectGet(scriptable, "fresh");
            if (value == null || value == Scriptable.NOT_FOUND) {
                return false;
            }
        } else if (options instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) options;
            if (!map.containsKey("fresh")) {
                return false;
            }
            value = map.get("fresh");
        } else {
            throw new IllegalArgumentException("app.viewFile 第二参 options 必须是对象，例如 {fresh:true}");
        }
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException("app.viewFile 的 options.fresh 必须是布尔值");
        }
        return (Boolean) value;
    }

    private static Object ScriptableObjectGet(Scriptable scriptable, String key) {
        try {
            return org.mozilla.javascript.ScriptableObject.getProperty(scriptable, key);
        } catch (Throwable ignored) {
            return Scriptable.NOT_FOUND;
        }
    }

    @ScriptInterface
    public void editFile(String path) {
        if (path == null)
            throw new NullPointerException("path == null");
        IntentUtil.editFile(mContext, path, mFileProviderAuthority);
    }

    @ScriptInterface
    public void openUrl(String url) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        mContext.startActivity(new Intent(Intent.ACTION_VIEW)
                .setData(Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    public void setCurrentActivity(Activity currentActivity) {
        mCurrentActivity = new WeakReference<>(currentActivity);
        Log.d("App", "setCurrentActivity: " + currentActivity);
    }
}
