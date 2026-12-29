package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.autojs.build.ApkBuilder;
import com.jdkshen.aijspro.autojs.build.ScriptBuildDependencies;
import com.stardust.autojs.components.ComponentAutoProvisioner;
import com.stardust.autojs.components.ComponentDescriptor;
import com.stardust.autojs.components.ComponentDownloader;
import com.stardust.autojs.components.ComponentPluginAliases;
import com.stardust.autojs.components.ComponentRegistry;
import com.jdkshen.aijspro.autojs.build.BuildFailureLog;
import com.jdkshen.aijspro.autojs.build.NativeApkCompiler;
import com.jdkshen.aijspro.autojs.build.sign.KeyStoreGenerator;
import com.jdkshen.aijspro.autojs.build.sign.SigningKey;
import com.jdkshen.aijspro.autojs.build.sign.SigningOptions;
import com.jdkshen.aijspro.build.ApkBuilderPluginHelper;
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.mcp.ApkInstallTracker;
import com.stardust.autojs.project.ProjectConfig;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.JavaScriptSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 玻璃打包页（Flutter \`ProjectPage\`）的桥后端：项目配置读写、后台打包任务、签名管理。
 *
 * <p>只负责「页面需要的 JSON + 真正调用 ApkBuilder」，不碰界面。打包在后台线程执行，
 * 状态按 2s 轮询（页面 \`projectBuildStatus\`），进程活着就继续。
 */
final class PocPackaging {

    private static final String TAG = "GlassFlutterPoc";
    private static final String PREF_PACKAGING = "flutter-packaging";
    private static final String PREF_ACTIVE_JOB = "active_job";
    private static final String KEY_ALIAS_PASSWORD = "aijspro.build.signing.aliasPassword.";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService BUILDS = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "glass-project-build"));
    private static final ExecutorService SHARE_IO = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "glass-apk-share"));
    private static final ApkShare SHARE = new ApkShare();
    private static final Map<String, Job> JOBS = Collections.synchronizedMap(new HashMap<>());
    private static final AtomicReference<String> ACTIVE = new AtomicReference<>();

    /** 打包模板自带的权限（与原生打包页 PermissionCatalog.TEMPLATE_DEFAULTS 一致）。 */
    private static final List<String> TEMPLATE_DEFAULTS = Arrays.asList(
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_EXTERNAL_STORAGE",
            "com.android.launcher.permission.INSTALL_SHORTCUT",
            "com.android.launcher.permission.UNINSTALL_SHORTCUT",
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.RECORD_AUDIO",
            "android.permission.READ_PHONE_STATE",
            "android.permission.VIBRATE",
            "android.permission.WAKE_LOCK",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.WRITE_SETTINGS",
            "android.permission.WRITE_SECURE_SETTINGS");
    private static final List<String> DEFAULT_REQUEST = Collections.singletonList(
            "android.permission.WRITE_EXTERNAL_STORAGE");
    private static final List<String> KNOWN_ABIS = Arrays.asList("arm64-v8a", "armeabi-v7a");

    private PocPackaging() {
    }

    // ---------------------------------------------------------------- 分发

    static Object execute(Activity activity, String method, JSONObject args) throws Exception {
        switch (method) {
            case "projectLoad":
                return load(activity, args.getString("path"));
            case "projectSave":
                return save(activity, args);
            case "projectBuild":
                return build(activity, args.getString("path"), args.optString("revision", ""),
                        args.optBoolean("compileSource", false), args.optString("releaseStage", "trial"),
                        args.has("web") ? args.getJSONObject("web") : null,
                        args.optString("buildRequestId", ""));
            case "projectBuildList":
                return listArtifacts(activity, projectDir(activity, args.getString("path")));
            case "projectBuildUpdate":
                return updateArtifact(activity, projectDir(activity, args.getString("path")), args);
            case "projectBuildStatus":
                return status(activity, args.getString("path"), args.optString("id", ""));
            case "projectSigningList":
                return signingList(activity);
            case "projectSigningAliases":
                return signingAliases(activity, args);
            case "projectSigningCreate":
                return signingCreate(activity, args);
            case "prepareSingleFile":
                return prepareSingleFile(activity, args.getString("path"));
            case "projectBuildInstall":
                return installArtifact(activity, args.getString("id"));
            case "projectBuildCancelInstall": {
                Job job = readJob(activity, projectDir(activity, args.getString("path")), args.getString("id"));
                String installationId = args.getString("installationId");
                if (job == null || !matchesInstall(job, ApkInstallTracker.status(activity, installationId))) {
                    throw new IOException("该安装请求不属于此构建");
                }
                return ApkInstallTracker.cancel(activity, installationId);
            }
            case "nativePackagingRequest":
                return nativePackagingRequest(activity);
            default:
                throw new UnsupportedOperationException("POC 尚未实现打包桥方法：" + method);
        }
    }

    // ------------------------------------------------------------ 项目加载

    private static Object load(Activity activity, String rawPath) throws Exception {
        File directory = projectDir(activity, rawPath);
        File configFile = new File(directory, ProjectConfig.CONFIG_FILE_NAME);
        NativeApkCompiler.Route nativeRoute = nativeRoute(directory, configFile);
        if (nativeRoute != null) {
            boolean gradle = nativeRoute == NativeApkCompiler.Route.GRADLE;
            return new JSONObject()
                    .put("path", directory.getPath())
                    .put("projectKind", "android")
                    .put("nativeBuildKind", gradle ? "gradle" : "java")
                    .put("name", directory.getName())
                    .put("revision", nativeRevision(directory, nativeRoute))
                    .put("buildToolsNote", gradle
                            ? "使用工程的 Gradle 配置与签名，需要可运行的 JDK 和 Android SDK。"
                            : "使用 Java 编译器、AAPT2 和 D8，需要配置相应工具链。");
        }
        JSONObject config;
        byte[] bytes;
        if (configFile.isFile()) {
            bytes = readAll(configFile);
            config = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } else {
            config = defaults(directory);
            if (!new File(directory, config.getString("main")).isFile()) {
                throw new IOException("未识别到可构建项目，请打开包含脚本入口或 Android 工程清单的目录");
            }
            bytes = config.toString(2).getBytes(StandardCharsets.UTF_8);
            writeFile(configFile, bytes);
        }
        normalize(config, directory);
        JSONObject loaded = new JSONObject()
                .put("path", directory.getPath())
                .put("projectKind", "script")
                .put("config", config)
                .put("revision", md5Bytes(bytes))
                .put("engine", projectEngine(directory, config))
                .put("scripts", new JSONArray())
                .put("installedPlugins", new JSONArray())
                .put("packaging", new JSONObject()
                        .put("shipped", new JSONArray(KNOWN_ABIS))
                        .put("template", new JSONArray(KNOWN_ABIS)));
        try {
            ScriptBuildDependencies analysis = ScriptBuildDependencies.analyze(directory, config.getString("main"));
            loaded.put("dependencies", analysis.summary()).put("scripts", analysis.entries());
        } catch (IOException invalidEntry) {
            // Keep configuration editable even when the current entry is missing.
            loaded.put("dependencyError", invalidEntry.getMessage());
        }
        JSONArray available = loaded.getJSONArray("installedPlugins");
        for (String id : ComponentPluginAliases.knownIds()) {
            ComponentDescriptor active = ComponentRegistry.activeOrNull(activity, id);
            available.put(new JSONObject().put("id", id).put("packageName", ComponentPluginAliases.packageForId(id))
                    .put("installed", active != null).put("version", active == null ? "" : active.version()));
        }
        JSONObject signingConfig = config.optJSONObject("signingConfig");
        String keystore = signingConfig == null ? "" : signingConfig.optString("keystore", "");
        boolean hasPassword = !keystore.isEmpty()
                && !Pref.getPrefString(SigningOptions.INSTANCE.passwordPrefKey(keystore), "").isEmpty();
        loaded.put("signing", new JSONObject().put("hasPassword", hasPassword));
        loaded.put("nativeBridge", detectNativeBridge(directory, config));
        return loaded;
    }

    /** task-117：扫描 libs/**.so、libs/*.jar、project.json features/plugins，命中第三方 native 桥时返回警告信息。 */
    private static JSONObject detectNativeBridge(File directory, JSONObject config) throws org.json.JSONException {
        try {
            JSONArray libs = new JSONArray();
            JSONArray jars = new JSONArray();
            JSONArray features = new JSONArray();
            File libsDir = new File(directory, "libs");
            File libDir = new File(directory, "lib");
            collectFiles(libsDir, libsDir, ".so", libs, 0);
            collectFiles(libsDir, libsDir, ".jar", jars, 0);
            collectFiles(libsDir, libsDir, ".dex", jars, 0);
            if (libDir.isDirectory()) {
                collectFiles(libDir, libDir, ".so", libs, 0);
                collectFiles(libDir, libDir, ".dex", jars, 0);
                collectFiles(libDir, libDir, ".jar", jars, 0);
            }
            JSONObject featureConfig = config.optJSONObject("features");
            if (featureConfig != null) {
                java.util.Iterator<String> keys = featureConfig.keys();
                while (keys.hasNext()) features.put(keys.next());
            }
            JSONObject pluginConfig = config.optJSONObject("plugins");
            if (pluginConfig != null) {
                java.util.Iterator<String> keys = pluginConfig.keys();
                while (keys.hasNext()) features.put("plugin:" + keys.next());
            }
            boolean detected = libs.length() > 0 || jars.length() > 0;
            if (!detected) {
                return new JSONObject().put("detected", false);
            }
            boolean imGui = false;
            for (int i = 0; i < libs.length() && !imGui; i++) {
                if (libs.optString(i).toLowerCase(Locale.ROOT).contains("imgui")) imGui = true;
            }
            for (int i = 0; i < jars.length() && !imGui; i++) {
                if (jars.optString(i).toLowerCase(Locale.ROOT).contains("imgui")) imGui = true;
            }
            String message = imGui
                    ? "检测到 ImGui 第三方 native 桥（libImGuiBridge.so 等），打包产物可能需 :script 运行时支持；如闪退请用内置 ImGui API 或 Pro 打包"
                    : "检测到第三方 native 库，打包产物可能需 :script 运行时支持；如闪退请用内置 ImGui API 或 Pro 打包";
            Log.i(TAG, "C-PKG: native-bridge project detected libs=" + libs
                    + " jars=" + jars + " features=" + features + " imGui=" + imGui);
            return new JSONObject().put("detected", true)
                    .put("imGui", imGui)
                    .put("libs", libs)
                    .put("jars", jars)
                    .put("features", features)
                    .put("message", message);
        } catch (Throwable error) {
            Log.w(TAG, "C-PKG: native-bridge detect failed", error);
            return new JSONObject().put("detected", false);
        }
    }

    private static void collectFiles(File baseDir, File dir, String suffix, JSONArray out, int depth) {
        if (dir == null || depth > 8 || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectFiles(baseDir, child, suffix, out, depth + 1);
            } else if (child.getName().toLowerCase(Locale.ROOT).endsWith(suffix)) {
                String path = child.getPath();
                String base = baseDir == null ? "" : baseDir.getPath();
                out.put(path.startsWith(base + File.separator) ? path.substring(base.length() + 1) : child.getName());
            }
        }
    }

    private static JSONObject defaults(File directory) throws Exception {
        String name = directory.getName();
        String packageName = "com.example.script" + (System.currentTimeMillis() / 1000L);
        JSONObject config = new JSONObject()
                .put("name", name)
                .put("packageName", packageName)
                .put("versionName", "1.0.0")
                .put("versionCode", 1)
                .put("main", "main.js")
                .put("encryptLevel", 0)
                .put("icon", "")
                .put("assets", new JSONArray())
                .put("useFeatures", new JSONArray())
                .put("abis", new JSONArray(KNOWN_ABIS))
                .put("features", new JSONObject())
                .put("plugins", new JSONObject())
                .put("optimization", optimization(false))
                .put("signingConfig", new JSONObject())
                .put("permissionConfig", new JSONObject()
                        .put("manifestPermissions", new JSONArray(TEMPLATE_DEFAULTS))
                        .put("requestListOnStartup", new JSONArray(DEFAULT_REQUEST)))
                .put("launchConfig", new JSONObject()
                        .put("displaySplash", true)
                        .put("hideLogs", false)
                        .put("logBridge", false)
                        .put("stableMode", false)
                        .put("splashText", "AI.js Pro"));
        String main = null;
        File[] children = directory.listFiles();
        if (children != null) {
            Arrays.sort(children);
            for (File child : children) {
                if (child.isFile() && ScriptBuildDependencies.script(child.getName())) {
                    main = child.getName();
                    break;
                }
            }
        }
        if (new File(directory, "main.js").isFile()) main = "main.js";
        if (main != null) {
            config.put("main", main).put("name", main.substring(0, main.lastIndexOf('.')));
        }
        return config;
    }

    private static JSONObject optimization(boolean value) throws Exception {
        return new JSONObject()
                .put("unusedResources", value)
                .put("removeOpenCv", false)
                .put("removeAccessibilityService", false)
                .put("obfuscateComponents", false);
    }

    private static void normalize(JSONObject config, File directory) throws Exception {
        if (!config.has("name")) config.put("name", directory.getName());
        if (!config.has("packageName")) config.put("packageName", "com.example.script" + (System.currentTimeMillis() / 1000L));
        if (!config.has("versionName")) config.put("versionName", "1.0.0");
        if (!config.has("versionCode")) config.put("versionCode", 1);
        if (!config.has("main")) config.put("main", "main.js");
        if (!config.has("encryptLevel")) config.put("encryptLevel", 0);
        if (!config.has("icon")) config.put("icon", "");
        if (!config.has("assets")) config.put("assets", new JSONArray());
        if (!config.has("useFeatures")) config.put("useFeatures", new JSONArray());
        if (!config.has("abis")) config.put("abis", new JSONArray(KNOWN_ABIS));
        if (!config.has("features")) config.put("features", new JSONObject());
        if (!config.has("plugins")) config.put("plugins", new JSONObject());
        if (!config.has("optimization")) config.put("optimization", optimization(false));
        if (!config.has("signingConfig")) config.put("signingConfig", new JSONObject());
        if (!config.has("permissionConfig")) {
            config.put("permissionConfig", new JSONObject()
                    .put("manifestPermissions", new JSONArray(TEMPLATE_DEFAULTS))
                    .put("requestListOnStartup", new JSONArray(DEFAULT_REQUEST)));
        }
        if (!config.has("launchConfig")) {
            config.put("launchConfig", new JSONObject()
                    .put("displaySplash", true).put("hideLogs", false).put("logBridge", false)
                    .put("stableMode", false).put("splashText", "AI.js Pro"));
        }
    }

    // ------------------------------------------------------------ 项目保存

    private static Object save(Activity activity, JSONObject args) throws Exception {
        File directory = projectDir(activity, args.getString("path"));
        if (nativeRoute(directory, new File(directory, ProjectConfig.CONFIG_FILE_NAME)) != null) {
            throw new IOException("原生 Android 工程使用自己的 Manifest 和构建配置");
        }
        File configFile = new File(directory, ProjectConfig.CONFIG_FILE_NAME);
        String expectedRevision = args.optString("revision", "");
        ProjectConfigStore.update(configFile, expectedRevision, previous -> {
            JSONObject incoming = args.optJSONObject("value");
            if (incoming == null) {
                throw new IOException("没有收到项目配置");
            }
            JSONObject merged = ProjectConfigPatch.merge(previous, incoming);
            JSONObject signing = merged.optJSONObject("signingConfig");

            JSONObject signingPatch = args.optJSONObject("signing");
            if (signingPatch != null) {
                String keystore = signing == null ? "" : signing.optString("keystore", "");
                if (signingPatch.optBoolean("clear", false)) {
                    if (!keystore.isEmpty()) {
                        Pref.setPrefString(SigningOptions.INSTANCE.passwordPrefKey(keystore), "");
                        Pref.setPrefString(KEY_ALIAS_PASSWORD + keystore, "");
                    }
                } else {
                    if (!keystore.isEmpty() && signingPatch.has("password")
                            && !signingPatch.optString("password", "").isEmpty()) {
                        Pref.setPrefString(SigningOptions.INSTANCE.passwordPrefKey(keystore),
                                signingPatch.optString("password"));
                    }
                    if (!keystore.isEmpty() && signingPatch.has("aliasPassword")
                            && !signingPatch.optString("aliasPassword", "").isEmpty()) {
                        Pref.setPrefString(KEY_ALIAS_PASSWORD + keystore,
                                signingPatch.optString("aliasPassword"));
                    }
                }
            }
            normalize(merged, directory);
            return merged;
        });
        return load(activity, directory.getPath());
    }

    // ------------------------------------------------------------ 打包任务

    private static Object build(Activity activity, String rawPath, String revision,
                                boolean compileSource, String releaseStage, JSONObject web,
                                String requestId) throws Exception {
        if (!"trial".equals(releaseStage) && !"final".equals(releaseStage)) {
            throw new IOException("请选择试包或正式包");
        }
        File directory = projectDir(activity, rawPath);
        File configFile = new File(directory, ProjectConfig.CONFIG_FILE_NAME);
        NativeApkCompiler.Route nativeRoute = web == null ? nativeRoute(directory, configFile)
                : NativeApkCompiler.Route.ANDROID_JAVA;
        JSONObject config = null;
        String currentRevision;
        if (web != null) {
            currentRevision = "";
            config = web;
        } else if (nativeRoute != null) {
            currentRevision = nativeRevision(directory, nativeRoute);
        } else {
            if (!configFile.isFile()) throw new IOException("脚本项目缺少 project.json，请先打开项目配置");
            byte[] bytes = readAll(configFile);
            currentRevision = md5Bytes(bytes);
            config = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        }
        if (!revision.isEmpty() && !revision.equals(currentRevision)) {
            throw new IOException("项目配置已变化，请刷新后重新构建");
        }
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Job job = new Job(id, directory.getPath());
        job.buildRequestId = requestId;
        job.releaseStage = releaseStage;
        job.projectKind = web != null ? "web" : nativeRoute == null ? "script" : "android";
        synchronized (ACTIVE) {
            if (!ACTIVE.compareAndSet(null, id)) {
                throw new IOException("已有构建任务在运行，请等待完成");
            }
            JOBS.put(id, job);
        }
        job.start();
        JSONObject snapshot = config;
        BUILDS.execute(() -> runBuild(activity.getApplicationContext(), job, directory,
                snapshot, nativeRoute, compileSource));
        return job.json();
    }

    private static void runBuild(android.content.Context context, Job job, File directory,
                                 JSONObject config, NativeApkCompiler.Route nativeRoute,
                                 boolean compileSource) {
        File temporary = new File(context.getCacheDir(), "glass-build/" + job.id);
        File candidate = null;
        try {
            job.stage("starting");
            job.event("开始构建：" + directory.getName());
            if ("web".equals(job.projectKind)) {
                File project = new File(temporary, "web");
                try (InputStream template = context.getAssets().open("web-panel/WebPanelActivity.java.txt")) {
                    WebPanelProject.prepare(directory, project, template, config.getString("packageName"),
                            config.getString("name"), config.getInt("versionCode"),
                            config.optString("file", ""), config.optString("url", ""));
                }
                job.event("已生成独立网页工程，使用系统 WebView");
                runNativeBuild(context, job, project, new File(temporary, "compile"), nativeRoute);
                return;
            }
            if (nativeRoute != null) {
                runNativeBuild(context, job, directory, temporary, nativeRoute);
                return;
            }
            ProjectConfig projectConfig = ProjectConfig.fromJson(config.toString());
            if (projectConfig == null) {
                throw new IOException("project.json 无法解析");
            }
            ApkBuilder.AppConfig appConfig = ApkBuilder.AppConfig.fromProjectConfig(
                    directory.getPath(), projectConfig);
            appConfig.setCompileSource(compileSource);
            JSONArray ignored = config.optJSONArray("ignoredDirs");
            if (ignored != null) {
                for (int i = 0; i < ignored.length(); i++) {
                    String relative = ignored.getString(i);
                    File excluded = new File(directory, relative).getCanonicalFile();
                    if (new File(relative).isAbsolute() || !excluded.getPath().startsWith(directory.getPath() + File.separator)
                            || excluded.getName().equals(ProjectConfig.CONFIG_FILE_NAME)) {
                        throw new IOException("ignoredDirs 必须是项目内相对路径：" + relative);
                    }
                    appConfig.ignoreDir(excluded);
                }
            }
            JSONObject optimization = config.optJSONObject("optimization");
            if (optimization != null) {
                appConfig.setIncludeAccessibility(!optimization.optBoolean("removeAccessibilityService", false));
            }
            appConfig.setShowSplash(config.optJSONObject("launchConfig") == null
                    || config.optJSONObject("launchConfig").optBoolean("displaySplash", true));
            // task-106：权限三态（对齐 Pro）—— null=保留模板默认、空数组=全删、列表=精确替换。
            JSONObject permissionConfig = config.optJSONObject("permissionConfig");
            JSONArray manifestArray = permissionConfig == null
                    ? null : permissionConfig.optJSONArray("manifestPermissions");
            boolean permissionDefaults = manifestArray == null;
            List<String> manifest = new ArrayList<>();
            if (permissionDefaults) {
                manifest.addAll(TEMPLATE_DEFAULTS);
            } else {
                for (int i = 0; i < manifestArray.length(); i++) manifest.add(manifestArray.optString(i));
            }
            List<String> add = new ArrayList<>(manifest);
            add.removeAll(TEMPLATE_DEFAULTS);
            List<String> remove = new ArrayList<>(TEMPLATE_DEFAULTS);
            remove.removeAll(manifest);
            appConfig.setPermissionsToAdd(add);
            appConfig.setPermissionsToRemove(remove);
            Log.i(TAG, "C-PKG: permissions mode="
                    + (permissionDefaults ? "default" : (manifest.isEmpty() ? "empty" : "list"))
                    + " declared=" + manifest.size() + " add=" + add.size() + " remove=" + remove.size());
            JSONArray request = ProjectConfigPatch.startupPermissions(config);
            List<String> requestList = new ArrayList<>();
            if (request != null) {
                for (int i = 0; i < request.length(); i++) requestList.add(request.optString(i));
            }
            if (request == null && permissionDefaults) requestList.addAll(DEFAULT_REQUEST);
            appConfig.setRequestPermissions(requestList);
            applySigning(context, config, appConfig);

            // task-106：输出目录与 Pro 对齐：/sdcard/脚本/APK输出
            File outputDir = outputDirectory();
            String appName = config.optString("name", directory.getName());
            String versionName = config.optString("versionName", "1.0.0");
            File outApk = outputFile(outputDir, appName, versionName, job.id);
            candidate = new File(outputDir, "." + job.id + ".apk");
            if (!temporary.isDirectory() && !temporary.mkdirs()) {
                throw new IOException("无法创建临时目录");
            }
            job.event("输出：" + outApk.getPath());
            job.event("检查打包模板，首次使用时自动下载");
            ApkBuilder builder;
            // Fingerprint and consume the very same selection. Do not let a stale cache
            // describe a different template, or download a component for native projects.
            try (ApkBuilderPluginHelper.TemplateSelection selection =
                         ApkBuilderPluginHelper.openTemplateSelection(context)) {
                ApkBuilderPluginHelper.TemplateStatus templateStatus = selection.status;
                job.templateSource(templateStatus.source);
                job.templateDetail(templateStatus.detail);
                job.templateMetrics(selection.info.sizeBytes, selection.info.sha256);
                job.templateVersion = selection.componentVersion;
                job.hostVersionName = com.jdkshen.aijspro.BuildConfig.VERSION_NAME;
                android.content.pm.PackageInfo runtime = context.getPackageManager().getPackageArchiveInfo(
                        selection.info.path, 0);
                if (runtime != null && runtime.versionName != null) job.runtimeVersion = runtime.versionName;
                job.event(templateStatus.detail);
                Log.i(TAG, "C-PKG: output=" + outApk.getAbsolutePath()
                        + " template=" + templateStatus.source + " templateSize=" + selection.info.sizeBytes
                        + " project=" + directory.getPath());
                builder = new ApkBuilder(selection.input, candidate, temporary.getPath());
                // task-106：resources.arsc 包名重写（与清单包名一致）。
                builder.setArscPackageName(config.optString("packageName", ""));
                Log.i(TAG, "C-PKG: arsc package=" + config.optString("packageName", ""));
                builder.setProgressCallback(new ApkBuilder.ProgressCallback() {
                    @Override
                    public void onPrepare(ApkBuilder ignored) {
                        job.stage("prepare");
                        job.event("准备打包工作区");
                    }

                    @Override
                    public void onBuild(ApkBuilder ignored) {
                        job.stage(compileSource ? "check" : "package");
                        job.event(compileSource ? "检查项目与入口" : "生成 APK");
                    }

                    @Override
                    public void onDependencies(JSONObject summary, java.util.Set<String> ids) throws IOException {
                        job.event("入口依赖 · " + summary.optInt("scriptCount") + " 个脚本 · "
                                + summary.optInt("resourceCount") + " 个资源 · " + ids.size() + " 个组件");
                        JSONObject runtime = summary.optJSONObject("runtime");
                        if (runtime != null) job.event(runtime.optString("description"));
                        for (String id : ids) {
                            if (!ComponentPluginAliases.isKnownId(id)) continue;
                            ComponentDescriptor active = ComponentRegistry.activeOrNull(context, id);
                            if (active != null) {
                                job.event("使用本地组件 " + id + " " + active.version());
                                continue;
                            }
                            job.event("从组件目录下载 " + id);
                            ComponentDownloader.Result result = ComponentDownloader.downloadFromCatalog(context,
                                    ComponentAutoProvisioner.catalogUrl(context), id,
                                    com.jdkshen.aijspro.BuildConfig.VERSION_CODE, null);
                            if (!result.ok) throw new IOException("组件 " + id + " 下载失败：" + result.message
                                    + "。请到组件页安装后重试。");
                        }
                    }

                    @Override
                    public void onCompile(ApkBuilder ignored, String engine) {
                        boolean node = "nodejs".equals(engine);
                        job.stage(node ? "check" : "compile");
                        job.event((node ? "校验 " : "编译 ") + engine + " 项目入口");
                    }

                    @Override
                    public void onSign(ApkBuilder ignored) {
                        job.stage("sign");
                        job.event("签名 APK");
                    }

                    @Override
                    public void onClean(ApkBuilder ignored) {
                        job.stage("clean");
                        job.event("清理工作区");
                    }
                });
                builder.prepare();
            }
            builder.withConfig(appConfig).build();
            job.stage("zip");
            job.event("压缩 APK");
            Log.i(TAG, "C-PKG: progress stage=zip");
            builder.sign().cleanWorkspace();
            job.stage("verify");
            // task-111：**必须先收 warnings 再置 success** —— 否则 job.success() 已经把 status=success 暴露出去，
            // 而 warnings 要等到下一行才写，轮询 projectBuildStatus 会正好落在「success + warnings=[]」的窗口里
            // （K40 dev-1467 实测就是这个窗口：size 已经有了、warnings 还是空数组）。
            // 数据源优先结构化报告（task-110），报告里没有该键时**回退到打包器的实时列表**（双保险）。
            try {
                List<String> warningList = new ArrayList<>();
                org.json.JSONObject report = builder.getPackagingReport();
                job.packagingReport = report;
                if (report != null) job.entryEngine = report.optString("entryEngine", "");
                if (report != null) job.scriptBuild = report.optJSONObject("scriptBuild");
                if (job.scriptBuild != null && "rhino-class-limit".equals(job.scriptBuild.optString("fallbackReason"))) {
                    job.event("Rhino 入口超过字节码限制，已改用 AES-GCM 加密源码，运行时由 Rhino 解释执行");
                }
                org.json.JSONArray warningArray = report == null ? null : report.optJSONArray("packagingWarnings");
                if (warningArray != null) {
                    for (int i = 0; i < warningArray.length(); i++) warningList.add(warningArray.optString(i));
                }
                if (warningList.isEmpty()) {
                    warningList.addAll(builder.getPackagingWarnings());
                }
                job.warnings(warningList);
            } catch (Throwable error) {
                // 不再静默：读取失败也要在页面上说明（而不是显示成「没有提示」）
                job.warnings(java.util.Collections.singletonList(
                        "打包提示读取失败：" + error.getClass().getSimpleName()));
            }
            int protection = job.scriptBuild == null ? config.optInt("encryptLevel", 0)
                    : job.scriptBuild.optInt("encryptLevel", config.optInt("encryptLevel", 0));
            job.expectedCertificate = builder.getSignatureFingerprint();
            publishArtifact(context, job, candidate, outApk,
                    config.optString("packageName", ""), protection);
            Log.i(TAG, "C-PKG: progress stage=success");
        } catch (Throwable error) {
            job.failure(BuildFailureLog.describe(error));
            Log.e(TAG, "C-PKG: build failed reason=" + job.error + "\n"
                    + Job.redact(Log.getStackTraceString(error)));
        } finally {
            job.persist(context);
            ACTIVE.compareAndSet(job.id, null);
            if (candidate != null && candidate.isFile()) candidate.delete();
            deleteTree(temporary);
        }
    }

    private static void runNativeBuild(android.content.Context context, Job job, File directory,
                                       File temporary, NativeApkCompiler.Route route) throws Exception {
        File outputDir = outputDirectory();
        File candidate = new File(outputDir, "." + job.id + ".apk");
        try {
            job.stage("compile");
            job.event(route == NativeApkCompiler.Route.GRADLE ? "编译 Gradle Android 工程" : "编译 Android Java 工程");
            NativeApkCompiler.build(context, directory, temporary, candidate, job::event);
            job.stage("verify");
            android.content.pm.PackageInfo info = verifiedPackage(context, candidate, "");
            String version = info.versionName == null || info.versionName.isEmpty()
                    ? Integer.toString(info.versionCode) : info.versionName;
            File output = outputFile(outputDir, info.packageName, version, job.id);
            commitArtifact(job, candidate, output, info, 0);
        } finally {
            if (candidate.isFile()) candidate.delete();
        }
    }

    private static File outputDirectory() throws IOException {
        File directory = new File(Pref.getScriptDirPath(), "APK输出").getCanonicalFile();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("无法创建 APK 输出目录：" + directory);
        }
        return directory;
    }

    private static File outputFile(File directory, String appName, String version, String id) throws IOException {
        File file = new File(directory, appName + "_v" + version + "_" + id + ".apk").getCanonicalFile();
        if (!directory.equals(file.getParentFile())) {
            throw new IOException("应用名称或版本名称不能包含输出目录");
        }
        return file;
    }

    private static android.content.pm.PackageInfo verifiedPackage(android.content.Context context,
                                                                  File apk, String expectedPackage)
            throws IOException {
        if (!apk.isFile() || apk.length() <= 0) throw new IOException("没有生成 APK");
        android.content.pm.PackageInfo info = context.getPackageManager().getPackageArchiveInfo(
                apk.getPath(), android.content.pm.PackageManager.GET_SIGNATURES);
        if (info == null) throw new IOException("无法解析生成的 APK");
        if (info.signatures == null || info.signatures.length == 0) throw new IOException("生成的 APK 没有有效签名");
        if (!expectedPackage.isEmpty() && !expectedPackage.equals(info.packageName)) {
            throw new IOException("生成的 APK 包名与项目配置不一致：" + info.packageName);
        }
        return info;
    }

    private static void publishArtifact(android.content.Context context, Job job, File candidate,
                                        File output, String expectedPackage, int protection) throws Exception {
        commitArtifact(job, candidate, output, verifiedPackage(context, candidate, expectedPackage), protection);
    }

    private static void commitArtifact(Job job, File candidate, File output,
                                       android.content.pm.PackageInfo info, int protection) throws Exception {
        String digest = sha256(candidate);
        JSONArray architectures = producedAbis(candidate);
        if (output.exists()) throw new IOException("该构建的 APK 已存在，请重新构建");
        job.versionName = info.versionName == null ? "" : info.versionName;
        job.certificateSha256 = hexDigest(MessageDigest.getInstance("SHA-256")
                .digest(info.signatures[0].toByteArray()));
        checkCertificate(job.expectedCertificate, job.certificateSha256);
        try {
            // Same-directory rename publishes the verified file and preserves the previous APK on failure.
            android.system.Os.rename(candidate.getPath(), output.getPath());
        } catch (android.system.ErrnoException error) {
            throw new IOException("无法保存已校验的 APK：" + output.getName(), error);
        }
        job.success(output, digest, info.versionCode, protection, info.packageName, architectures);
    }

    private static NativeApkCompiler.Route nativeRoute(File directory, File scriptConfig) throws Exception {
        NativeApkCompiler.Route route = NativeApkCompiler.detect(directory);
        if (route == null || !scriptConfig.isFile()) return route;
        try {
            JSONObject config = new JSONObject(new String(readAll(scriptConfig), StandardCharsets.UTF_8));
            File entry = new File(directory, config.optString("main", "main.js")).getCanonicalFile();
            String name = entry.getName().toLowerCase(Locale.ROOT);
            boolean script = name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".cjs");
            if (script && entry.getPath().startsWith(directory.getPath() + File.separator) && entry.isFile()) {
                return null;
            }
        } catch (org.json.JSONException ignored) {
            // Recognized Android projects can contain unrelated project.json metadata.
        }
        return route;
    }

    private static String nativeRevision(File directory, NativeApkCompiler.Route route) throws Exception {
        StringBuilder content = new StringBuilder(route.name());
        for (String relative : Arrays.asList("AndroidManifest.xml", "src/main/AndroidManifest.xml",
                "app/src/main/AndroidManifest.xml", "build.gradle", "build.gradle.kts", "settings.gradle",
                "settings.gradle.kts", "app/build.gradle", "app/build.gradle.kts", "gradle.properties",
                "gradle/wrapper/gradle-wrapper.properties", "local.properties")) {
            File descriptor = new File(directory, relative).getCanonicalFile();
            if (descriptor.isFile() && descriptor.getPath().startsWith(directory.getPath() + File.separator)) {
                content.append('\n').append(relative).append(':').append(sha256(descriptor));
            }
        }
        return md5Bytes(content.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void applySigning(android.content.Context context, JSONObject config,
                                     ApkBuilder.AppConfig appConfig) throws Exception {
        JSONObject signingConfig = config.optJSONObject("signingConfig");
        String keystore = signingConfig == null ? "" : signingConfig.optString("keystore", "");
        if (keystore.isEmpty()) {
            return;
        }
        File file = new File(keystore);
        if (!file.isFile()) {
            throw new IOException("签名文件不存在：" + keystore);
        }
        String alias = signingConfig.optString("alias", "");
        List<String> candidates = new ArrayList<>();
        String typed = Pref.getPrefString(SigningOptions.INSTANCE.passwordPrefKey(keystore), "");
        if (!typed.isEmpty()) candidates.add(typed);
        candidates.addAll(SigningOptions.INSTANCE.recordedPasswords(file));
        if (candidates.isEmpty()) {
            throw new IOException("没有记录签名口令，请重新选择签名");
        }
        String aliasPassword = Pref.getPrefString(KEY_ALIAS_PASSWORD + keystore, "");
        SigningKey key = null;
        Exception failure = null;
        for (String password : candidates) {
            try {
                key = SigningKey.load(file, null, password.toCharArray(),
                        alias.isEmpty() ? null : alias,
                        (aliasPassword.isEmpty() ? password : aliasPassword).toCharArray());
                break;
            } catch (Exception error) {
                failure = error;
            }
        }
        if (key == null) {
            throw new IOException("签名文件口令不可用：" + (failure == null ? "" : failure.getMessage()));
        }
        appConfig.setSigner(SigningOptions.INSTANCE.signerFor(
                SigningOptions.MODE_EXISTING, key, alias));
        String fingerprint = key.getCertificateFingerprint();
        if (fingerprint != null && !fingerprint.isEmpty()) {
            appConfig.setSigningCertificateFingerprint(fingerprint);
        }
    }

    private static List<String> permissionsOf(JSONObject config) {
        JSONObject permissionConfig = config.optJSONObject("permissionConfig");
        JSONArray array = permissionConfig == null ? null
                : permissionConfig.optJSONArray("manifestPermissions");
        List<String> result = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) result.add(array.optString(i));
        }
        if (result.isEmpty()) result.addAll(TEMPLATE_DEFAULTS);
        return result;
    }

    static String projectEngine(JSONObject config) {
        String explicit = config.optString("engine", "").trim();
        if (!explicit.isEmpty()) return explicit;
        return "node".equals(config.optString("type")) ? "node" : "rhino";
    }

    // 预判、IDE 运行、定时及 Intent 使用同一套工程入口/引擎规则。
    static String preferredEngine(File directory, JSONObject config, File entryFile) {
        return PocProjectEntry.preferredEngine(directory, config, entryFile);
    }

    static String preferredEngine(JSONObject config, String relativeEntry) {
        return PocProjectEntry.preferredEngine(config, relativeEntry);
    }

    static String entryKey(File root, String configuredMain) {
        return PocProjectEntry.entryKey(root, configuredMain);
    }

    static String preferredEngineForScript(File file) {
        PocProjectEntry entry = PocProjectEntry.find(file);
        return entry == null ? null : entry.preferredEngine;
    }

    static String projectEngine(File directory, JSONObject config) {
        String main = PocProjectEntry.configuredMain(config);
        String key = entryKey(directory, main);
        if (key == null || key.isEmpty()) return "";
        try {
            File root = directory.getCanonicalFile();
            File file = new File(root, key).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator)
                    || !file.isFile() || file.length() > 1024L * 1024L) return "";
            JavaScriptFileSource source = new JavaScriptFileSource(file);
            String preferred = preferredEngine(config, key);
            if (!preferred.isEmpty()) source.setPreferredEngine(preferred);
            switch (source.getEngineName()) {
                case JavaScriptSource.ENGINE_NODE24:
                    return "nodejs";
                case JavaScriptSource.ENGINE_QUICKJS:
                    return "quickjs";
                default:
                    return "rhino";
            }
        } catch (IOException | RuntimeException ignored) {
            // The job resolves the engine again from its staged entry and reports build errors.
            return "";
        }
    }

    /** Artifact facts must reflect the APK, including builds where a requested ABI was unavailable. */
    static JSONArray producedAbis(File apk) throws IOException {
        java.util.Set<String> abis = new java.util.LinkedHashSet<>();
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(apk)) {
            Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String[] path = entry.getName().split("/");
                if (!entry.isDirectory() && path.length == 3 && "lib".equals(path[0])
                        && path[2].endsWith(".so")) abis.add(path[1]);
            }
        }
        return new JSONArray(abis);
    }

    private static Object status(Activity activity, String rawPath, String id) throws Exception {
        File directory = projectDir(activity, rawPath);
        if (!id.isEmpty()) {
            Job job = JOBS.get(id);
            if (job != null && job.path.equals(directory.getPath())) {
                return jobStatus(activity, job);
            }
            Job persisted = readJob(activity, directory, id);
            if (persisted != null) {
                JOBS.put(id, persisted);
                return jobStatus(activity, persisted);
            }
            throw new IOException("找不到打包任务：" + id);
        }
        String active = ACTIVE.get();
        if (active != null) {
            Job job = JOBS.get(active);
            if (job != null && job.path.equals(directory.getPath())) {
                return jobStatus(activity, job);
            }
        }
        Job latest = latestJob(activity, directory);
        if (latest == null) return JSONObject.NULL;
        JOBS.put(latest.id, latest);
        return jobStatus(activity, latest);
    }

    private static boolean matchesInstall(Job job, JSONObject row) {
        return job.apk != null && job.apk.getAbsolutePath().equals(row.optString("apkPath"))
                && !job.sha256.isEmpty() && job.sha256.equals(row.optString("sha256"));
    }

    private static JSONObject withInstall(Job job, List<JSONObject> records) throws Exception {
        JSONObject result = job.json();
        for (JSONObject row : records) {
            if (matchesInstall(job, row)) {
                result.put("installation", row);
                break;
            }
        }
        return result;
    }

    private static JSONObject jobStatus(Activity activity, Job job) throws Exception {
        if (job.apk == null || !"success".equals(job.status)) return job.json();
        return withInstall(job, ApkInstallTracker.records(activity));
    }

    /** Keep history scoped to the same canonical project as projectBuild. Only
     * return metadata: events and compiler reports can be large. */
    private static JSONArray listArtifacts(Activity activity, File project) throws Exception {
        File[] files = jobRecordDir(activity).listFiles();
        if (files == null) throw new IOException("无法读取构建记录目录");
        List<JSONObject> entries = new ArrayList<>();
        List<JSONObject> installs = ApkInstallTracker.records(activity);
        for (File file : files) {
            if (!file.getName().endsWith(".json")) continue;
            String id = file.getName().substring(0, file.getName().length() - 5);
            Job job = readJob(activity, project, id);
            if (job == null || !"success".equals(job.status) || job.apk == null || !job.apk.isFile()) continue;
            JSONObject summary = withInstall(job, installs);
            summary.remove("events");
            summary.remove("scriptBuild");
            summary.remove("packagingReport");
            summary.remove("warnings");
            entries.add(summary);
        }
        entries.sort((a, b) -> Long.compare(b.optLong("startedAt"), a.optLong("startedAt")));
        return new JSONArray(entries);
    }

    /** Archive only changes a private metadata record. No action in this API unlinks an APK. */
    private static synchronized JSONObject updateArtifact(Activity activity, File project,
                                                         JSONObject args) throws Exception {
        Job job = readJob(activity, project, args.getString("id"));
        if (job == null || !"success".equals(job.status) || job.apk == null || !job.apk.isFile()) {
            throw new IOException("构建记录或 APK 已不存在");
        }
        if (!job.releaseStage.equals(args.getString("expectedStage"))
                || job.archived != args.getBoolean("expectedArchived")
                || !job.sha256.equals(args.getString("expectedSha256"))
                || job.size != job.apk.length() || !job.sha256.equals(sha256(job.apk))) {
            throw new IOException("记录或 APK 已变化，请刷新后重试");
        }
        switch (args.getString("action")) {
            case "archive":
                if (!"trial".equals(job.releaseStage)) throw new IOException("只能归档试包");
                job.archived = true;
                break;
            case "restore":
                job.archived = false;
                break;
            case "trial":
            case "final":
                if (job.archived) throw new IOException("请先恢复该试包");
                job.releaseStage = args.getString("action");
                break;
            default:
                throw new IOException("未知的 APK 记录操作");
        }
        job.writeRecord(activity);
        JOBS.put(job.id, job);
        return job.json();
    }

    private static Object installArtifact(Activity activity, String id) throws Exception {
        Job job = artifact(id);
        File apk = job.apk;
        android.content.pm.PackageInfo info = verifiedPackage(activity, apk, job.packageName);
        long version = android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        JSONObject row = ApkInstallTracker.submit(activity, apk, info.packageName, version, info.versionName, job.sha256);
        return row.put("installed", "installed".equals(row.optString("status")))
                .put("installerOpened", !"failed".equals(row.optString("status")))
                .put("path", apk.getAbsolutePath());
    }

    static void shareArtifact(Activity activity, String id, java.util.function.BooleanSupplier active,
                              PocIntegration.Callback callback) {
        android.content.Context app = activity.getApplicationContext();
        SHARE.submit(SHARE_IO, MAIN::post, () -> {
            Job verified = artifact(id);
            Uri uri = AppFileProvider.getUriForFile(app, verified.apk);
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(intent, "分享 APK");
            return () -> {
                if (!active.getAsBoolean() || activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) {
                    throw new IllegalStateException("页面已切换，请返回应用后重新分享");
                }
                Job current = JOBS.get(id);
                if (current == null || !"success".equals(current.status) || current.archived
                        || !verified.path.equals(current.path) || !verified.apk.equals(current.apk)
                        || verified.size != current.size || !verified.sha256.equals(current.sha256)) {
                    throw new IllegalStateException("构建已变化，请打开最新产物");
                }
                activity.startActivity(chooser);
            };
        }, error -> callback.reply(error == null ? Boolean.TRUE : null, error));
    }

    private static Job artifact(String id) throws Exception {
        Job job = JOBS.get(id);
        if (job == null) {
            throw new IOException("找不到打包任务：" + id);
        }
        File apk = job.apk;
        if (!"success".equals(job.status) || apk == null || !apk.isFile()) {
            throw new IOException("APK 还没有生成完成");
        }
        if (apk.length() != job.size || !job.sha256.equals(sha256(apk))) {
            throw new IOException("该构建的 APK 已变化，请打开最新产物");
        }
        return job;
    }

    private static Object nativePackagingRequest(Activity activity) throws Exception {
        SharedPreferences prefs = activity.getSharedPreferences("flutter-glass",
                android.content.Context.MODE_PRIVATE);
        String raw = prefs.getString("native_packaging_request", "");
        if (raw == null || raw.isEmpty()) {
            return new JSONObject();
        }
        prefs.edit().remove("native_packaging_request").apply();
        return new JSONObject(raw);
    }

    // ------------------------------------------------------------ 单文件

    private static Object prepareSingleFile(Activity activity, String rawPath) throws Exception {
        File source = new File(rawPath).getCanonicalFile();
        if (!source.exists()) {
            throw new IOException("文件不存在：" + source.getName());
        }
        if (source.isFile()) {
            File projectRoot = PocProjectEntry.findProjectRoot(source);
            File scripts = new File(Pref.getScriptDirPath()).getCanonicalFile();
            File samples = new File(activity.getFilesDir(), "sample").getCanonicalFile();
            // A configured project entry keeps its assets, engine overrides and signing settings.
            // Loose sibling scripts are still isolated. Never promote the whole scripts directory.
            if (projectRoot != null && (projectRoot.getPath().startsWith(scripts.getPath() + File.separator)
                    || projectRoot.getPath().startsWith(samples.getPath() + File.separator))) {
                source = projectRoot;
            }
        }
        if (source.isDirectory()) {
            File scriptConfig = new File(source, ProjectConfig.CONFIG_FILE_NAME);
            if (!scriptConfig.isFile() && NativeApkCompiler.detect(source) == null) {
                throw new IOException("未识别到脚本或 Android 工程");
            }
            File scripts = new File(Pref.getScriptDirPath()).getCanonicalFile();
            if (source.getPath().startsWith(scripts.getPath() + File.separator)
                    || source.equals(scripts)) {
                return new JSONObject().put("path", source.getPath());
            }
            // 示例项目在 files/sample 里（只读语料），复制到临时项目再打包，避免写坏内置示例。
            File parent = new File(activity.getFilesDir(), "flutter-single-file");
            String token = "dir-" + UUID.randomUUID();
            File project = new File(parent, token);
            copyTree(source, project);
            return new JSONObject().put("path", project.getPath());
        }
        File parent = new File(activity.getFilesDir(), "flutter-single-file");
        String token = UUID.randomUUID().toString();
        File project = new File(parent, token);
        if (!project.isDirectory() && !project.mkdirs()) {
            throw new IOException("无法创建单文件项目目录");
        }
        String name = source.getName();
        ScriptBuildDependencies.analyze(source.getParentFile(), name).copyTo(project);
        JSONObject config = defaults(project);
        config.put("name", ScriptBuildDependencies.script(name)
                ? name.substring(0, name.lastIndexOf('.')) : name)
                .put("main", name)
                .put("assets", new JSONArray())
                .put("useFeatures", new JSONArray())
                .put("icon", "")
                .put("versionName", "1.0.0")
                .put("versionCode", 1);
        writeFile(new File(project, ProjectConfig.CONFIG_FILE_NAME),
                config.toString(2).getBytes(StandardCharsets.UTF_8));
        return new JSONObject().put("path", project.getPath());
    }

    // ------------------------------------------------------------ 签名管理

    private static Object signingList(Activity activity) throws Exception {
        File dir = keystoreDir(activity);
        JSONArray result = new JSONArray();
        for (File file : SigningOptions.INSTANCE.listKeyStores(dir)) {
            result.put(new JSONObject().put("name", file.getName()).put("path", file.getPath()));
        }
        return result;
    }

    private static Object signingAliases(Activity activity, JSONObject args) throws Exception {
        String path = args.getString("keystore");
        String password = args.optString("password", "");
        List<String> passwords = new ArrayList<>();
        if (!password.isEmpty()) passwords.add(password);
        passwords.addAll(SigningOptions.INSTANCE.recordedPasswords(new File(path)));
        KeyStore store = null;
        Exception failure = null;
        for (String candidate : passwords) {
            try {
                store = KeyStore.getInstance("JKS");
                try (InputStream input = new FileInputStream(path)) {
                    store.load(input, candidate.toCharArray());
                }
                break;
            } catch (Exception error) {
                failure = error;
                store = null;
            }
        }
        if (store == null) {
            throw new IOException("无法读取签名文件："
                    + (failure == null ? "请填写口令" : failure.getMessage()));
        }
        JSONArray aliases = new JSONArray();
        Enumeration<String> names = store.aliases();
        while (names.hasMoreElements()) {
            aliases.put(names.nextElement());
        }
        return aliases;
    }

    private static Object signingCreate(Activity activity, JSONObject args) throws Exception {
        File dir = keystoreDir(activity);
        String name = args.optString("name", "");
        String fileName = SigningOptions.INSTANCE.newKeyStoreFileName(name);
        File target = new File(dir, fileName);
        if (target.exists()) {
            throw new IOException("签名文件已存在：" + fileName);
        }
        String alias = args.optString("alias", "").trim();
        String password = args.optString("password", "");
        String aliasPassword = args.optString("aliasPassword", "");
        if (alias.isEmpty() || password.isEmpty()) {
            throw new IOException("别名和口令不能为空");
        }
        JSONObject certificate = args.optJSONObject("certificate");
        String commonName = certificate == null ? "FusionIDE"
                : certificate.optString("name", "FusionIDE");
        String organization = certificate == null ? "FusionIDE"
                : certificate.optString("organization", "FusionIDE");
        String country = certificate == null ? "CN" : certificate.optString("country", "CN");
        SigningKey key = KeyStoreGenerator.generate(
                commonName.isEmpty() ? "FusionIDE" : commonName,
                organization.isEmpty() ? "FusionIDE" : organization,
                country.isEmpty() ? "CN" : country);
        KeyStoreGenerator.save(key, target, password.toCharArray(), alias);
        Pref.setPrefString(SigningOptions.INSTANCE.passwordPrefKey(target.getPath()), password);
        if (!aliasPassword.isEmpty()) {
            Pref.setPrefString(KEY_ALIAS_PASSWORD + target.getPath(), aliasPassword);
        }
        return new JSONObject().put("path", target.getPath())
                .put("name", target.getName()).put("alias", alias);
    }

    private static File keystoreDir(Activity activity) throws IOException {
        File dir = SigningOptions.INSTANCE.keyStoreDir(Pref.getScriptDirPath());
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建签名目录：" + dir);
        }
        return dir;
    }

    // ------------------------------------------------------------ 工具

    // task-145：包内可见 —— ComponentsBridge 复用同一套路径白名单（不造第二份安全规则）。
    static File projectDir(Activity activity, String rawPath) throws IOException {
        File directory = new File(rawPath).getCanonicalFile();
        File scripts = new File(Pref.getScriptDirPath()).getCanonicalFile();
        File internal = new File(activity.getFilesDir(), "flutter-single-file").getCanonicalFile();
        boolean allowed = directory.equals(scripts) || directory.getPath().startsWith(scripts.getPath() + File.separator)
                || directory.getPath().startsWith(internal.getPath() + File.separator);
        if (!allowed) {
            throw new IOException("只能打包脚本目录或单文件临时项目");
        }
        if (!directory.isDirectory()) {
            throw new IOException("项目目录不存在：" + directory.getName());
        }
        return directory;
    }

    // task-145：包内可见 —— ComponentsBridge 用它与 projectSave 的 revision 口径保持一致。
    static String md5(File file) throws Exception {
        return md5Bytes(readAll(file));
    }

    private static String md5Bytes(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        byte[] hash = digest.digest(bytes);
        StringBuilder builder = new StringBuilder();
        for (byte value : hash) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return hexDigest(digest.digest());
    }

    static void checkCertificate(String expected, String actual) throws IOException {
        if (expected != null && !expected.isEmpty()
                && !expected.replace(":", "").equalsIgnoreCase(actual)) {
            throw new IOException("APK 签名证书与脚本打包身份不一致，未发布产物");
        }
    }

    private static String hexDigest(byte[] bytes) {
        StringBuilder builder = new StringBuilder();
        for (byte value : bytes) {
            builder.append(String.format("%02x", value));
        }
        return builder.toString();
    }

    private static byte[] readAll(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static void writeFile(File file, byte[] bytes) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建目录：" + parent);
        }
        File pending = new File(file.getPath() + ".pending");
        FileOutputStream output = new FileOutputStream(pending);
        try {
            output.write(bytes);
            output.getFD().sync();
        } finally {
            output.close();
        }
        if (!pending.renameTo(file)) {
            if (!file.delete() || !pending.renameTo(file)) {
                throw new IOException("无法写入文件：" + file);
            }
        }
    }

    private static void copyTree(File source, File target) throws IOException {
        FsCopyTree.copy(source, target);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteTree(child);
            }
        }
        file.delete();
    }

    private static File jobRecordDir(Activity activity) {
        File dir = new File(activity.getFilesDir(), "flutter-project-builds");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private static Job readJob(Activity activity, File project, String id) {
        if (!id.matches("[a-f0-9]{12}")) return null;
        File file = new File(jobRecordDir(activity), id + ".json");
        if (!file.isFile()) return null;
        try {
            Job job = Job.from(new JSONObject(new String(readAll(file), StandardCharsets.UTF_8)));
            return job != null && job.id.equals(id) && job.path.equals(project.getPath()) ? job : null;
        } catch (Exception error) {
            return null;
        }
    }

    private static Job latestJob(Activity activity, File project) {
        File[] files = jobRecordDir(activity).listFiles();
        if (files == null) return null;
        Job latest = null;
        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(".json")) continue;
            try {
                Job job = Job.from(new JSONObject(new String(readAll(file), StandardCharsets.UTF_8)));
                if (job != null && !job.archived && job.path.equals(project.getPath())
                        && (latest == null || latest.startedAt < job.startedAt)) latest = job;
            } catch (Exception ignored) {
            }
        }
        return latest;
    }

    /** 后台打包任务：内存里保留进度，同时落一份 JSON 供进程重启后查看。 */
    private static final class Job {
        final String id;
        final String path;
        String buildRequestId = "";
        private static final int EVENT_LIMIT = 80, KEEP_FIRST = 4;
        private static final int MAX_EVENT_CHARS = 16384;
        private static final Pattern SECRET = Pattern.compile(
                "(?i)((?:password|passwd|api[_-]?key|secret|token)[\"']?[ \\t]*[:=][ \\t]*"
                        + "|authorization:[ \\t]*(?:bearer|basic)[ \\t]+"
                        + "|--(?:ks|key)-pass[ \\t]+(?:pass:)?)"
                        + "(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s&,;]+)");
        private final List<String> events = new ArrayList<>();
        private long omittedEvents;
        // task-121：改成非 final 才能在 Job.from() 里按落盘时间还原（原来读回文件的任务 startedAt 恒为「读取时刻」）。
        long startedAt = System.currentTimeMillis();
        volatile String status = "running";
        volatile String stage = "starting";
        volatile String error = "";
        volatile File apk;
        volatile String sha256 = "";
        volatile long size;
        volatile int versionCode;
        volatile int encryptLevel;
        volatile String packageName = "";
        volatile String versionName = "";
        volatile String certificateSha256 = "";
        private String expectedCertificate;
        volatile String releaseStage = "trial";
        volatile boolean archived;
        volatile String projectKind = "script";
        volatile JSONObject scriptBuild;
        volatile JSONObject packagingReport;
        volatile String templateVersion = "", runtimeVersion = "", hostVersionName = "", entryEngine = "";
        volatile JSONArray abis = new JSONArray();

        Job(String id, String path) {
            this.id = id;
            this.path = path;
        }

        static Job from(JSONObject json) {
            if (json == null || !json.has("id") || !json.has("projectPath")) return null;
            Job job = new Job(json.optString("id"), json.optString("projectPath"));
            job.buildRequestId = json.optString("buildRequestId", "");
            job.status = json.optString("status", "running");
            job.stage = json.optString("stage", "");
            job.error = logText(json.optString("error", ""));
            job.sha256 = json.optString("sha256", "");
            job.size = json.optLong("size", 0);
            job.versionCode = json.optInt("versionCode", 0);
            job.encryptLevel = json.optInt("encryptLevel", 0);
            job.packageName = json.optString("packageName", "");
            job.versionName = json.optString("versionName", "");
            job.certificateSha256 = json.optString("certificateSha256", "");
            // Never treat an older unlabelled APK as a disposable trial.
            job.releaseStage = json.optString("releaseStage", "legacy");
            job.archived = json.optBoolean("archived", false);
            job.projectKind = json.optString("projectKind", "script");
            job.scriptBuild = json.optJSONObject("scriptBuild");
            job.packagingReport = json.optJSONObject("packagingReport");
            job.templateVersion = json.optString("templateVersion", "");
            job.runtimeVersion = json.optString("runtimeVersion", "");
            job.hostVersionName = json.optString("hostVersionName", "");
            job.entryEngine = json.optString("entryEngine", job.scriptBuild == null ? "" : job.scriptBuild.optString("engine", ""));
            job.apis(json.optJSONArray("abis"));
            String artifactPath = json.optString("path", "");
            if (!artifactPath.isEmpty()) job.apk = new File(artifactPath);
            JSONArray log = json.optJSONArray("events");
            if (log != null) {
                job.omittedEvents = Math.max(0L, json.optLong("omittedEvents", 0L));
                for (int i = 0; i < log.length(); i++) {
                    String item = log.optString(i);
                    if (i == KEEP_FIRST && job.omittedEvents > 0 && item.equals(job.omission())) continue;
                    job.append(item);
                }
            }
            // task-112（真根因）：**任务完成后 ACTIVE 已被清空（runBuild 的 finally），页面轮询只传 path
            // ⇒ status() 必然走文件路径（readJob/latestJob）**；而这里原来不还原 warnings ⇒
            // projectBuildStatus 恒返回 warnings:[]（内存路径有、文件路径丢）。两条读路径共用本方法。
            JSONArray warnings = json.optJSONArray("warnings");
            if (warnings != null) {
                for (int i = 0; i < warnings.length(); i++) {
                    String item = warnings.optString(i);
                    if (item != null && !item.trim().isEmpty() && job.warnings.size() < 50) {
                        job.warnings.add(logText(item));
                    }
                }
            }
            // task-121：json() 会写的键必须在 from() 里还原，否则任务结束后走**文件**路径的轮询读回空
            //（与 task-112 的 warnings 同一个坑：K40 dev-1470 实测 templateSource/templateLabel 都是空）。
            // 空串保持空串（optString 的默认值就是 ""），**不造默认值**。
            job.templateSource(json.optString("templateSource", ""));
            job.templateDetail(json.optString("templateDetail", ""));
            job.templateMetrics(json.optLong("templateBytes", -1L), json.optString("templateSha256", ""));
            job.startedAt = json.optLong("startedAt", job.startedAt);
            return job;
        }

        void apis(JSONArray value) {
            abis = value == null ? new JSONArray() : value;
        }

        boolean running() {
            return "running".equals(status);
        }

        /** task-115：模板来源（原文，来自 ApkTemplateInspector 的 SOURCE_*）。 */
        String templateSource = "";
        /** 模板选择/回退原因（TemplateStatus.detail，来自组件模板或内置模板的判定说明）。 */
        String templateDetail = "";
        /** 实际选中模板的字节数（-1 = 文件不存在或不可读）。 */
        long templateBytes = -1L;
        /** 实际选中模板的 SHA-256（空串 = 未计算/文件不存在）。 */
        String templateSha256 = "";

        void templateSource(String value) {
            templateSource = value == null ? "" : value;
        }

        void templateDetail(String value) {
            templateDetail = value == null ? "" : value;
        }

        void templateMetrics(long bytes, String sha256Value) {
            templateBytes = bytes;
            templateSha256 = sha256Value == null ? "" : sha256Value;
        }

        /**
         * 模板来源的中文标签。
         *
         * <p>接受**两种形态**（K40 dev-1470 实测踩过）：
         * <ul>
         *   <li>打包侧常量（bundled_assets / host_cache / sdcard_override）；</li>
         *   <li>**路径形态** —— {@code ApkBuilderPluginHelper.templateStatus()} 的 source 字段给的其实是**路径/标签**
         *       （{@code assets/template.apk}、{@code …/files/apk-builder/<ver>/template.apk}、{@code /sdcard/template.apk}、
         *       插件标签），旧实现只认常量 ⇒ 真机上恒为空、页面那行不显示。</li>
         * </ul>
         * 两种形态都认不出就返回空串 ⇒ 页面**不显示**（拿不到就不猜）。
         */
        String templateLabel() {
            String value = templateSource == null ? "" : templateSource.trim();
            if (value.isEmpty()) return "";
            if (com.jdkshen.aijspro.build.ApkTemplateInspector.SOURCE_APK_TEMPLATE.equals(value)
                    || value.contains("/files/components/apk-template/"))
                return "打包模板组件（复用宿主运行库）";
            if ("component".equals(value) || (value.contains("/files/components/apkbuilder/")
                    && value.endsWith("/assets/template.apk")))
                return "文件组件（打包运行模板）";
            if (com.jdkshen.aijspro.build.ApkTemplateInspector.SOURCE_BUNDLED.equals(value)
                    || value.startsWith("assets/") || value.endsWith("/assets/template.apk")
                    || value.equals("assets/template.apk"))
                return "随主程序分发（内置瘦身模板）";
            if (com.jdkshen.aijspro.build.ApkTemplateInspector.SOURCE_HOST_CACHE.equals(value)
                    || value.contains("apk-builder/"))
                return "宿主缓存（内置模板与宿主 lib 合成）";
            if (com.jdkshen.aijspro.build.ApkTemplateInspector.SOURCE_SDCARD.equals(value)
                    || value.equals("/sdcard/template.apk") || value.startsWith("/sdcard/"))
                return "外部文件（/sdcard/template.apk）";
            return "";
        }

        synchronized void stage(String value) {
            if (running()) stage = value;
        }

        private static String redact(String value) {
            return SECRET.matcher(value).replaceAll("$1***");
        }

        private static String logText(String value) {
            String text = redact(value);
            if (text.length() <= MAX_EVENT_CHARS) return text;
            String marker = "\n… 单条日志过长，已截取首尾 …\n";
            int keep = (MAX_EVENT_CHARS - marker.length()) / 2;
            int end = Character.isHighSurrogate(text.charAt(keep - 1)) ? keep - 1 : keep;
            int start = text.length() - keep;
            if (Character.isLowSurrogate(text.charAt(start))) start++;
            return text.substring(0, end) + marker + text.substring(start);
        }

        synchronized void event(String value) {
            // A timed-out compiler may still drain its output pipe after failure.
            if (running() && value != null) append(value);
        }

        private void append(String value) {
            events.add(logText(value));
            // On first overflow reserve a row for the marker as well.
            while (events.size() + (omittedEvents > 0 ? 1 : 0) > EVENT_LIMIT) {
                events.remove(KEEP_FIRST);
                omittedEvents++;
            }
        }

        private String omission() {
            return "… 中间省略 " + omittedEvents + " 条构建日志 …";
        }

        private JSONArray eventSnapshot() {
            if (omittedEvents == 0) return new JSONArray(events);
            List<String> snapshot = new ArrayList<>(events);
            snapshot.add(Math.min(KEEP_FIRST, snapshot.size()), omission());
            return new JSONArray(snapshot);
        }

        /** task-110：打包警告（原来只有 logcat 能看到）。只读展示用，最多 50 条。 */
        final List<String> warnings = new ArrayList<>();

        synchronized void warnings(List<String> values) {
            warnings.clear();
            if (values == null) return;
            for (String item : values) {
                if (item != null && !item.trim().isEmpty() && warnings.size() < 50) warnings.add(logText(item));
            }
        }

        synchronized void success(File artifact, String digest, int code, int level, String appPackage,
                                  JSONArray architectures) {
            if (!running()) return;
            apk = artifact;
            sha256 = digest;
            size = artifact.length();
            versionCode = code;
            encryptLevel = level;
            packageName = appPackage == null ? "" : appPackage;
            apis(architectures);
            stage = "";
            append("构建完成：" + artifact.getName());
            status = "success";
        }

        synchronized void failure(String message) {
            if (!running()) return;
            stage = "error";
            error = logText(message);
            append("构建失败：" + message);
            status = "failed";
        }

        void start() {
            event("任务已创建");
        }

        synchronized JSONObject json() throws Exception {
            JSONObject value = new JSONObject()
                    .put("id", id)
                    .put("status", status)
                    .put("projectPath", path)
                    .put("versionName", versionName)
                    .put("certificateSha256", certificateSha256)
                    .put("releaseStage", releaseStage)
                    .put("archived", archived)
                    .put("projectKind", projectKind)
                    .put("stage", stage)
                    .put("events", eventSnapshot())
                    .put("omittedEvents", omittedEvents)
                    .put("startedAt", startedAt);
            if (!buildRequestId.isEmpty()) value.put("buildRequestId", buildRequestId);
            // task-110：成功结果里始终带 warnings（没有就是空数组）⇒ 页面能区分「没有提示」与「桥没返回该字段」
            value.put("warnings", new JSONArray(warnings));
            // task-115：模板来源（只读展示；label 为空 ⇒ 页面不显示该行）
            value.put("templateSource", templateSource);
            value.put("templateLabel", templateLabel());
            // 模板可追溯性：改引擎/换组件后出问题能定位到「哪份模板、为什么选它」。
            value.put("templateDetail", templateDetail);
            value.put("templateBytes", templateBytes);
            value.put("templateSha256", templateSha256);
            value.put("templateVersion", templateVersion);
            value.put("runtimeVersion", runtimeVersion);
            value.put("hostVersionName", hostVersionName);
            value.put("entryEngine", entryEngine);
            if (packagingReport != null) value.put("packagingReport", packagingReport);
            if (scriptBuild != null) value.put("scriptBuild", scriptBuild);
            if (!error.isEmpty()) value.put("error", error);
            if (apk != null && apk.isFile()) {
                value.put("path", apk.getPath());
                value.put("size", size);
                value.put("sha256", sha256);
                value.put("versionCode", versionCode);
                value.put("encryptLevel", encryptLevel);
                value.put("packageName", packageName);
                value.put("abis", abis);
            }
            return value;
        }

        void writeRecord(android.content.Context context) throws Exception {
            File dir = new File(context.getFilesDir(), "flutter-project-builds");
            writeFile(new File(dir, id + ".json"), json().toString().getBytes(StandardCharsets.UTF_8));
        }

        void persist(android.content.Context context) {
            try {
                writeRecord(context);
            } catch (Exception error) {
                Log.w(TAG, "无法保存构建记录 " + id, error);
            }
        }
    }
}
