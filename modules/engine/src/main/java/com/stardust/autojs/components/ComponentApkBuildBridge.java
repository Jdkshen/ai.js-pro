package com.stardust.autojs.components;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;

/**
 * APK 打包组件的<b>文件形态取数路径</b>：优先把 {@code files/components/apkbuilder/<version>/assets/template.apk}
 * <b>原地</b>交给宿主打包链路；装不到/不可用时由调用方回落今天的 APK 插件/内置模板路径（两者并存，互不破坏）。
 *
 * <p>本类是 {@link ComponentApkTemplate}（纯逻辑）的 Android 胶水，与 {@link ComponentOcrBridge} 同构：
 * <ul>
 *   <li>{@link #isInstalled} / {@link #templateFileOrNull} / {@link #openTemplateOrNull} /
 *       {@link #createBuilderOrNull} <b>永不抛</b>：失败一律返回 false/null 并把原因写进 {@link #lastError()}，
 *       调用方**回落**原链路（原链路逐字未改）；</li>
 *   <li>{@link #describe} 给诊断 JSON（面板/日志/真机核对同源）。</li>
 * </ul>
 *
 * <p><b>为什么用反射建 ApkBuilder</b>（而不是直接 {@code new}）：本包刻意保持「只依赖 android.jar + org.json」，
 * 这样整个包能用 {@code javac -cp android.jar} 离线编译、纯逻辑能在 JVM 上跑用例
 * （{@code tools/components/verify-poc-java.ps1} / {@code tools/components/verify/ApkBuildTemplateCheck.java}）。
 * 而 {@code ApkBuilder} 在 {@code apps/app}（{@code com.jdkshen.aijspro.autojs.build.ApkBuilder}）与
 * {@code third-party/ApkBuilder}（{@code com.stardust.autojs.apkbuilder.ApkBuilder}）两处，
 * {@code modules/engine} 都不能静态引用它们（一个反向依赖会成环、一个模块不在引擎依赖里）。
 * 反射目标类名固定、构造形状固定（{@code (File, File, String)}），拿不到时<b>点名报错</b>（不吞）——
 * 与 {@link ComponentOcrBridge} 对 {@code PPOcr}/{@code Ocr} 的做法完全一致。
 *
 * <p><b>零复制</b>：{@link #createBuilderOrNull} 走 {@code ApkBuilder(File, File, String)}
 * （{@code apps/app/src/main/java/com/jdkshen/aijspro/autojs/build/ApkBuilder.java:145-147}，
 * 内部只 {@code new FileInputStream(file)}），模板<b>只被读一遍、从不落第二份</b>；
 * {@link #openTemplateOrNull} 同样直接开组件目录里的那个文件。本类<b>没有</b>任何
 * {@code FileOutputStream}/拷贝代码（JVM 用例用源码钉盯着这条不变量）。
 *
 * <p><b>与宿主既有四档的关系</b>（宿主侧接线补丁，本类不改 {@code apps/app} —— 见交付说明）：
 * {@code ApkBuilderPluginHelper.openTemplateSelection:96-140} 的现有顺序是
 * {@code /sdcard/template.apk} → 宿主缓存 {@code files/apk-builder/<vc>/template.apk} →
 * 内置瘦身模板合成（写回同一缓存路径，{@code :270-327}）→ 反射调 APK 组件的 {@code ensureTemplate}。
 * 本类应插在**第二档之前**（{@code /sdcard} 手动覆盖优先级不动，方案 §4.3 风险①）：
 * <pre>
 * // ApkBuilderPluginHelper.java openTemplateSelection(Context, boolean)，manual 档之后插入：
 * File componentTemplate = ComponentApkBuildBridge.templateFileOrNull(context);
 * if (componentTemplate != null) {
 *     Log.i(TAG, "C-PKG: component template in place " + ComponentApkBuildBridge.describe(context));
 *     return new TemplateSelection(ApkTemplateInspector.inspect(componentTemplate, "component"),
 *             new FileInputStream(componentTemplate));
 * }
 * </pre>
 * 同时 {@code templateStatus:184-209} / {@code isTemplateAvailable:212-226} 也要认这一档，
 * 否则「组件可用但前三档都空」时会在 {@code PocPackaging.runBuild:416-419} 提前抛「模板未就绪」。
 *
 * <p><b>适用边界（照实写）</b>：本路径只覆盖「模板<b>在组件目录里</b>」这一形态
 * （组件包用 {@code --include-template} 打出来、{@code component.json} 的 {@code template.present=true}）。
 * task-151 的**默认发行形态是 present=false**（6,288 B 的组件包，只声明模板指纹），
 * 那种形态下 {@link #isTemplateAvailable} 返回 false、{@link #lastError()} 点名「模板不在组件目录」，
 * 宿主照旧走内置/缓存/sdcard 三档 —— 这是**设计意图**，不是失败。
 */
public final class ComponentApkBuildBridge {

    public static final String TAG = "ComponentApkBuildBridge";
    /** 与组件包的 {@code component.json} 的 {@code id} 一致（文件形态主键）。 */
    public static final String DEFAULT_APKBUILDER_ID = ComponentApkTemplate.DEFAULT_APKBUILDER_ID;
    /** 模板在组件目录里的约定相对路径（同 {@link ComponentApkTemplate#DEFAULT_TEMPLATE_RELATIVE}）。 */
    public static final String DEFAULT_TEMPLATE_RELATIVE = ComponentApkTemplate.DEFAULT_TEMPLATE_RELATIVE;

    /**
     * 宿主可能存在的 {@code ApkBuilder} 类，按优先级尝试（都有 {@code (File, File, String)} 构造）：
     * <ol>
     *   <li>{@code com.jdkshen.aijspro.autojs.build.ApkBuilder} —— 打包页/MCP/仪器测试实际在用的那个
     *       （{@code PocPackaging.java:13}、{@code ApkBuilderEncryptionTest.java:15}、{@code DshClientSamplePackagingTest.java:13}）；</li>
     *   <li>{@code com.stardust.autojs.apkbuilder.ApkBuilder} —— {@code third-party/ApkBuilder} 的原始实现
     *       （{@code ApkBuilder.java:25-33} 同样两个构造），打包版/换实现时兜底。</li>
     * </ol>
     */
    public static final String[] BUILDER_CLASS_CANDIDATES = {
            "com.jdkshen.aijspro.autojs.build.ApkBuilder",
            "com.stardust.autojs.apkbuilder.ApkBuilder"
    };

    private static volatile String sLastError = "";
    private static volatile String sLastUsed = "";

    static {
        ComponentRegistry.installAndroidSink();
    }

    private ComponentApkBuildBridge() { }

    // ------------------------------------------------------------------ 取数路径（打包链路接入点）

    public static boolean isInstalled(Context host) {
        return isInstalled(host, DEFAULT_APKBUILDER_ID);
    }

    /** 文件形态的 APK 打包组件是否已安装且 active 可用（**不**要求模板就在组件目录里）。 */
    public static boolean isInstalled(Context host, String id) {
        try {
            return resolve(host, id).installed;
        } catch (Throwable error) {
            return false;
        }
    }

    public static boolean isTemplateAvailable(Context host) {
        return isTemplateAvailable(host, DEFAULT_APKBUILDER_ID);
    }

    /**
     * 打包链路真正要问的那个问题：**能不能直接从组件目录取模板**。
     *
     * <p>{@code true} ⇒ 调用方用 {@link #templateFileOrNull}/{@link #openTemplateOrNull} 原地读；
     * {@code false} ⇒ 回落宿主原链路（顺序不变），失败原因见 {@link #lastError()}。
     */
    public static boolean isTemplateAvailable(Context host, String id) {
        ComponentApkTemplate.Resolution resolution = resolve(host, id);
        if (resolution.shouldUseComponent()) {
            sLastError = "";
            return true;
        }
        sLastError = resolution.reason;
        return false;
    }

    public static File templateFileOrNull(Context host) {
        return templateFileOrNull(host, DEFAULT_APKBUILDER_ID);
    }

    /**
     * 组件目录里的模板<b>绝对路径</b>（原地读，不复制）；不可用时 null 并记录 {@link #lastError()}。
     *
     * <p>调用方通常直接 {@code new ApkBuilder(file, outApk, workspace)} 或
     * {@code new FileInputStream(file)} —— 78 MB 只被读一遍。
     */
    public static File templateFileOrNull(Context host, String id) {
        ComponentApkTemplate.Resolution resolution = resolve(host, id);
        if (!resolution.installed) {
            sLastError = resolution.reason;
            return null;
        }
        if (!resolution.usable) {
            sLastError = resolution.reason;
            ComponentLog.i(TAG, "文件形态组件在但模板不可原地用（回落宿主原链路）：" + resolution.summary());
            return null;
        }
        sLastUsed = resolution.id + "@" + resolution.version;
        sLastError = "";
        ComponentLog.i(TAG, "template in place from file-form component: " + resolution.summary());
        return resolution.templateFile;
    }

    public static InputStream openTemplateOrNull(Context host) {
        return openTemplateOrNull(host, DEFAULT_APKBUILDER_ID);
    }

    /**
     * 以一个<b>新的</b> {@code FileInputStream} 打开组件目录里的模板；不可用/打不开时 null（永不抛）。
     *
     * <p>与 {@link #templateFileOrNull} 的区别只是「谁负责关」：这里返回的流由调用方关闭
     * （与宿主既有的 {@code ApkBuilderPluginHelper.openTemplateApk} 交出的 InputStream 同一责任）。
     */
    public static InputStream openTemplateOrNull(Context host, String id) {
        File template = templateFileOrNull(host, id);
        if (template == null) {
            return null;
        }
        try {
            return new FileInputStream(template);
        } catch (Throwable error) {
            sLastError = "[APKBUILD_TEMPLATE_OPEN_FAILED] 打开模板失败：" + template.getAbsolutePath() + " : " + error;
            ComponentLog.w(TAG, "打开组件模板失败（回落宿主原链路）：" + sLastError, error);
            return null;
        }
    }

    /** 组件目录里的模板字节数；不可用时 -1（不读文件内容，只 {@code length()}）。 */
    public static long templateBytes(Context host, String id) {
        ComponentApkTemplate.Resolution resolution = resolve(host, id);
        return resolution.usable ? resolution.bytes : -1L;
    }

    /**
     * 上一次「为什么没走文件形态组件」的原因（{@code ""} = 没有失败）。
     *
     * <p>口径（照实写，别误读）：这个字段**不是异常栈**，而是给日志/诊断用的一句解释 ——
     * 「组件没装」也会落一条 {@code [COMPONENT_NOT_INSTALLED] 组件未安装（…active 路径…）}，
     * 那**不是错误**（默认发行形态就没有模板，属设计意图）。宿主回落原链路时把这一行打出来，不静默。
     */
    public static String lastError() {
        return sLastError;
    }

    /** 上一次成功用的是哪个组件版本/哪个 ApkBuilder 类（诊断用）。 */
    public static String lastUsed() {
        return sLastUsed;
    }

    public static ComponentApkTemplate.Resolution resolve(Context host) {
        return resolve(host, DEFAULT_APKBUILDER_ID);
    }

    /** 一次判定的全部事实（{@link ComponentApkTemplate.Resolution}），<b>永不抛</b>。 */
    public static ComponentApkTemplate.Resolution resolve(Context host, String id) {
        String effectiveId = (id == null || id.trim().isEmpty()) ? DEFAULT_APKBUILDER_ID : id.trim();
        if (host == null) {
            return ComponentApkTemplate.resolve(null, effectiveId);
        }
        try {
            return ComponentApkTemplate.resolve(ComponentRegistry.root(host), effectiveId);
        } catch (Throwable error) {
            ComponentLog.w(TAG, "解析文件形态打包组件失败（回落宿主原链路）：" + error, error);
            return ComponentApkTemplate.resolve(null, effectiveId);
        }
    }

    // ------------------------------------------------------------------ 建 builder（永不抛）

    /**
     * 用组件里的模板建一个宿主 {@code ApkBuilder}；任何一步失败返回 null 并记录原因（**永不抛**）。
     *
     * <p>两个参数是必须的（{@code ApkBuilder(File, File, String)} 的构造形状）：
     *
     * @param outApk        产物 APK 路径
     * @param workspacePath 打包工作区（宿主侧的 {@code cacheDir/glass-build/<jobId>} 之类）
     * @return {@code ApkBuilder} 实例；失败 null ⇒ 调用方回落 {@code ApkBuilderPluginHelper.openTemplateApk}
     */
    public static Object createBuilderOrNull(Context host, File outApk, String workspacePath) {
        try {
            return createBuilder(host, outApk, workspacePath);
        } catch (ComponentException error) {
            sLastError = error.describe();
            ComponentLog.w(TAG, "文件形态组件建 ApkBuilder 失败，回落宿主原取模板链路：" + error.describe());
            return null;
        } catch (Throwable error) {
            sLastError = "[APKBUILD_COMPONENT_FAILED] " + error;
            ComponentLog.w(TAG, "文件形态组件建 ApkBuilder 失败，回落宿主原取模板链路：" + error, error);
            return null;
        }
    }

    /** {@link #createBuilderOrNull(Context, File, String)} 的工作区是 {@code File} 的版本。 */
    public static Object createBuilderOrNull(Context host, File outApk, File workspaceDir) {
        return createBuilderOrNull(host, outApk, workspaceDir == null ? null : workspaceDir.getPath());
    }

    /**
     * {@link #createBuilderOrNull} 的会抛版本（诊断/测试用）：失败点名抛 {@link ComponentException}。
     *
     * <p>注意生命周期：返回的 builder 内部已经打开了模板的文件流
     * （{@code ApkBuilder(File,…)} → {@code new FileInputStream(file)}），调用方要么走完 build/sign，
     * 要么丢弃 —— 与宿主既有 {@code openTemplateApk} 交出的 InputStream 同一责任。
     */
    public static Object createBuilder(Context host, File outApk, String workspacePath) {
        if (host == null) {
            throw new ComponentException("APKBUILD_HOST_MISSING", DEFAULT_APKBUILDER_ID, null,
                    "建 ApkBuilder 需要宿主 Context");
        }
        if (outApk == null) {
            throw new ComponentException("APKBUILD_OUT_APK_MISSING", DEFAULT_APKBUILDER_ID, null,
                    "建 ApkBuilder 需要产物 APK 路径（outApk）");
        }
        if (workspacePath == null || workspacePath.trim().isEmpty()) {
            throw new ComponentException("APKBUILD_WORKSPACE_MISSING", DEFAULT_APKBUILDER_ID, null,
                    "建 ApkBuilder 需要打包工作区路径（ApkBuilder 的第三个构造参数）");
        }
        ComponentApkTemplate.Resolution resolution = resolve(host);
        if (!resolution.shouldUseComponent()) {
            throw new ComponentException("APKBUILD_TEMPLATE_UNAVAILABLE", resolution.id,
                    resolution.templateFile == null ? null : resolution.templateFile.getAbsolutePath(),
                    resolution.reason.isEmpty() ? "文件形态组件不可用" : resolution.reason);
        }
        File template = resolution.templateFile;
        StringBuilder tried = new StringBuilder();
        Throwable last = null;
        for (String className : BUILDER_CLASS_CANDIDATES) {
            Class<?> type;
            try {
                type = Class.forName(className);
            } catch (Throwable error) {
                last = error;
                continue;
            }
            if (tried.length() > 0) {
                tried.append(", ");
            }
            tried.append(className);
            try {
                Constructor<?> constructor = type.getConstructor(File.class, File.class, String.class);
                Object builder = constructor.newInstance(template, outApk, workspacePath);
                sLastUsed = resolution.id + "@" + resolution.version + "#" + className;
                sLastError = "";
                ComponentLog.i(TAG, "builder from file-form component template=" + template.getAbsolutePath()
                        + " bytes=" + resolution.bytes
                        + " out=" + outApk.getAbsolutePath()
                        + " workspace=" + workspacePath
                        + " class=" + className
                        + " component=" + sLastUsed);
                return builder;
            } catch (Throwable error) {
                last = error;
                ComponentLog.w(TAG, "用 " + className + "(File,File,String) 建 builder 失败：" + error, error);
            }
        }
        throw new ComponentException("APKBUILD_HOST_CLASS_MISSING", resolution.id, template.getAbsolutePath(),
                "宿主没有可用的 ApkBuilder(File,File,String)：候选=[" + tried + "]，最后错误=" + last
                        + "；可试：①确认打包页用的是 apps/app 的 ApkBuilder ②该类被裁剪/改名时更新 "
                        + "BUILDER_CLASS_CANDIDATES", last);
    }

    // ------------------------------------------------------------------ 诊断

    public static String describe(Context host) {
        return describe(host, DEFAULT_APKBUILDER_ID);
    }

    /**
     * 诊断 JSON：装上没、哪一版、模板在哪、能不能原地用、清单声明了什么、与宿主缓存通道的关系、
     * 上次失败原因（字段直接进 logcat，排障不用猜）。
     */
    public static String describe(Context host, String id) {
        String effectiveId = (id == null || id.trim().isEmpty()) ? DEFAULT_APKBUILDER_ID : id.trim();
        try {
            JSONObject json = new JSONObject(resolve(host, effectiveId).toJson());
            put(json, "source", ComponentApkTemplate.SOURCE_COMPONENT);
            put(json, "zeroCopy", true);
            put(json, "builderClassCandidates", new org.json.JSONArray(java.util.Arrays.asList(BUILDER_CLASS_CANDIDATES)));
            put(json, "lastError", sLastError);
            put(json, "lastUsed", sLastUsed);
            return json.toString();
        } catch (Throwable error) {
            return "{\"id\":\"" + effectiveId + "\",\"installed\":false,\"error\":\"describe failed: "
                    + error + "\"}";
        }
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value == null ? JSONObject.NULL : value);
        } catch (JSONException ignored) {
            // 诊断 JSON 的字段不该让整条路径失败
        }
    }
}
