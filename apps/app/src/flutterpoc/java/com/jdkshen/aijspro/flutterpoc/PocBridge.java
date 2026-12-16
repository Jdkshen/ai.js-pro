package com.jdkshen.aijspro.flutterpoc;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Trace;
import android.preference.PreferenceManager;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.view.WindowManager;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.flutterpoc.nativeproc.PocNativeRunner;
import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink;
import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.jdkshen.aijspro.model.sample.SampleFiles;
import com.jdkshen.aijspro.storage.file.ScriptDirectory;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.tool.AccessibilityServiceTool;
import com.jdkshen.aijspro.vm.AndroidGuestVm;
import com.jdkshen.aijspro.vm.GuestFloatWindow;
import com.jdkshen.aijspro.vm.GuestTransfer;
import com.jdkshen.aijspro.vm.LiteGuestFiles;
import com.stardust.autojs.execution.ScriptExecution;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.autojs.source.engine.android.Node24Tools;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * POC 桥（-PflutterPoc=true 才编译进 debug 变体）。
 *
 * <p>玻璃界面首屏需要的三条主桥：{@code bootstrap} / {@code list} / {@code theme}；
 * 入口切到 Flutter 之后，抽屉里会跳原生页的入口（日志/设置/终端/工作区/退出/权限设置）也走
 * 原生 Activity 兜底。其余方法按契约返回 {@code {ok:false,error}}，界面降级显示、不崩溃。
 *
 * <p>契约与重建线 {@code output/autojs-pro-flutter-rebuild/android-bridge} 的 FlutterBridge 对齐：
 * JSON over StringCodec，统一回 {@code {ok:true,data:...}} / {@code {ok:false,error:...}}。
 */
final class PocBridge {

    private static final String TAG = "GlassFlutterPoc";
    static final String CHANNEL = "autojs.local.bridge";

    /** F2：从 computerPluginState 的返回里取稳定状态码（看不懂就 unknown，绝不抛）。 */
    private static String debugStateOf(Object linkState) {
        try {
            if (linkState instanceof JSONObject) {
                JSONObject json = (JSONObject) linkState;
                String state = json.optString("state", "");
                if (!state.isEmpty()) return state;
                if (json.has("connected")) return json.optBoolean("connected") ? "connected" : "disconnected";
            }
            if (linkState instanceof java.util.Map) {
                java.util.Map<?, ?> map = (java.util.Map<?, ?>) linkState;
                Object state = map.get("state");
                if (state != null) return String.valueOf(state);
                Object connected = map.get("connected");
                if (connected instanceof Boolean) return ((Boolean) connected) ? "connected" : "disconnected";
            }
        } catch (Throwable ignored) {
        }
        return "unknown";
    }
    private static final String PREFS_GLASS = "flutter-glass";
    private static final int MAX_ENTRIES = 5000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService TOOL_READER = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(8), task -> {
                Thread thread = new Thread(task, "poc-toolkit-reader"); thread.setDaemon(true); return thread;
            });
    // Serialize MCP commands and snapshots without waiting for the Service lifecycle
    // on Android's main thread or holding up directory and component requests.
    private static final ExecutorService MCP_CONTROL = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(16), task -> {
                Thread thread = new Thread(task, "poc-mcp-control");
                thread.setDaemon(true);
                return thread;
            });
    private static final ExecutorService ANDROID_GUEST_CONTROL = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-android-guest");
        thread.setDaemon(true);
        return thread;
    });
    // A preview can be compressing or transferring while the user touches the guest.
    private static final ExecutorService GUEST_PREVIEW = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-guest-preview");
        thread.setDaemon(true);
        return thread;
    });
    // Directory polling must never block touch input, stop commands or catalogue
    // icon requests. Keep its FIFO separate from the catalogue reader.
    private static final ExecutorService DIRECTORY_READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-directory-reader");
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService LOG_READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-log-reader");
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService CATALOG_READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-catalog-reader");
        thread.setDaemon(true);
        return thread;
    });
    /**
     * task-153：组件安装/停用专用 FIFO。安装要解压 + 逐文件算 sha256（秒级），
     * 与目录/插件图标共用 CATALOG_READER 会把抽屉图标和本地目录一起堵住。
     */
    private static final ExecutorService COMPONENT_READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "poc-component-reader");
        thread.setDaemon(true);
        return thread;
    });

    private static boolean isMcpControl(String method) {
        return "mcpSet".equals(method) || "mcpState".equals(method);
    }

    /** 为需要后台执行的操作选用对应的串行队列。 */
    private static ExecutorService readerFor(String method) {
        if (isMcpControl(method)) {
            return MCP_CONTROL;
        }
        if ("androidGuestVmControl".equals(method) || "androidVmosControl".equals(method)) {
            return ANDROID_GUEST_CONTROL;
        }
        if ("toolkitCall".equals(method)) {
            return TOOL_READER;
        }
        if ("list".equals(method) || "scriptsRoot".equals(method)) {
            return DIRECTORY_READER;
        }
        if ("logs".equals(method)) {
            return LOG_READER;
        }
        if ("componentsFileInstall".equals(method) || "componentsFileDeactivate".equals(method)) {
            return COMPONENT_READER;
        }
        return CATALOG_READER;
    }
    /** 运行设置键：与重建线 RuntimePreferences 的契约一致（settings_page.dart 会校验）。 */
    private static final String[] RUNTIME_NUMERIC = {
            "consoleMaxLogCount", "logMaxFileSize", "logMaxBackups", "consoleInitialReadFileSize"
    };
    private static final String[] RUNTIME_FLAGS = {
            "key_use_volume_control_running", "key_use_volume_control_record", "key_localize_message",
            "key_guard_mode", "key_soft_wrap", "key_show_invisibles", "key_show_gutter",
            "key_show_print_margin", "key_enable_live_completion", "key_enable_js_lint",
            "key_enable_lsp", "key_enable_magnifier", "key_foreground_service"
    };

    /** task-177 去 Miuix 后唯一界面线；Flutter 页面互跳仍用它。 */
    private static final String GLASS_ACTIVITY = "com.jdkshen.aijspro.flutterpoc.GlassFlutterActivity";
    /** AI.js Pro 新版多文件脚本工作区（Ace 编辑器，含文件树/标签/日志面板）。 */
    private static final String EDITOR_ACTIVITY = "com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity";
    private static final String EDITOR_PREFS = "pro_code_editor";
    private static final String LOG_ACTIVITY = "com.jdkshen.aijspro.ui.log.LogActivity";
    private static final String TERMINAL_ACTIVITY = "com.jdkshen.aijspro.ui.terminal.EmbeddedTerminalActivity";

    private PocBridge() {
    }

    interface Replier {
        void reply(String json);
    }

    /** 处理一条桥请求：同步方法立即回复，系统选择器/下载类方法稍后回复。 */
    static void handle(Activity activity, String message, Replier replier) {
        String method = "?";
        try {
            JSONObject request = message == null || message.trim().isEmpty()
                    ? new JSONObject() : new JSONObject(message);
            method = request.optString("method", "");
            JSONObject args = request.optJSONObject("args");
            if (args == null) {
                args = new JSONObject();
            }
            final String resolvedMethod = method;
            if ("androidGuestVmControl".equals(method)) {
                String op = args.optString("action");
                if ("phone_share".equals(op)) {
                    GuestPhoneShare.share(activity, args, (value, error) -> replier.reply(replyJson(value, error)));
                    return;
                }
                if ("phone_settings".equals(op)) {
                    String target;
                    String screen = args.getString("op");
                    if ("bluetooth".equals(screen)) target = Settings.ACTION_BLUETOOTH_SETTINGS;
                    else if ("network".equals(screen)) target = Settings.ACTION_WIRELESS_SETTINGS;
                    else if ("data".equals(screen)) target = Settings.ACTION_DATA_USAGE_SETTINGS;
                    else throw new IllegalArgumentException("未知的手机设置");
                    try { activity.startActivity(new Intent(target)); }
                    catch (android.content.ActivityNotFoundException | SecurityException e) {
                        throw new IllegalStateException("系统不支持此入口，请从手机设置中打开");
                    }
                    replier.reply(replyJson(new JSONObject().put("opened", true), null));
                    return;
                }
            }
            if ("androidGuestVmControl".equals(method) && ("texture_release".equals(args.optString("action"))
                    || ("screen".equals(args.optString("action")) && args.optBoolean("texture")))) {
                if (!(activity instanceof GlassFlutterActivity)) throw new IllegalStateException("此页面不支持硬件预览");
                ((GlassFlutterActivity) activity).guestTexture().handle(args,
                        (data, error) -> replier.reply(replyJson(data, error)));
                return;
            }
            // Asset traversal and PackageManager/icon decoding can take hundreds
            // of milliseconds. A Future in Dart does not move this handler off
            // Android's main thread; only the completed JSON reply belongs there.
            // task-145：组件管理要扫一遍本机 App 安装包的 zip 条目（脏活）⇒ 也丢到后台读线程；
            // 落在下面的 else 分支（CATALOG_READER），与本地目录/插件图标共用一条 FIFO。
            // task-153：文件形态组件三个方法**也必须在名单里**（历史教训：名单与 switch 只登记一处 ⇒
            // 真机上表现为「点了没反应」）；install/deactivate 由 readerFor 再分到 COMPONENT_READER。
            if (isMcpControl(method) || "list".equals(method) || "scriptsRoot".equals(method) || "logs".equals(method)
                    || "localCatalog".equals(method) || "pluginIcon".equals(method) || "toolkitCall".equals(method)
                    || "componentsList".equals(method) || "componentsTrim".equals(method)
                    || "previewFilePage".equals(method)
                    || "projectBuildList".equals(method) || "projectBuildUpdate".equals(method)
                    || "projectBuildStatus".equals(method) || "projectBuildInstall".equals(method)
                    || "projectBuildCancelInstall".equals(method)
                    || "projectLoad".equals(method) || "mcpWorkspaceReview".equals(method)
                    || "mcpSkillLibrary".equals(method)
                    || "androidToolchainStatus".equals(method) || "androidToolchainConfigure".equals(method)
                    || "androidGuestVmControl".equals(method) || "androidVmosControl".equals(method)
                    || "componentsFileList".equals(method) || "componentsFileInstall".equals(method)
                    || "componentsFileDeactivate".equals(method)
                    // task-156：自动下载状态（只要读 <id>/active 与内存状态，毫秒级 ⇒ 落默认的
                    // CATALOG_READER，不占 COMPONENT_READER，安装进行中也能刷状态）
                    || "componentsAutoStatus".equals(method) || "privilegeControl".equals(method)
                    || "privilegePairingControl".equals(method)) {
                final JSONObject catalogArgs = args;
                ExecutorService reader = "androidGuestVmControl".equals(method)
                        && "screen".equalsIgnoreCase(args.optString("action")) && args.optBoolean("preview")
                        ? GUEST_PREVIEW : readerFor(method);
                reader.execute(() -> {
                    String response;
                    Trace.beginSection("AJS.reader." + resolvedMethod);
                    try {
                        response = replyJson(execute(activity, resolvedMethod, catalogArgs), null);
                    } catch (Throwable error) {
                        Log.w(TAG, "bridge failure: " + resolvedMethod, error);
                        response = replyJson(null, error);
                    } finally {
                        Trace.endSection();
                    }
                    final String json = response;
                    MAIN.post(() -> replier.reply(json));
                });
                return;
            }
            if (PocWorkspace.isAsync(method)) {
                PocWorkspace.startAsync(activity, method, args, (data, error) -> {
                    if (error != null) {
                        Log.w(TAG, "bridge failure: " + resolvedMethod, error);
                    }
                    replier.reply(replyJson(data, error));
                });
                return;
            }
            if (PocServices.isAsync(method)) {
                PocServices.startAsync(activity, method, args, (data, error) -> {
                    if (error != null) {
                        Log.w(TAG, "bridge failure: " + resolvedMethod, error);
                    }
                    replier.reply(replyJson(data, error));
                });
                return;
            }
            if (PocIntegration.isAsync(method)) {
                PocIntegration.startAsync(activity, method, args, (data, error) -> {
                    if (error != null) {
                        Log.w(TAG, "bridge failure: " + resolvedMethod, error);
                    }
                    replier.reply(replyJson(data, error));
                });
                return;
            }
            Trace.beginSection("AJS.bridge." + method);
            try {
                Object data = execute(activity, method, args);
                replier.reply(replyJson(data, null));
            } finally {
                Trace.endSection();
            }
        } catch (Throwable error) {
            Log.w(TAG, "bridge failure: " + method, error);
            replier.reply(replyJson(null, error));
        }
    }

    private static String replyJson(Object data, Throwable error) {
        JSONObject result = new JSONObject();
        try {
            if (error != null) {
                result.put("ok", false);
                result.put("error", error.getMessage() == null ? error.toString() : error.getMessage());
            } else {
                result.put("ok", true);
                result.put("data", data == null ? JSONObject.NULL : data);
            }
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"bridge failure\"}";
        }
        return result.toString();
    }

    private static Object execute(Activity activity, String method, JSONObject args) throws Exception {
        switch (method) {
            case "privilegeControl":
                return com.jdkshen.aijspro.privilege.InternalAdbController.call(activity, args, true);
            case "privilegePairingControl": {
                String action = args.optString("action", "state");
                if ("start".equals(action))
                    return com.jdkshen.aijspro.privilege.InternalAdbPairingService.startAssistant(activity);
                if ("stop".equals(action))
                    return com.jdkshen.aijspro.privilege.InternalAdbPairingService.stopAssistant(activity);
                if ("state".equals(action))
                    return com.jdkshen.aijspro.privilege.InternalAdbPairingService.status(activity);
                throw new IllegalArgumentException("未知的配对助手操作");
            }
            case "privilegeNotificationSettings": {
                JSONObject helper = com.jdkshen.aijspro.privilege.InternalAdbPairingService.status(activity);
                Intent settings = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                if (Build.VERSION.SDK_INT >= 26 && helper.optBoolean("notificationsAllowed", true)
                        && !helper.optBoolean("channelAllowed", true)) {
                    settings.setAction(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_CHANNEL_ID, helper.optString("channelId", "internal_adb_pairing_assistant"));
                }
                activity.startActivity(settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return Boolean.TRUE;
            }
            case "wirelessDebugSettings":
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return Boolean.TRUE;
            case "bootstrap":
                return bootstrap(activity);
            case "appearance":
                return appearance(activity);
            case "scriptsRoot":
                return scriptsRoot(activity, args);
            case "list":
                return list(activity, args);
            case "theme":
                return setTheme(activity, args);
            // 内置目录：本地资源 / 已装插件列表（同步返回，替代外部 127.0.0.1:19888 目录服务）。
            case "localCatalog":
                return PocCatalog.localCatalog(activity, args);

            // ---- 运行 / 任务 / 日志（PocRuntime）--------------------------------
            case "run":
            case "runProject":
            case "floatRun":
            case "tasks":
            case "stopAllScripts":
            case "stopTasks":
            case "cancelTask":
            case "timedTask":
                return PocRuntime.execute(activity, method, args);
            // 任务页「查看该任务日志」：按 name/token 只读该任务最近一次运行日志文件；
            // 不带过滤参数时行为与原来完全一致（走 PocRuntime 的最近一次脚本日志）。
            case "logs":
                if (args.has("name") || args.has("token")) {
                    return logsForTask(activity, args);
                }
                return PocRuntime.execute(activity, method, args);

            // ---- 统一实时日志流（HostConsoleSink：主进程脚本 + :script + :native）------   // lgtm[comment]
            case "liveLogs":
                return liveLogs(args);
            case "logAppearance": {
                JSONObject dark = new JSONObject(), light = new JSONObject();
                for (int level = Log.VERBOSE; level <= Log.ASSERT; level++) {
                    String key = com.stardust.autojs.core.console.ConsoleLogStyle.levelName(level);
                    dark.put(key, ((long) com.stardust.autojs.core.console.ConsoleLogStyle.color(level, true)) & 0xffffffffL);
                    light.put(key, ((long) com.stardust.autojs.core.console.ConsoleLogStyle.color(level, false)) & 0xffffffffL);
                }
                return new JSONObject().put("dark", dark).put("light", light);
            }
            case "clearLiveLogs":
                return clearLiveLogs();
            case "shareLogText":
                com.jdkshen.aijspro.ui.log.LogShare.show(activity, args.optString("text", ""));
                return Boolean.TRUE;

            // ---- 文件增删改 / 回收站 / 分享（PocWorkspace）----------------------
            case "createFile":
            case "createFolder":
            case "createProject":
            case "rename":
            case "delete":
            case "deletePaths":
            case "fileClipboard":
            case "pastePaths":
            case "trashList":
            case "restoreTrash":
            case "workspaceContext":
            case "share":
            case "shareFile":
            case "openWith":
            case "previewImage":
            case "previewFilePage":
            case "previewMarkdown":
            case "aceOpenFile":
                return new PocWorkspace(activity).execute(method, args);

            // ---- 原生页兜底（Flutter 侧入口切过来后，这些是“去原生页”的唯一出口）----
            case "openLog":
                if (!com.jdkshen.aijspro.log.UnifiedLogNavigation.open(activity)) {
                    throw new IOException("无法打开统一日志页");
                }
                return Boolean.TRUE;
            case "engineSettings":
                // task-177：Miuix 设置页已退役；设置已全部在 Flutter 设置页，没有原生页可开。
                throw new IOException("设置已统一到 Flutter 设置页");
            case "openTerminal": {
                String path = args.optString("path", "").trim();
                File dir = path.isEmpty() ? new File(Pref.getScriptDirPath()) : new File(path);
                Intent intent = new Intent().setClassName(activity, TERMINAL_ACTIVITY)
                        .putExtra("working_directory", dir.getAbsolutePath());
                String backend = args.optString("backend", "app");
                if (!backend.matches("app|shizuku|adb")) throw new IllegalArgumentException("未知终端后端");
                intent.putExtra("backend", backend);
                activity.startActivity(intent);
                return Boolean.TRUE;
            }
            case "openEditor": {
                // “打开工作区”按钮：打开 AI.js Pro 新版多文件工作区（ProCodeEditorActivity），
                // 优先恢复上一次会话的活跃文件/标签；没有可打开文件时才退回原生工作区列表。
                File target = lastWorkspaceFile(activity);
                if (target != null) {
                    activity.startActivity(new Intent().setClassName(activity, EDITOR_ACTIVITY)
                            .putExtra("path", target.getAbsolutePath()));
                } else {
                    // task-177：没有可恢复文件时不再退回已退役的 Miuix 主界面，
                    // 直接把 Flutter 玻璃首页带回前台（用户从文件列表选文件）。
                    launch(activity, GLASS_ACTIVITY,
                            Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                }
                return Boolean.TRUE;
            }
            case "exitApp":
                activity.finishAffinity();
                return Boolean.TRUE;
            case "keepScreenOn": {
                boolean enabled = args.optBoolean("enabled", false);
                if (enabled) {
                    activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
                return Boolean.TRUE;
            }
            case "openUrl": {
                String url = args.optString("url", "");
                if (url.startsWith("file:///android_asset/")) {
                    activity.startActivity(new Intent(activity,
                            com.jdkshen.aijspro.ui.doc.DocumentationActivity.class)
                            .putExtra(com.jdkshen.aijspro.ui.doc.DocumentationActivity.EXTRA_URL, url));
                    return Boolean.TRUE;
                }
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    throw new IOException("不支持的链接");
                }
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                return Boolean.TRUE;
            }
            case "deviceState":
                return deviceState(activity);

            // ---- 示例库（task-129：下载已彻底禁用，恒返回空清单，示例页不出下载行）----
            case "sampleLibrary":
                return PocSamples.library(activity);

            // ---- MCP / 插件 / 示例 / 快捷方式（PocIntegration）------------------
            case "toolkitCall": {
                File toolkitRoot = new File(Pref.getScriptDirPath(), com.jdkshen.aijspro.mcp.McpSettings.INSTANCE.operationPath(activity));
                JSONObject payload = args.optJSONObject("arguments");
                com.google.gson.JsonObject parsed = new com.google.gson.JsonParser().parse(payload == null ? "{}" : payload.toString()).getAsJsonObject();
                com.google.gson.JsonObject result = com.jdkshen.aijspro.mcp.McpToolkitBridge.call(activity, toolkitRoot, args.optString("name", "toolkit_status"), parsed);
                if (result.has("ok") && !result.get("ok").getAsBoolean()) throw new IOException(result.getAsJsonObject("error").get("message").getAsString());
                return new JSONObject(result.toString());
            }
            case "androidToolchainStatus":
                return com.jdkshen.aijspro.autojs.build.NativeApkCompiler.toolchainStatus(activity);
            case "androidToolchainConfigure":
                return com.jdkshen.aijspro.autojs.build.NativeApkCompiler.configureToolchain(activity, args);
            case "androidGuestVmControl":
                return androidGuestVmControl(activity.getApplicationContext(), args);
            case "androidVmosControl":
                return androidVmosControl(activity.getApplicationContext(), args);
            case "mcpWorkspaceReview":
                return com.jdkshen.aijspro.mcp.McpWorkspaceReview.call(activity, args);
            case "mcpSkillLibrary":
                return com.jdkshen.aijspro.mcp.McpSkillLibrary.call(activity, args);
            case "mcpState":
            case "mcpSet":
            case "pluginStates":
            case "pluginSetEnabled":
            case "pluginIcon":
            case "shortcut":
            case "resetSample":
            case "copyExampleTree":
            case "sampleAction":
            case "openBuildPage":
            // ---- 玻璃打包页（PocPackaging）-----------------------------------
            // task-100：只读大小构成（漏登记会被当「未知方法」拒掉，Dart 侧静默吞掉 ⇒ 真机看不到那一行）
            case "apkBreakdown":
            // ---- 组件管理（task-145 / T2：只读列举 + 一键裁剪，不做下载）----------
            // task-100 教训：桥方法**两处登记**（这里 + PocIntegration 分发），少一处会被当未知方法拒掉
            case "componentsList":
            case "componentsTrim":
            // ---- 插件目录（task-131 batch B）----------------------------------
            case "pluginCatalog":
            case "pluginInstall":
            case "pluginInstallStatus":
            case "pluginUninstall":
            // task-131：「去设置」入口（用户主动点击才调；检查路径不会自动跳）
            case "openInstallPermissionSettings":
            // task-131：桌面快捷方式（可选入口，用户主动点击）
            case "createLauncherShortcut":
            case "projectLoad":
            case "projectSave":
            case "projectBuild":
            case "projectBuildStatus":
            case "projectSigningList":
            case "projectSigningAliases":
            case "projectSigningCreate":
            case "prepareSingleFile":
            case "projectBuildInstall":
            case "projectBuildShare":
            case "nativePackagingRequest":
            case "pendingAction":
                return PocIntegration.execute(activity, method, args);
            case "projectBuildList":
            case "projectBuildUpdate":
            case "projectBuildCancelInstall":
                return PocPackaging.execute(activity, method, args);

            // ---- 文件形态组件（task-153：files/components/<id>/ 的列表/安装/停用）----
            // ⚠️ 这三个**故意直接调 ComponentsBridge**，不经过 PocIntegration：PocIntegration 是 MCP
            // 反射路径的分发口，本任务的写作用域只有 ComponentsBridge / PocBridge / 桥文档，
            // 没有在那边登记（Flutter 侧不受影响）。以后要让 MCP 也能装组件，去
            // PocIntegration.execute 里加 case 即可，不要改这里。
            case "componentsFileList":
            case "componentsFileInstall":
            case "componentsFileDeactivate":
            // task-156：自动下载状态（同样直连 ComponentsBridge，理由同上：PocIntegration 是 MCP 反射路径的
            // 分发口，本次写作用域不含它；将来要让 MCP 也能读状态，去 PocIntegration.execute 加 case 即可）
            case "componentsAutoStatus":
                return ComponentsBridge.execute(activity, method, args);

            // ---- 系统选择器 / 网络（异步回复）----------------------------------
            case "androidVmDocument":
            case "importWorkspace":
            case "importPlugin":
            case "importResource":
            case "importCatalogResource":
            case "importProjectIcon":
            case "importProjectSigning":
            case "installPlugin":
                throw new IllegalStateException("异步桥方法不应走到同步分支");
            case "accessibilitySettings":
                AccessibilityServiceTool.goToAccessibilitySetting();
                return Boolean.TRUE;
            case "overlaySettings": {
                Intent intent;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName()));
                } else {
                    intent = appDetailsIntent(activity);
                }
                activity.startActivity(intent);
                return Boolean.TRUE;
            }
            case "storagePermission":
                requestStoragePermission(activity);
                return Boolean.TRUE;
            // ---- 系统服务（Shizuku / 修复无障碍 / 悬浮菜单，PocServices）----------
            case "shizukuState":
            case "shizukuOpen":
            case "repairAccessibility":
            case "floatingWindow":
                return PocServices.execute(activity, method, args);

            // ---- 应用信息（更新 / 关于 / 许可 / 编辑器字号，PocAppInfo）---------
            case "checkUpdate":
            case "updateSource":
            case "openIssueReport":
            case "openAbout":
            case "openLicenses":
            case "editorSettings":
            case "aboutInfo":
                return PocAppInfo.execute(activity, method, args);

            case "computerPluginState": {
                // F2：电脑/调试连接状态变化时推一条事件（只在变化时，且 Flutter 不在时是 no-op）。
                Object linkState = PocDeviceLink.state(activity);
                GlassFlutterActivity.emitDebugConnectionState(debugStateOf(linkState), null);
                return linkState;
            }
            case "computerPluginSet":
                throw new IllegalStateException("异步桥方法不应走到同步分支");

            // ---- 启动路径上会被调到、但 POC 只做内存/偏好实现 ----
            case "runtimePreferences":
                return runtimePreferences(activity, args);
            case "drawerPreferences":
                return drawerPreferences(activity, args);
            case "browserPreferences":
                return browserPreferences(activity, args);
            case "importRecords":
                return PocImportRecords.list(activity);
            default:
                // 源码复查 ①(1a)：先留一条日志再抛 —— 否则「方法没登记」在真机上只有 Dart 侧那层，难以定位。
                android.util.Log.w("GlassFlutterPoc", "PocBridge 未登记的方法（Flutter 路由名单缺）：" + method);
                throw new UnsupportedOperationException("POC 尚未实现桥方法：" + method);
        }
    }

    private static boolean hasGuestBootOptions(JSONObject args) {
        return args.has("virtualCpus") || args.has("graphics") || args.has("resolution") || args.has("memoryMiB");
    }

    private static Integer guestInteger(JSONObject args, String name) throws JSONException {
        if (!args.has(name)) return null;
        Object raw = args.get(name);
        if (raw instanceof Integer) return (Integer) raw;
        if (raw instanceof Long && ((Long) raw).longValue() == ((Long) raw).intValue()) return ((Long) raw).intValue();
        throw new IllegalArgumentException(name + " 必须是整数");
    }

    private enum AndroidGuestAction {
        STATUS, START, STOP, PAUSE, RESUME, SCREEN, TAP, SWIPE, KEY, CREATE, SELECT, RENAME, REMOVE, FLOAT, INSTALL_RUNTIME, DOWNLOAD_ROM, DIAGNOSE, FILES
    }

    private enum AndroidVmosAction {
        STATUS, CONNECT, DISCONNECT, SCREEN, TAP, SWIPE, KEY, FILES, FLOAT, DIAGNOSE, CAST_SETTINGS, DISPLAY_SETTINGS
    }

    private static JSONObject guestStatus(Context context, String backend) throws JSONException {
        JSONObject value = "internal".equals(backend)
                ? new JSONObject(AndroidGuestVm.status(context))
                : new JSONObject(com.jdkshen.aijspro.vm.VmosGuestVm.status());
        return value.put("overlayAllowed", android.provider.Settings.canDrawOverlays(context))
                .put("floating", GuestFloatWindow.isShowing(backend));
    }

    private static JSONObject guestFloat(Context context, String backend, JSONObject args) throws JSONException {
        boolean show = args.getBoolean("show");
        AndroidGuestVm.Target expected = "internal".equals(backend) && (args.has("instanceId") || args.has("sessionId"))
                ? guestTarget(context, args) : null;
        if (show) {
            if (!android.provider.Settings.canDrawOverlays(context)) {
                throw new IllegalStateException("请先允许 AI.js Pro 显示悬浮窗");
            }
            GuestFloatWindow.show(context, backend, expected);
        } else {
            GuestFloatWindow.hide(backend, expected);
        }
        return guestStatus(context, backend);
    }

    private static Object androidVmosControl(Context context, JSONObject args) throws JSONException {
        if (hasGuestBootOptions(args)) {
            throw new IllegalArgumentException("内存和显示模式仅可用于启动内置虚拟机");
        }
        AndroidVmosAction action = AndroidVmosAction.valueOf(args.getString("action").toUpperCase(Locale.ROOT));
        switch (action) {
            case STATUS:
                return guestStatus(context, "vmos");
            case FLOAT:
                return guestFloat(context, "vmos", args);
            case DIAGNOSE:
                return new JSONObject(com.jdkshen.aijspro.vm.GuestDiagnostics.probe(context, "vmos"));
            case CAST_SETTINGS:
            case DISPLAY_SETTINGS:
                return new JSONObject(new GuestTransfer(context, "vmos").openSettings(args.getString("action")));
            case FILES:
                return new JSONObject(new GuestTransfer(context, "vmos").list(args.optString("directory", "")));
            case CONNECT:
                return new JSONObject(com.jdkshen.aijspro.vm.VmosGuestVm.connect(context, args.getInt("port")));
            case DISCONNECT:
                return new JSONObject(com.jdkshen.aijspro.vm.VmosGuestVm.disconnect());
            case SCREEN:
                return Base64.encodeToString(com.jdkshen.aijspro.vm.VmosGuestVm.screen(context), Base64.NO_WRAP);
            case TAP:
                com.jdkshen.aijspro.vm.VmosGuestVm.tap(context, args.getInt("x"), args.getInt("y"));
                return true;
            case SWIPE:
                com.jdkshen.aijspro.vm.VmosGuestVm.swipe(context, args.getInt("x"), args.getInt("y"),
                        args.getInt("endX"), args.getInt("endY"));
                return true;
            case KEY:
                com.jdkshen.aijspro.vm.VmosGuestVm.key(context, args.getString("key"));
                return true;
            default:
                throw new IllegalArgumentException("未知的 VMOS+ 操作");
        }
    }

    private static AndroidGuestVm.Target guestTarget(Context context, JSONObject args) throws JSONException {
        return AndroidGuestVm.target(context, args.has("instanceId") ? args.getString("instanceId") : null,
                args.has("sessionId") ? args.getString("sessionId") : null);
    }

    private static Object androidGuestVmControl(Context context, JSONObject args) throws JSONException {
        String setting = args.optString("action");
        if ("guest_apps".equals(setting) || "guest_phone".equals(setting)) {
            AndroidGuestVm.Target pin = new AndroidGuestVm.Target(
                    args.getString("instanceId"), args.getString("sessionId"));
            return AndroidGuestVm.guestSettings(context, setting, pin, args.getString("op"),
                    args.optString("packageName"));
        }
        if ("guest_admin".equals(args.optString("action"))) {
            AndroidGuestVm.Target pin = new AndroidGuestVm.Target(
                    args.getString("instanceId"), args.getString("sessionId"));
            return AndroidGuestVm.guestAdmin(context, pin, args.getString("op"));
        }
        AndroidGuestAction action = AndroidGuestAction.valueOf(args.getString("action").toUpperCase(Locale.ROOT));
        if (args.has("virtualCpus")) throw new IllegalArgumentException("轻量运行时由系统调度 CPU");
        if (hasGuestBootOptions(args) && action != AndroidGuestAction.START) {
            throw new IllegalArgumentException("内存和显示模式仅可用于启动内置虚拟机");
        }
        switch (action) {
            case STATUS:
                return guestStatus(context, "internal");
            case FILES: {
                if (args.has("directory")) throw new IllegalArgumentException("轻量客体只支持固定的共享目录");
                AndroidGuestVm.Target pin = new AndroidGuestVm.Target(
                        args.getString("instanceId"), args.getString("sessionId"));
                Integer offset = guestInteger(args, "offset"), limit = guestInteger(args, "limit");
                return new JSONObject(new LiteGuestFiles(context, pin).list(offset == null ? 0 : offset, limit == null ? 80 : limit));
            }
            case FLOAT:
                return guestFloat(context, "internal", args);
            case DIAGNOSE:
                return new JSONObject(AndroidGuestVm.diagnostics(context));
            case INSTALL_RUNTIME:
            case DOWNLOAD_ROM:
                return new JSONObject(AndroidGuestVm.download(context, args.getString("action")));
            case CREATE:
            case SELECT:
            case RENAME:
            case REMOVE:
                return new JSONObject(AndroidGuestVm.profile(context, args.getString("action"),
                        args.optString("id", ""), args.optString("name", ""),
                        args.has("localeMode") ? args.getString("localeMode") : null));
            case START:
                return new JSONObject(AndroidGuestVm.startGuest(context,
                        guestInteger(args, "memoryMiB"), args.has("resolution") ? args.getString("resolution") : null,
                        args.has("instanceId") ? args.getString("instanceId") : null,
                        args.has("graphics") ? args.getString("graphics") : null));
            case STOP:
            case PAUSE:
            case RESUME:
                if (action != AndroidGuestAction.STOP && !args.has("instanceId")) {
                    throw new IllegalArgumentException("暂停或继续需要指定实例");
                }
                return new JSONObject(AndroidGuestVm.session(context, args.getString("action"), guestTarget(context, args)));
            case SCREEN:
                if (args.optBoolean("preview")) {
                    Object raw = args.get("sinceSeq");
                    if (!(raw instanceof Long || raw instanceof Integer))
                        throw new IllegalArgumentException("sinceSeq 必须是整数");
                    AndroidGuestVm.Target target = new AndroidGuestVm.Target(
                            args.getString("instanceId"), args.getString("sessionId"));
                    AndroidGuestVm.Preview preview = AndroidGuestVm.preview(context, target, ((Number) raw).longValue(), args.optBoolean("fast"));
                    JSONObject result = new JSONObject().put("frameSeq", preview.getFrameSeq())
                            .put("unchanged", preview.getPng() == null && preview.getJpeg() == null);
                    if (preview.getJpeg() != null)
                        result.put("jpeg", Base64.encodeToString(preview.getJpeg(), Base64.NO_WRAP));
                    if (preview.getPng() != null)
                        result.put("png", Base64.encodeToString(preview.getPng(), Base64.NO_WRAP));
                    return result;
                }
                byte[] png = AndroidGuestVm.screen(context, guestTarget(context, args));
                return Base64.encodeToString(png, Base64.NO_WRAP);
            case TAP:
                AndroidGuestVm.tap(context, args.getInt("x"), args.getInt("y"), guestTarget(context, args));
                return null;
            case SWIPE:
                AndroidGuestVm.swipe(context, args.getInt("x"), args.getInt("y"),
                        args.getInt("endX"), args.getInt("endY"), guestTarget(context, args));
                return null;
            case KEY:
                AndroidGuestVm.key(context, args.getString("key"), guestTarget(context, args));
                return null;
            default:
                throw new IllegalArgumentException("未知的 Android 虚拟机操作");
        }
    }

    private static final int STORAGE_PERMISSION_REQUEST = 0x53A7;

    /**
     * 申请存储权限。
     *
     * <p>本应用 targetSdk=28，Android 11+ 仍是 legacy storage（安装后 LEGACY_STORAGE allow）。
     * 这种情况下系统设置里的「所有文件访问」页面对 target&lt;30 的应用是不可授予的，
     * 真正需要的是运行时 READ/WRITE_EXTERNAL_STORAGE 授权；拿到后 legacy 模式下即可读写
     * /sdcard 任意目录。所以这里优先弹系统运行时授权框，而不是把用户带进死胡同。
     */
    private static void requestStoragePermission(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            boolean readGranted = activity.checkSelfPermission(
                    Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            // Android 13+ 的 WRITE_EXTERNAL_STORAGE 已废弃，不再要求。
            boolean writeGranted = Build.VERSION.SDK_INT >= 33 || activity.checkSelfPermission(
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean dirReadable = new File(Pref.getScriptDirPath()).canRead();
            if ((!readGranted || !writeGranted) && !dirReadable) {
                try {
                    activity.requestPermissions(new String[]{
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE
                    }, STORAGE_PERMISSION_REQUEST);
                    Log.i(TAG, "request storage runtime permission");
                    return;
                } catch (Throwable error) {
                    Log.w(TAG, "request storage permission failed", error);
                }
            }
        }
        if (hasStorageAccess(activity)) {
            return;
        }
        // 兜底：打开应用详情页（权限 → 文件和媒体），不再进不可用的「所有文件访问」页。
        try {
            activity.startActivity(appDetailsIntent(activity));
        } catch (Throwable ignored) {
            // 没有可打开的设置页时保持静默，界面会按未授权展示。
        }
    }

    private static JSONObject bootstrap(Activity activity) throws Exception {
        File scripts = new File(Pref.getScriptDirPath()).getCanonicalFile();
        File samples = SampleFiles.sampleRoot(activity).getCanonicalFile();
        return appearance(activity)
                .put("scripts", scripts.getPath())
                .put("samples", samples.getPath())
                .put("storagePermission", storageState(activity))
                .put("frontend", "dart-glass-poc")
                .put("runtime", "ai-js-pro / Flutter");
    }

    private static JSONObject appearance(Activity activity) throws JSONException {
        AppThemeRepository theme = AppThemeRepository.get(activity);
        return new JSONObject()
                .put("dark", theme.isDark())
                .put("themeMode", theme.getThemeMode());
    }

    private static JSONObject storageState(Activity activity) throws JSONException {
        boolean granted = hasStorageAccess(activity);
        // prompted=true：POC 不弹授权引导，交给原生权限流程。
        return new JSONObject().put("granted", granted).put("prompted", true).put("allFiles", granted);
    }

    private static boolean hasStorageAccess(Activity activity) {
        boolean granted = new File(Pref.getScriptDirPath()).canRead();
        if (!granted) {
            try {
                granted = activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable ignored) {
                granted = false;
            }
        }
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                granted = Environment.isExternalStorageManager();
            } catch (Throwable ignored) {
                granted = false;
            }
        }
        return granted;
    }

    private static boolean hasOverlayPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        try {
            return Settings.canDrawOverlays(context);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Intent appDetailsIntent(Context context) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.getPackageName()));
    }

    private static JSONObject deviceState(Activity activity) throws JSONException {
        boolean accessibility = false;
        try {
            accessibility = AccessibilityServiceTool.isAccessibilityServiceEnabled(activity);
        } catch (Throwable error) {
            Log.w(TAG, "accessibility state unavailable", error);
        }
        // task-54：无障碍处于开启状态即记录「用户开过」，供下次启动检测/自动恢复使用。
        if (accessibility && !Pref.isAccessibilityUserEnabled()) {
            Pref.setAccessibilityUserEnabled(true);
        }
        boolean shizukuAvailable = false;
        boolean shizukuAuthorized = false;
        try {
            shizukuAvailable = AccessibilityServiceTool.isShizukuAvailable();
            shizukuAuthorized = shizukuAvailable && AccessibilityServiceTool.hasShizukuPermission();
        } catch (Throwable error) {
            Log.w(TAG, "shizuku state unavailable", error);
        }
        return new JSONObject()
                .put("accessibilityEnabled", accessibility)
                // task-54：用户曾开启过但当前关闭 → 界面可显示「点击重新开启」非阻塞提示。
                .put("accessibilityUserEnabled", Pref.isAccessibilityUserEnabled())
                .put("accessibilityNeedsAttention", Pref.isAccessibilityUserEnabled() && !accessibility)
                .put("floatingWindowShowing", PocServices.floatingMenuShowing())
                .put("floatingUserEnabled", Pref.isFloatingMenuShown())
                .put("overlayGranted", hasOverlayPermission(activity))
                .put("shizukuAvailable", shizukuAvailable)
                .put("shizukuAuthorized", shizukuAuthorized)
                .put("storageGranted", hasStorageAccess(activity));
    }

    private static JSONObject runtimePreferences(Activity activity, JSONObject args) throws Exception {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        if (args.has("key")) {
            String key = args.optString("key", "");
            if (Arrays.asList(RUNTIME_NUMERIC).contains(key)) {
                int value = args.optInt("value", 0);
                int min = "logMaxBackups".equals(key) ? 0 : ("consoleMaxLogCount".equals(key) ? 256 : 4);
                int max = "logMaxBackups".equals(key) ? 100 : 1000000;
                if (value < min || value > max) {
                    throw new IOException("设置数值超出允许范围");
                }
                prefs.edit().putInt(key, value).apply();
            } else if ("stableMode".equals(key)) {
                Pref.setStableModeEnabled(args.optBoolean("value", false));
            } else if (Arrays.asList(RUNTIME_FLAGS).contains(key)) {
                prefs.edit().putBoolean(key, args.optBoolean("value", false)).apply();
            } else if ("key_script_dir_path".equals(key)) {
                scriptsRoot(activity, new JSONObject().put("path", args.getString("value")));
            } else if (Node24Tools.NPM_REGISTRY_KEY.equals(key)) {
                Node24Tools.setNpmRegistry(activity, args.getString("value"));
            } else {
                throw new IOException("未知的运行设置");
            }
        }
        JSONObject result = new JSONObject()
                .put("consoleMaxLogCount", prefs.getInt("consoleMaxLogCount", 1000))
                .put("logMaxFileSize", prefs.getInt("logMaxFileSize", 1024))
                .put("logMaxBackups", prefs.getInt("logMaxBackups", 5))
                .put("consoleInitialReadFileSize", prefs.getInt("consoleInitialReadFileSize", 256))
                .put("stableMode", Pref.isStableModeEnabled());
        for (String flag : RUNTIME_FLAGS) {
            result.put(flag, prefs.getBoolean(flag, false));
        }
        result.put(Node24Tools.NPM_REGISTRY_KEY, Node24Tools.npmRegistry(activity));
        result.put("key_script_dir_path", Pref.getScriptDirPath());
        return result;
    }

    private static JSONObject drawerPreferences(Activity activity, JSONObject args) throws JSONException {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_GLASS, Context.MODE_PRIVATE);
        JSONObject value = args.optJSONObject("value");
        if (value == null) {
            return new JSONObject(prefs.getString("drawer.developer", "{}"));
        }
        JSONObject stored = new JSONObject()
                .put("remoteDebug", value.optBoolean("remoteDebug", false))
                .put("keepScreenOn", value.optBoolean("keepScreenOn", false))
                .put("devPluginTipDismissed", value.optBoolean("devPluginTipDismissed", false));
        prefs.edit().putString("drawer.developer", stored.toString()).apply();
        return stored;
    }

    private static JSONObject browserPreferences(Activity activity, JSONObject args) throws JSONException {
        String profile = args.optString("profile", "");
        if (!"scripts".equals(profile) && !"samples".equals(profile)) {
            throw new JSONException("无效的目录配置");
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_GLASS, Context.MODE_PRIVATE);
        JSONObject value = args.optJSONObject("value");
        if (value != null) {
            prefs.edit().putString("browser." + profile, value.toString()).apply();
            return value;
        }
        return new JSONObject(prefs.getString("browser." + profile, "{}"));
    }

    private static Object setTheme(Activity activity, JSONObject args) {
        AppThemeRepository theme = AppThemeRepository.get(activity);
        theme.setThemeMode(requestedThemeMode(args));
        if (activity instanceof GlassFlutterActivity) {
            ((GlassFlutterActivity) activity).updateWindowBackground(theme.isDark());
        }
        return Boolean.TRUE;
    }

    private static int requestedThemeMode(JSONObject args) {
        if (!args.has("themeMode")) {
            return args.optBoolean("dark", false) ? 2 : 1;
        }
        Object value = args.opt("themeMode");
        if (value instanceof Number) {
            double mode = ((Number) value).doubleValue();
            if (mode == 0 || mode == 1 || mode == 2) return (int) mode;
        }
        throw new IllegalArgumentException("themeMode 必须为数字 0、1 或 2");
    }

    /**
     * 工作区入口要打开“上一次会话”的那份文件（编辑器自己的规则：启动文件获得焦点，
     * 其余标签从会话恢复）。顺序：active_tab → open_tabs → 脚本目录里第一个 .js。
     */
    private static File lastWorkspaceFile(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences(EDITOR_PREFS, Context.MODE_PRIVATE);
        File last = readableFile(prefs.getString("active_tab", null));
        if (last != null) {
            return last;
        }
        try {
            JSONArray tabs = new JSONArray(prefs.getString("open_tabs", "[]"));
            for (int i = 0; i < tabs.length(); i++) {
                File candidate = readableFile(tabs.optString(i, ""));
                if (candidate != null) {
                    return candidate;
                }
            }
        } catch (Throwable ignored) {
        }
        return firstScript(new File(Pref.getScriptDirPath()), 0);
    }

    private static File readableFile(String path) {
        if (path == null || path.trim().isEmpty()) {
            return null;
        }
        try {
            File file = new File(path).getCanonicalFile();
            File root = new File(Pref.getScriptDirPath()).getCanonicalFile();
            return within(file, root) && file.isFile() && file.canRead() ? file : null;
        } catch (IOException error) {
            return null;
        }
    }

    private static File firstScript(File directory, int depth) {
        if (directory == null || depth > 3) {
            return null;
        }
        File[] children = directory.listFiles();
        if (children == null) {
            return null;
        }
        Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        File firstDirectory = null;
        for (File child : children) {
            String name = child.getName();
            if (name.startsWith(".")) {
                continue;
            }
            if (child.isFile() && name.toLowerCase(Locale.ROOT).matches(".+\\.(js|mjs)")) {
                return child;
            }
            if (child.isDirectory() && firstDirectory == null) {
                firstDirectory = child;
            }
        }
        return firstScript(firstDirectory, depth + 1);
    }

    private static void launch(Activity activity, String className, Integer flags) {
        Intent intent = new Intent().setClassName(activity, className);
        if (flags != null) {
            intent.addFlags(flags);
        }
        activity.startActivity(intent);
    }

    private static JSONObject scriptsRoot(Activity activity, JSONObject args) throws Exception {
        if (args.has("browse")) {
            if (args.has("path") || !(args.get("browse") instanceof String))
                throw new IOException("浏览目录不能同时修改脚本路径");
            File storage = Environment.getExternalStorageDirectory().getCanonicalFile();
            ScriptDirectory.Listing listing = ScriptDirectory.browse(args.getString("browse"), storage,
                    new File(Pref.getScriptDirPath()), SampleFiles.sampleRoot(activity),
                    args.optBoolean("showHidden"), args.has("newFolder") ? args.getString("newFolder") : null,
                    MAX_ENTRIES);
            return new JSONObject().put("path", listing.directory.getPath()).put("saved", false)
                    .put("base", listing.base.getPath()).put("storage", storage.getPath())
                    .put("writable", listing.directory.canWrite()).put("truncated", listing.truncated)
                    .put("folders", new JSONArray(listing.folders));
        }
        if (args.has("path")) {
            if (!(args.get("path") instanceof String)) throw new IOException("脚本目录必须是文字路径");
            if (args.has("expectedRoot") && !new File(Pref.getScriptDirPath()).getCanonicalPath()
                    .equals(args.getString("expectedRoot"))) throw new IOException("脚本目录已更改，请重新选择");
            File directory = ScriptDirectory.prepare(args.getString("path"),
                    android.os.Environment.getExternalStorageDirectory(), SampleFiles.sampleRoot(activity));
            Pref.setScriptDirPath(directory.getPath());
        }
        return new JSONObject().put("path", Pref.getScriptDirPath()).put("saved", args.has("path"));
    }

    private static JSONArray list(Activity activity, JSONObject args) throws Exception {
        File scripts = new File(Pref.getScriptDirPath()).getCanonicalFile();
        File samples = SampleFiles.sampleRoot(activity).getCanonicalFile();
        if (!scripts.exists() && !scripts.mkdirs() && !scripts.isDirectory()) {
            throw new IOException("无法创建脚本目录，请允许存储访问");
        }
        String owner = args.optString("owner", "default");
        if (!"scripts".equals(owner) && !"samples".equals(owner) && !"default".equals(owner)) {
            throw new IOException("目录请求来源无效");
        }
        String rawPath = args.optString("path", "").trim();
        File directory = rawPath.isEmpty() ? scripts : new File(rawPath).getCanonicalFile();
        boolean inScripts = within(directory, scripts);
        boolean inSamples = within(directory, samples);
        if (!inScripts && !inSamples) {
            throw new IOException("目录不在 POC 允许的工作区内");
        }
        if (!directory.isDirectory()) {
            throw new IOException("目录已经不存在，请返回上一级");
        }
        String query = args.optString("query", "").trim();
        if (query.length() > 256) {
            throw new IOException("搜索表达式不能超过 256 个字符");
        }
        boolean showHidden = args.optBoolean("showHidden", false);
        List<JSONObject> files = new ArrayList<>();
        for (File child : com.jdkshen.aijspro.storage.file.WorkspaceListing.read(directory, query,
                args.optBoolean("regex", false), args.optBoolean("recursive", false), showHidden, MAX_ENTRIES)) {
            String name = child.getName();
            // Snapshot metadata once, rather than stat() on every sort comparison.
            boolean isDirectory = child.isDirectory();
            files.add(new JSONObject()
                    .put("name", name)
                    .put("path", child.getAbsolutePath())
                    .put("relativePath", child.getAbsolutePath().substring(directory.getPath().length() + 1))
                    .put("directory", isDirectory)
                    .put("project", isDirectory && new File(child, "project.json").isFile())
                    .put("size", child.length())
                    .put("modified", child.lastModified()));
        }
        Collections.sort(files, (a, b) -> {
            if (a.optBoolean("directory") != b.optBoolean("directory")) {
                return a.optBoolean("directory") ? -1 : 1;
            }
            return a.optString("name").compareToIgnoreCase(b.optString("name"));
        });
        JSONArray values = new JSONArray();
        for (JSONObject file : files) {
            values.put(file);
        }
        return values;
    }

    private static boolean within(File file, File root) {
        String path = file.getPath();
        String base = root.getPath();
        return path.equals(base) || path.startsWith(base + File.separator);
    }

    // ---- 任务页「查看该任务日志」：按 name/token 找该脚本最近一次运行日志 ----------

    /**
     * 「该任务最近一次运行日志」：可按 {@code name}（任务页任务名）或 {@code token}
     * （任务页 token，如 script:3；桥自动映射到正在跑的任务名）过滤。
     *
     * <p>找不到对应文件时返回空 content（任务页显示"暂无该任务日志"），不影响原 logs 行为。
     */
    private static Object logsForTask(Activity activity, JSONObject args) throws Exception {
        String name = sanitizeTaskKey(args.optString("name", ""));
        String token = sanitizeTaskKey(args.optString("token", ""));
        if (name.isEmpty() && token.isEmpty()) {
            // Flutter 侧把 token 以 JSON null 传下来（普通「运行日志」页没有任务 token）：
            // 行为退回原来的「最近一次脚本运行日志」，保持不变。
            return PocRuntime.execute(activity, "logs", args);
        }
        if (name.isEmpty()) {
            name = scriptNameForToken(token);
        }
        File log = name.isEmpty() ? null : findLogFileByName(activity, name);
        if (log == null) {
            return new JSONObject().put("content", "").put("truncated", false)
                    .put("length", 0L).put("start", 0L).put("end", 0L)
                    .put("name", name).put("path", "").put("modified", 0L);
        }
        JSONObject result = readLogTail(log, args);
        return result.put("name", log.getName())
                .put("path", log.getAbsolutePath())
                .put("modified", log.lastModified());
    }

    /** 运行中任务 token → 脚本名（:script/:native 用公开 runningTasks 快照；main 取主进程执行名）。 */
    private static String scriptNameForToken(String token) {
        if (token == null || token.isEmpty()) {
            return "";
        }
        try {
            JSONArray scriptTasks = PocScriptHost.runningTasks();
            for (int i = 0; i < scriptTasks.length(); i++) {
                JSONObject task = scriptTasks.optJSONObject(i);
                if (task != null && token.equals(task.optString("token", ""))) {
                    return task.optString("name", "");
                }
            }
            JSONArray nativeTasks = PocNativeRunner.runningTasks();
            for (int i = 0; i < nativeTasks.length(); i++) {
                JSONObject task = nativeTasks.optJSONObject(i);
                if (task != null && token.equals(task.optString("token", ""))) {
                    return task.optString("name", "");
                }
            }
            if (LIVE_TOKEN_MAIN.equals(token) || "main".equals(token)) {
                return mainScriptName();
            }
        } catch (Throwable error) {
            Log.w(TAG, "token 到脚本名映射失败", error);
        }
        return "";
    }

    /** 最近日志（新→旧）里按脚本名找该脚本最近一次运行日志文件（跳过 app-crash*.log）。 */
    private static File findLogFileByName(Activity activity, String name) {
        try {
            String needle = name.toLowerCase(Locale.ROOT);
            int dot = needle.lastIndexOf('.');
            String base = dot > 0 ? needle.substring(0, dot) : needle;
            List<File> recent =
                    com.stardust.autojs.core.console.ScriptRunLog.listRecent(activity, 80);
            for (File file : recent) {
                if (file == null || !file.isFile()) {
                    continue;
                }
                String fileName = file.getName().toLowerCase(Locale.ROOT);
                if (fileName.startsWith(
                        com.stardust.autojs.core.console.ScriptRunLog.CRASH_FILE_PREFIX)) {
                    continue;
                }
                if (fileName.contains(needle) || (!base.isEmpty() && fileName.contains(base))) {
                    return file;
                }
            }
            return null;
        } catch (Throwable error) {
            Log.w(TAG, "按名查找运行日志失败", error);
            return null;
        }
    }

    /** 读日志尾部窗口（与 PocRuntime.logs 同契约：content/truncated/length/start/end；支持 from/end/window）。 */
    private static JSONObject readLogTail(File log, JSONObject args) throws Exception {
        long window = args.has("window") ? args.getLong("window") : 262144L;
        long end = args.has("end") ? args.getLong("end") : 0L;
        window = Math.max(4096L, Math.min(8L * 1024 * 1024, window));
        end = Math.max(0L, end);
        try (java.io.RandomAccessFile input = new java.io.RandomAccessFile(log, "r")) {
            long length = input.length();
            long stop = Math.max(0L, length - end);
            long start;
            boolean incremental = args.has("from");
            if (incremental) {
                start = args.getLong("from");
                if (start < 0L || start > stop) {
                    start = Math.max(0L, stop - window);
                }
            } else {
                start = Math.max(0L, stop - window);
            }
            if (start >= stop) {
                return new JSONObject().put("content", "").put("truncated", false)
                        .put("length", length).put("start", stop).put("end", stop)
                        .put("appended", true);
            }
            input.seek(start);
            byte[] bytes = new byte[(int) (stop - start)];
            input.readFully(bytes);
            String content = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            if (incremental) {
                int newline = content.lastIndexOf('\n');
                if (newline >= 0 && stop < length) {
                    content = content.substring(0, newline + 1);
                    stop = start + content.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8).length;
                }
            } else {
                if (start > 0L) {
                    int newline = content.indexOf('\n');
                    if (newline >= 0) {
                        content = content.substring(newline + 1);
                    }
                }
                if (stop < length) {
                    int newline = content.lastIndexOf('\n');
                    if (newline >= 0) {
                        content = content.substring(0, newline + 1);
                    }
                }
            }
            return new JSONObject().put("content", content).put("truncated", start > 0L)
                    .put("length", length).put("start", start).put("end", stop)
                    .put("incremental", incremental).put("window", window);
        }
    }

    // ---- 统一实时日志流（HostConsoleSink：主进程脚本 + :script + :native） ----------

    /** 主进程脚本在统一流里的 token（:script/:native 用协议 token 原值）。 */
    private static final String LIVE_TOKEN_MAIN = "main";

    /** liveLogs 行时间戳格式：与 ScriptRunLog / Flutter parseLogItems 的行格式一致。 */
    private static final java.text.SimpleDateFormat LIVE_TIME_FORMAT =
            new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault());


    /**
     * 实时统一流：从 {@link HostConsoleSink} 取最近/增量行（主进程脚本 + :script + :native 汇总）。
     *
     * <p>参数（全部可选）：{@code since}（上次返回的 version，用于增量）、{@code maxLines}
     * （默认 800，上限 2000）、{@code token}（任务页过滤，如 {@code "script:3"} /
     * {@code "native:3"} / {@code "main"}；空 = 全部）。
     *
     * <p>返回：{@code {content, count, version, running, lines, token}}。
     * {@code content} 每行格式 {@code HH:mm:ss.SSS [I] 脚本名: 正文}，Flutter LogPage 的
     * parseLogItems 可直接解析（等级着色/6 档过滤/搜索照旧）；{@code version} 传回下次 since。
     */
    private static Object liveLogs(JSONObject args) {
        HostConsoleSink.ensureMainConsoleTap();
        long since = Math.max(0L, args.optLong("since", 0L));
        int maxLines = args.has("maxLines")
                ? args.optInt("maxLines", 800) : args.optInt("window", 800);
        if (maxLines <= 0) maxLines = 800;
        if (maxLines > HostConsoleSink.MAX_BUFFER_LINES) {
            maxLines = HostConsoleSink.MAX_BUFFER_LINES;
        }
        String token = normalizeLiveToken(sanitizeTaskKey(args.optString("token", "")));
        com.jdkshen.aijspro.log.ConsoleLogBuffer.Page<HostConsoleSink.Entry> page =
                HostConsoleSink.pageSince(since, maxLines, token, args.optLong("generation", -1L));
        List<HostConsoleSink.Entry> entries = page.entries;
        StringBuilder content = new StringBuilder();
        // Older bridge clients retain the structured payload by default. The
        // Flutter log viewer consumes only text and opts out of duplicate rows.
        JSONArray structured = args.optBoolean("textOnly", false) ? null : new JSONArray();
        try {
            for (HostConsoleSink.Entry entry : entries) {
                if (content.length() > 0) {
                    content.append('\n');
                }
                content.append(formatLiveLine(entry));
                if (structured != null) structured.put(new JSONObject()
                        .put("seq", entry.seq)
                        .put("token", entry.token)
                        .put("name", entry.name)
                        .put("level", entry.level)
                        .put("levelName", levelName(entry.level))
                        .put("time", entry.time)
                        .put("line", entry.line));
            }
            return new JSONObject()
                    .put("content", content.toString())
                    .put("entries", structured)
                    .put("count", page.count)
                    .put("version", page.version)
                    .put("generation", page.generation)
                    .put("headVersion", page.headVersion)
                    .put("more", page.more)
                    .put("reset", page.reset)
                    .put("truncated", page.truncated)
                    .put("running", isAnyScriptRunning())
                    .put("returned", entries.size())
                    .put("token", token);
        } catch (Throwable error) {
            throw new IllegalStateException("实时日志组包失败", error);
        }
    }

    /** 清空统一实时流缓冲（只清 HostConsoleSink，不影响已落盘的运行日志文件）。 */
    private static Object clearLiveLogs() {
        HostConsoleSink.clear();
        try {
            return new JSONObject().put("cleared", true)
                    .put("generation", HostConsoleSink.generation())
                    .put("version", HostConsoleSink.version());
        } catch (Throwable error) {
            throw new IllegalStateException("清空实时日志失败", error);
        }
    }

    /**
     * token 参数归一化：接受任务页展示形态 "script:3"/"native:3"（原样传给 HostConsoleSink 的
     * 匹配器，它会同时兼容上游可能写入的裸 token "3"）、协议原始 token，及 "main"。
     */
    private static String normalizeLiveToken(String raw) {
        if (raw == null) {
            return "";
        }
        String token = raw.trim();
        if ("main-process".equals(token) || "mainProcess".equals(token)) {
            return LIVE_TOKEN_MAIN;
        }
        return token;
    }

    /** Flutter 的 JSON null 经 bridge 传过来会变成字符串 "null"；统一当空处理。 */
    private static String sanitizeTaskKey(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if ("null".equalsIgnoreCase(value) || "undefined".equalsIgnoreCase(value)) {
            return "";
        }
        return value;
    }

    private static String formatLiveLine(HostConsoleSink.Entry entry) {
        return HostConsoleSink.formatLine(entry);
    }

    private static String levelChar(int level) {
        switch (level) {
            case Log.VERBOSE:
                return "V";
            case Log.DEBUG:
                return "D";
            case Log.INFO:
                return "I";
            case Log.WARN:
                return "W";
            case Log.ERROR:
                return "E";
            case Log.ASSERT:
                return "A";
            default:
                return "I";
        }
    }

    private static String levelName(int level) {
        switch (level) {
            case Log.VERBOSE:
                return "TRACE";
            case Log.DEBUG:
                return "DEBUG";
            case Log.INFO:
                return "INFO";
            case Log.WARN:
                return "WARN";
            case Log.ERROR:
                return "ERROR";
            case Log.ASSERT:
                return "FATAL";
            default:
                return "INFO";
        }
    }

    /** 主进程 / :script / :native 任一有脚本在跑即为 true（任务页/日志页状态用）。 */
    private static boolean isAnyScriptRunning() {
        return !runningMainExecutions().isEmpty()
                || PocScriptHost.runningTasks().length() > 0
                || PocNativeRunner.runningTasks().length() > 0
                || PocNode24Jobs.snapshot().length() > 0;
    }

    /** 主进程里正在跑的脚本执行（数量少，遍历一次没开销）。 */
    private static List<ScriptExecution> runningMainExecutions() {
        try {
            AutoJs autojs = AutoJs.getInstance();
            if (autojs == null || autojs.getScriptEngineService() == null) {
                return Collections.emptyList();
            }
            java.util.Collection<ScriptExecution> executions =
                    autojs.getScriptEngineService().getScriptExecutions();
            return executions == null ? Collections.<ScriptExecution>emptyList()
                    : new ArrayList<>(executions);
        } catch (Throwable error) {
            return Collections.emptyList();
        }
    }

    private static String mainScriptName() {
        List<ScriptExecution> executions = runningMainExecutions();
        if (executions.size() != 1) return "";
        com.stardust.autojs.script.ScriptSource source = executions.get(0).getSource();
        String name = source == null ? "" : source.getName();
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }


}
