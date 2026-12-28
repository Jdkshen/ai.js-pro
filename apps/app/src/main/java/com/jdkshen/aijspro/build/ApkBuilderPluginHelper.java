package com.jdkshen.aijspro.build;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import com.stardust.autojs.components.OnDemandAssets;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Opens the selected runtime in place. The dedicated apk-template component is
 * verified before use. ApkBuilder.prepare() fills native libraries in its workspace.
 * Status requests never initiate a download.
 */
public class ApkBuilderPluginHelper {
    private static final String TAG = "ApkBuilderPluginHelper";
    public static final String PLUGIN_PACKAGE_NAME = "com.jdkshen.apkbuilder.plugin";
    private static final String TEMPLATE_APK_PATH = "template.apk";
    private static final String CACHE_DIR_NAME = "apk-builder";
    // Only the legacy full template overrides use this heuristic.
    private static final long TEMPLATE_MIN_BYTES = 20L * 1024 * 1024;

    /** 模板可用性 + 来源说明。 */
    public static final class TemplateStatus {
        /** 能否拿到模板。 */
        public final boolean available;
        /** 当前模板的实际路径，用于打包页及任务报告。 */
        public final String source;
        /** 更详细的原因/说明；不可用时就是可展示的原因。 */
        public final String detail;

        TemplateStatus(boolean available, String source, String detail) {
            this.available = available;
            this.source = source;
            this.detail = detail;
        }
    }

    /** 一次打包实际选中的模板 + 指纹；调用方必须关闭 input。 */
    public static final class TemplateSelection implements Closeable {
        public final ApkTemplateInspector.Info info;
        public final InputStream input;
        public final TemplateStatus status;
        public final String componentVersion;
        TemplateSelection(ApkTemplateInspector.Info info, String detail) throws IOException {
            this(info, detail, "");
        }
        TemplateSelection(ApkTemplateInspector.Info info, String detail, String componentVersion) throws IOException {
            if (!info.available || !info.inspectError.isEmpty()) {
                throw new IOException("无法读取打包模板 " + info.path + "：" + info.detail
                        + (info.inspectError.isEmpty() ? "" : "（" + info.inspectError + "）"));
            }
            this.info = info;
            this.componentVersion = componentVersion;
            this.status = new TemplateStatus(true, info.path, detail);
            this.input = new FileInputStream(info.path);
        }
        @Override public void close() throws IOException {
            if (input != null) input.close();
        }
    }

    public static TemplateSelection openTemplateSelection(Context context) throws IOException {
        return openTemplateSelection(context, false);
    }

    /** forceBundled 保留原签名，指定与当前宿主配套的瘦模板并跳过所有覆盖来源。 */
    public static TemplateSelection openTemplateSelection(Context context, boolean forceBundled) throws IOException {
        return selectTemplate(context, forceBundled, true);
    }

    private static TemplateSelection selectTemplate(Context context, boolean forceBundled, boolean allowDownload)
            throws IOException {
        if (!forceBundled) {
            File manual = manualTemplateFile();
            if (isUsableTemplate(manual)) {
                return new TemplateSelection(ApkTemplateInspector.inspect(manual, ApkTemplateInspector.SOURCE_SDCARD),
                        "手动放置的模板");
            }
            TemplateSelection component = verifiedComponentSelection(context);
            if (component != null) return component;
            File cached = cachedTemplateFile(context);
            if (isUsableTemplate(cached)) {
                return new TemplateSelection(ApkTemplateInspector.inspect(cached, ApkTemplateInspector.SOURCE_HOST_CACHE),
                        "宿主当前版本缓存");
            }
        }
        try {
            File template = allowDownload
                    ? OnDemandAssets.require(context, ApkTemplateInspector.SOURCE_APK_TEMPLATE)
                    : OnDemandAssets.available(context, ApkTemplateInspector.SOURCE_APK_TEMPLATE);
            if (template == null) throw new IOException("本机未缓存打包模板");
            return new TemplateSelection(ApkTemplateInspector.inspect(template, ApkTemplateInspector.SOURCE_APK_TEMPLATE),
                    "打包模板组件，运行库从当前宿主补齐", template.getParentFile().getParentFile().getName());
        } catch (IOException error) {
            throw new IOException(error.getMessage() + "。" + missingTemplateMessage(), error);
        }
    }

    /** 只读摘要（get_status 用）；失败时返回 available=false 的结构化对象，不抛异常。 */
    public static JSONObject templateSummary(Context context, boolean forceBundled) throws org.json.JSONException {
        try (TemplateSelection selection = selectTemplate(context, forceBundled, false)) {
            return selection.info.toJson();
        } catch (Throwable error) {
            return new JSONObject()
                    .put("available", false)
                    .put("source", ApkTemplateInspector.SOURCE_NONE)
                    .put("path", "")
                    .put("sizeBytes", 0)
                    .put("sha256", "")
                    .put("engineInitSha256", "")
                    .put("engineRequireRootFix", false)
                    .put("templateStale", true)
                    .put("inspectError", error.getClass().getSimpleName() + ": " + error.getMessage())
                    .put("detail", error.getMessage() == null ? "模板不可用" : error.getMessage())
                    .put("warnings", new JSONArray().put("本机模板未就绪，首次打包需联网下载"))
                    .put("nextActions", new JSONArray().put(missingTemplateMessage()));
        }
    }

    /** 保留既有脚本及仪器测试使用的输入流入口。 */
    public static InputStream openTemplateApk(Context context) throws IOException {
        TemplateSelection selection = openTemplateSelection(context, false);
        // `.4` 的坑：以为换了模板其实没换 —— 打包时把「最终用了哪份 + 有没有 require 修复」写进日志。
        try {
            Log.i(TAG, "Template selection: " + selection.info.toJson());
            if (selection.info.templateStale) {
                Log.w(TAG, "Template stale: " + selection.info.warnings + " actions=" + selection.info.nextActions);
            }
        } catch (Throwable ignored) {
        }
        return selection.input;
    }


    /** VC26 is the first full template with the shared floating bar and dark log viewer. */
    static boolean isCompatibleComponentTemplate(int versionCode) {
        return versionCode >= 26;
    }

    private static TemplateSelection verifiedComponentSelection(Context context) throws IOException {
        if (!isCompatibleComponentTemplate(getPluginVersion(context))) return null;
        com.stardust.autojs.components.ComponentApkTemplate.Resolution resolution =
                com.stardust.autojs.components.ComponentApkBuildBridge.resolve(context);
        if (!resolution.shouldUseComponent()) return null;
        ApkTemplateInspector.Info info = ApkTemplateInspector.inspect(resolution.templateFile, "component");
        String declared = resolution.declaration.declaredSha256;
        if (!info.available || !info.inspectError.isEmpty() || (!declared.isEmpty() && !declared.equalsIgnoreCase(info.sha256))) {
            Log.w("ApkBuilderPluginHelper", "Component template fingerprint mismatch: " + resolution.id
                    + "@" + resolution.version + "; using the next available template");
            return null;
        }
        return new TemplateSelection(info, "完整打包组件 " + resolution.version, resolution.version);
    }

    /** Local probe only. A missing template can still be downloaded by an explicit build. */
    public static TemplateStatus templateStatus(Context context) {
        try (TemplateSelection selection = selectTemplate(context, false, false)) {
            return selection.status;
        } catch (IOException error) {
            return new TemplateStatus(false, "", error.getMessage());
        }
    }

    public static boolean isTemplateAvailable(Context context) {
        return templateStatus(context).available;
    }

    /** 历史方法名保留；现在只报告文件组件，不再探测组件 APK。 */
    @Deprecated
    public static boolean isPluginInstalled(Context context) {
        return com.stardust.autojs.components.ComponentApkBuildBridge.resolve(context).installed;
    }

    /** 打包插件版本号；未安装为 0。 */
    public static int getPluginVersion(Context context) {
        try {
            return com.stardust.autojs.components.ComponentRegistry.active(context, "apkbuilder")
                    .metadata().versionCode();
        } catch (com.stardust.autojs.components.ComponentException missing) {
            return 0;
        }
    }

    /** 已安装插件的展示名（「APK 打包插件 (1.0.0)」）；未安装返回空串。 */
    public static String pluginLabel(Context context) {
        com.stardust.autojs.components.ComponentApkTemplate.Resolution value =
                com.stardust.autojs.components.ComponentApkBuildBridge.resolve(context);
        return value.installed ? "打包组件 (" + value.version + ")" : "";
    }

    /** 手动覆盖模板的位置（放这里就不必装插件）。 */
    public static File manualTemplateFile() {
        return new File(Environment.getExternalStorageDirectory(), TEMPLATE_APK_PATH);
    }

    /** 从插件落地到宿主私有目录的模板路径。 */
    public static File cachedTemplateFile(Context context) {
        return new File(cacheDir(context), TEMPLATE_APK_PATH);
    }

    /** 历史遗留探测：官方 Auto.js 的 ApkBuilder 插件（当前打包链路不依赖它）。 */
    public static boolean isLegacyPluginAvailable(Context context) {
        return false; // 安装式模板提供者不再接入。
    }

    // ------------------------------------------------------------------ 内部

    /** task-106：模板缓存按宿主 versionCode 分目录，升级后不会用旧模板。 */
    private static File cacheDir(Context context) {
        return new File(new File(context.getFilesDir(), CACHE_DIR_NAME),
                String.valueOf(hostVersionCode(context)));
    }

    private static int hostVersionCode(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (Throwable error) {
            return 0;
        }
    }

    private static boolean isUsableTemplate(File file) {
        return file != null && file.isFile() && file.length() >= TEMPLATE_MIN_BYTES;
    }

    /** Clears only the legacy host cache, never the manual override, project or components. */
    public static int clearCachedTemplates(Context context) {
        File cached = cachedTemplateFile(context);
        File dir = cached == null ? null : cached.getParentFile();
        int removed = dir == null ? 0 : deleteTreeCounting(dir);
        Log.i(TAG, "template cache cleared dir=" + (dir == null ? "" : dir.getPath())
                + " files=" + removed);
        return removed;
    }

    private static int deleteTreeCounting(File file) {
        if (file == null || !file.exists()) return 0;
        int count = 0;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) count += deleteTreeCounting(child);
            }
        }
        return (file.delete() ? 1 : 0) + count;
    }

    private static String missingTemplateMessage() {
        return "首次打包请联网重试，或在组件页下载「轻量打包模板」（apk-template）后离线使用。"
                + "也可手动放置完整模板到 /sdcard/template.apk。";
    }
}
