package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.autojs.AutoJs;
import com.jdkshen.aijspro.external.ScriptIntents;
import com.jdkshen.aijspro.external.foreground.ForegroundService;
import com.jdkshen.aijspro.flutterpoc.nativeproc.NativeProjectDetector;
import com.jdkshen.aijspro.flutterpoc.nativeproc.PocNativeRunner;
import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.jdkshen.aijspro.flutterpoc.scriptproc.ScriptFailureLog;
import com.jdkshen.aijspro.timing.IntentTask;
import com.jdkshen.aijspro.timing.TimedTask;
import com.jdkshen.aijspro.timing.TimedTaskManager;
import com.jdkshen.aijspro.ui.timing.TimedTaskSettingActivity;
import com.stardust.autojs.core.console.ScriptRunLog;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.ScriptSource;
import com.stardust.pio.PFiles;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 运行桥：运行脚本/项目、运行中与定时任务列表、停止/取消任务、读取运行日志、
 * 打开定时任务设置。数据源全部用 ai-js-pro 自己的引擎与任务管理（不再反射原厂类）。
 *
 * <p>Phase1 P1 路由（见 {@link #runFile}）：{@code "ui";} 与 {@code "auto";} 执行模式脚本也走
 * {@code :script} 宿主进程（门控 {@link #isAutoInScriptEnabled()} 关闭时 auto 留主进程）；
 * 使用本机截图/投屏能力的图色脚本留在主进程（隔离进程没有本地 MediaProjection 帧）；
 * 只有<b>项目运行</b>（{@code runProject}，或直接运行 project.json 声明的入口——含嵌套入口）
 * 里的 native 项目才走 Phase0 的 {@code :native}；其余脚本（含所有单文件 .js）默认走
 * {@code :script} 宿主进程（{@link PocScriptHost}），:script 不可用时回退主进程引擎。
 * 任务列表/停止仍然统一走本类，token 用 {@code "script:<id>"} / {@code "native:<id>"} /
 * 纯数字（主进程引擎）区分。
 */
final class PocRuntime {

    private static final String TAG = "GlassFlutterPoc";

    /**
     * Phase1 P1 AUTO 门控：task-159 起默认 {@code true}（auto 执行模式脚本也走 :script）。
     * 关掉后 {@code "auto";} 脚本留主进程旧路径；可用 {@link #setAutoInScriptEnabled(boolean)} 切换。
     */
    private static volatile boolean sAutoInScriptEnabled = true; // task-159：Rhino :script 无障碍代理接入后默认启用

    // ---- task-165：Flutter 触发的脚本运行也保持前台通知（带「停止脚本」按钮） ----
    private static final AtomicInteger sForegroundLeases = new AtomicInteger();
    private static Handler sForegroundHandler;
    private static final long FOREGROUND_CHECK_INTERVAL_MS = 3000L;

    /** 脚本运行前调用：首个 lease 会拉起 ForegroundService（通知内容区带停止脚本按钮）。 */
    private static void acquireForegroundLease(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (app == null) {
            app = context;
        }
        try {
            if (ForegroundService.acquireExecutionLease(app)) {
                sForegroundLeases.incrementAndGet();
                scheduleForegroundLeaseCheck(app);
            }
        } catch (Throwable error) {
            Log.w(TAG, "获取前台通知 lease 失败", error);
        }
    }

    private static void releaseForegroundLeases(Context context) {
        int leases = sForegroundLeases.getAndSet(0);
        if (leases <= 0 || context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (app == null) {
            app = context;
        }
        for (int i = 0; i < leases; i++) {
            try {
                ForegroundService.releaseExecutionLease(app);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 轮询宿主进程任务数：脚本自然结束后主动收掉通知，避免「没在跑却一直提示运行中」。 */
    private static void scheduleForegroundLeaseCheck(Context context) {
        if (sForegroundLeases.get() <= 0) {
            return;
        }
        if (sForegroundHandler == null) {
            sForegroundHandler = new Handler(Looper.getMainLooper());
        }
        sForegroundHandler.postDelayed(() -> {
            if (sForegroundLeases.get() <= 0) {
                return;
            }
            if (runningScriptCount() == 0) {
                releaseForegroundLeases(context);
            } else {
                scheduleForegroundLeaseCheck(context);
            }
        }, FOREGROUND_CHECK_INTERVAL_MS);
    }

    /** 宿主进程（:script + :native）里正在跑的脚本数；主进程引擎自己的脚本由 ScriptExecutionGlobalListener 管 lease。 */
    private static int runningScriptCount() {
        int count = 0;
        try {
            count += PocScriptHost.runningTasks().length();
        } catch (Throwable error) {
            Log.w(TAG, "读取 :script 任务数失败", error);
        }
        try {
            count += PocNativeRunner.runningTasks().length();
        } catch (Throwable error) {
            Log.w(TAG, "读取 :native 任务数失败", error);
        }
        return count;
    }


    static {
        // Phase1 第一批兜底：:script 报「暂存失败」时回退主进程旧路径执行（由 PocScriptHost 回调）。
        PocScriptHost.setLegacyRunner(PocRuntime::runLegacyInMainProcess);
        // task-167：主进程登记 :node24 的 uiScript 任务（广播推送），任务页/停止全部要能看到并停掉。
        Context context = com.stardust.app.GlobalAppContext.get();
        PocNode24Jobs.installIfNeeded(context);
        recoverHosts(context);
    }

    /** AUTO 脚本是否也路由到 :script（默认 false 保持 Phase1 第一批行为；P1 验收后打开）。 */
    public static boolean isAutoInScriptEnabled() {
        return sAutoInScriptEnabled;
    }

    /** 打开/关闭 AUTO 门控（调试或 P1 验收后由 Lead 统一打开）。 */
    public static void setAutoInScriptEnabled(boolean enabled) {
        sAutoInScriptEnabled = enabled;
    }

    /** The main process can be restarted while a started service still owns live scripts. */
    private static void recoverHosts(Context context) {
        if (context == null || !com.jdkshen.aijspro.external.HostProcess.isMain(context)) return;
        boolean script = false, nativeHost = false;
        try {
            android.app.ActivityManager manager = (android.app.ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            List<android.app.ActivityManager.RunningAppProcessInfo> processes =
                    manager == null ? null : manager.getRunningAppProcesses();
            if (processes == null) {
                script = nativeHost = true;
            } else {
                for (android.app.ActivityManager.RunningAppProcessInfo process : processes) {
                    if (process == null || process.uid != android.os.Process.myUid()) continue;
                    script |= (context.getPackageName() + ":script").equals(process.processName);
                    nativeHost |= (context.getPackageName() + ":native").equals(process.processName);
                }
            }
        } catch (RuntimeException unavailable) {
            // A missing process list is not proof that no host survived.
            script = nativeHost = true;
        }
        if (script) PocScriptHost.recover(context);
        if (nativeHost) PocNativeRunner.recover(context);
    }

    private PocRuntime() {
    }

    static Object execute(Activity activity, String method, JSONObject args) throws Exception {
        switch (method) {
            case "run":
                String requestedPath = args.getString("path");
                File candidate = ScriptFailureLog.submit(requestedPath,
                        () -> new File(requestedPath).getCanonicalFile());
                if (candidate.isFile() && com.jdkshen.aijspro.ui.editor.NativeLayoutFiles.accepts(candidate)) {
                    activity.startActivity(com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity.intent(activity,candidate)
                            .putExtra(com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity.EXTRA_DESIGN_LAYOUT,true));
                    return Boolean.TRUE;
                }
                runScript(activity, requestedPath);
                return Boolean.TRUE;
            case "runProject":
                runProject(activity, args.getString("path"));
                return Boolean.TRUE;
            case "hostedRun":
                com.jdkshen.aijspro.mcp.ManualViewHost.launch(activity, new File(args.getString("path")));
                return Boolean.TRUE;
            case "floatRun":
                return PocFloatingBar.show(activity, args.getString("path"));
            case "tasks":
                return tasks();
            case "stopTasks":
                return stopTasks(args.optJSONArray("tokens"));
            case "cancelTask":
                return stopTasks(new JSONArray().put(args.getString("token")));
            case "stopAllScripts":
                return requestStopAllScripts(activity);
            case "logs":
                return logs(activity, args);
            case "timedTask":
                return openTimedTaskSetting(activity, args.getString("path"));
            default:
                throw new UnsupportedOperationException("POC 尚未实现运行桥方法：" + method);
        }
    }

    // ---- 运行 ------------------------------------------------------------

    /**
     * 主进程统一运行入口（单文件）：桥 {@code run}、悬浮控制条 ▶ 以及其它主进程页面都走这里。
     *
     * <p>先做脚本文件校验，再按 {@link #runFile(Context, File, File, boolean)} 的路由执行；路由只在
     * 这一处决定，避免「桥上一套、悬浮条一套」打架。
     *
     * <p><b>Phase1 真机回归修复</b>：单文件脚本默认<b>不做</b> NativeProjectDetector 递归检测 ——
     * 以前把脚本父目录当项目扫，{@code /sdcard/脚本} 里别处的 .so/.dex 会让普通 .js 被误判成
     * native 项目，进 :native 后 staging 要复制整棵目录（超 256MB 直接失败）。只有「该文件是
     * 某个 project.json 声明的入口（canonical 比较，含 src/main.js 这样的嵌套入口）」才按项目
     * 路由（允许 native 检测、套项目首选引擎）；项目内未声明的松散兄弟脚本仍按散装脚本走。
     *
     * @param context 任意 Context（Activity/Application 均可；内部只用于绑定宿主进程与提示）
     * @param path    脚本路径（可为相对路径，内部转 canonical）
     */
    static String runScript(Context context, String path) throws IOException {
        return runScript(context, path, com.jdkshen.runtime.contract.RunRequest.Origin.FILE);
    }

    static String runScript(Context context, String path, com.jdkshen.runtime.contract.RunRequest.Origin origin) throws IOException {
        return ScriptFailureLog.submit(path, () -> startScript(context, path, origin));
    }

    private static String startScript(Context context, String path,
                                     com.jdkshen.runtime.contract.RunRequest.Origin origin) throws IOException {
        return startScript(context, path, origin, null);
    }

    static String runFromController(Context context, String path, String options) throws IOException {
        return ScriptFailureLog.submit(path, () -> startScript(context, path,
                com.jdkshen.runtime.contract.RunRequest.Origin.FLOATING, options));
    }

    private static String startScript(Context context, String path,
                                     com.jdkshen.runtime.contract.RunRequest.Origin origin, String options) throws IOException {
        File file = new File(path).getCanonicalFile();
        if (!file.isFile()) {
            throw new IOException("脚本文件不存在：" + file.getName());
        }
        if (!com.jdkshen.aijspro.model.script.WorkspaceScriptSource.runnable(file)) {
            throw new IOException("请选择 JavaScript、录制脚本或 XML 布局");
        }
        File parent = file.getParentFile();
        String extension = com.jdkshen.aijspro.model.script.WorkspaceScriptSource.extension(file);
        if ("auto".equals(extension) || "xml".equals(extension)) {
            acquireForegroundLease(context);
            return PocScriptHost.run(context, file, parent, null, origin);
        }
        // 只有「被某个 project.json 的 main 声明为入口」才按项目路由（含嵌套入口 src/main.js）；
        // 项目内未声明的松散兄弟脚本仍按散装脚本，不做 native 递归检测、不套同目录 project.json。
        PocProjectEntry entry = PocProjectEntry.find(file);
        // 项目入口按原项目根 + 配置 main 规范化相对 key 解析首选引擎；工作目录也用项目根
        // （嵌套入口的相对 import / 资源路径与「运行项目」一致）。
        return runFile(context, file, entry == null ? parent : entry.root, entry != null,
                entry == null ? null : entry.preferredEngine, origin, options);
    }

    /**
     * 统一执行路由（Phase1 第一批，按优先级）：
     * <ol>
     *   <li>{@code "ui";} 执行模式脚本 → {@code :script} 宿主进程（Activity 与执行登记同在该宿主）；</li>
     *   <li><b>项目运行</b>（{@code projectMode=true}）且是 native 项目（含 .so/.dex）
     *       → Phase0 的 {@code :native} 隔离进程 {@link PocNativeRunner}；</li>
     *   <li>其余调用本机截图/投屏能力的脚本（{@link ScreenCaptureScriptRouting}）→ 主进程，
     *       保留真实投屏帧与 NativeFrame 零拷贝路径；</li>
     *   <li>{@code "auto";} 执行模式且 {@link #isAutoInScriptEnabled()} 为 false → 主进程旧路径
     *       （P1 验收后打开门控即进 :script；见 {@link #isAutoModeScript(File)}）；</li>
     *   <li>其余脚本（含所有单文件 .js，{@code projectMode=false}）→ {@code :script} 宿主进程
     *       {@link PocScriptHost}（默认）。</li>
     * </ol>
     *
     * <p>为什么单文件不检测 native（Phase1 真机回归）：{@code /sdcard/脚本} 下别的项目带 .so/.dex 时，
     * 对父目录递归检测会把普通脚本误判成 native 项目，进 :native 后 staging 整树复制超 256MB 直接
     * 失败；单文件执行没有「项目根」概念，交给 :script（服务端 staging 对单文件不复制）即可。
     *
     * <p>{@link PocScriptHost#run} 同步绑定失败（:script 服务未注册/系统不允许）时会抛
     * {@link IOException}，这里捕获后回退主进程引擎并提示一次，保证 manifest 未合入时点运行也有反应。
     *
     * <p>回退到主进程引擎时走 {@link #executeFile(File, File)}：不打开 RunIntentActivity。
     * UI 模式脚本仍由 :script 宿主内的 Activity/主 Looper 承载，不回退主进程。
     *
     * @param projectMode true 表示「项目运行」（runProject / main.js+project.json），只有这种才允许
     *                    NativeProjectDetector 递归判定
     */
    private static String runFile(Context context, File file, File workDir, boolean projectMode) throws IOException {
        return runFile(context, file, workDir, projectMode, null);
    }

    private static String runFile(Context context, File file, File workDir, boolean projectMode,
                                  String preferredEngine) throws IOException {
        return runFile(context, file, workDir, projectMode, preferredEngine,
                com.jdkshen.runtime.contract.RunRequest.Origin.PROJECT);
    }

    private static String runFile(Context context, File file, File workDir, boolean projectMode,
                                  String preferredEngine, com.jdkshen.runtime.contract.RunRequest.Origin origin) throws IOException {
        return runFile(context, file, workDir, projectMode, preferredEngine, origin, null);
    }

    private static String runFile(Context context, File file, File workDir, boolean projectMode,
                                  String preferredEngine, com.jdkshen.runtime.contract.RunRequest.Origin origin,
                                  String options) throws IOException {
        // task-165：Flutter/悬浮条/宿主链路触发的运行统一拉前台通知（带停止脚本入口）。
        // 路由失败/脚本秒退时由 scheduleForegroundLeaseCheck 在 3s 内收掉。
        acquireForegroundLease(context);
        // UI source, execution registry and Activity must be created together in :script.
        // A binding/staging failure is reported instead of loading a native UI into the host.
        if (isUiModeScript(file)) {
            return PocScriptHost.run(context, file, workDir, preferredEngine, origin, options);
        }
        // native 项目继续保留原有隔离边界，不因入口中的截图调用加载进主进程。
        if (projectMode && NativeProjectDetector.isNativeProject(workDir)) {
            return PocNativeRunner.run(context, file, workDir, preferredEngine, origin, options);
        }
        // Accessibility and MediaProjection now belong to the isolated execution process.
        return PocScriptHost.run(context, file, workDir, preferredEngine, origin, options);
    }

    /** 非致命提示：Toast 失败不能影响脚本执行主流程。 */
    private static void toast(Context context, String text) {
        if (context == null) {
            return;
        }
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable error) {
            Log.w(TAG, "Toast 显示失败", error);
        }
    }

    /**
     * 是否 {@code "auto";}（含 {@code "ui auto";}）执行模式脚本。
     *
     * <p>Phase1 P1：这类脚本需要 Accessibility/Automator；远程自动化代理（task-20）已接好后，
     * 是否仍留主进程由 {@link #isAutoInScriptEnabled()} 门控决定（默认关闭，P1 验收后打开）。
     *
     * <p>判断方式与引擎一致：构造 {@link JavaScriptFileSource} 读首行执行模式标记
     * （{@link JavaScriptSource#getExecutionMode()}）；读失败按普通脚本处理，别因为探测失败就退回主进程。
     */
    static boolean isAutoModeScript(File file) {
        if (file == null) {
            return false;
        }
        try {
            JavaScriptFileSource source = new JavaScriptFileSource(file);
            return (source.getExecutionMode() & JavaScriptSource.EXECUTION_MODE_AUTO) != 0;
        } catch (Throwable error) {
            Log.w(TAG, "读取脚本执行模式失败，按普通脚本路由", error);
            return false;
        }
    }

    /**
     * 是否 {@code "ui";} 执行模式脚本。
     *
     * <p>判断方式同 {@link #isAutoModeScript(File)}（读首行执行模式标记，读失败按普通脚本）。
     * 命中后仍由 :script 宿主承载（见 {@link #runFile}），不再回主进程 ScriptExecuteActivity。
     */
    static boolean isUiModeScript(File file) {
        if (file == null) {
            return false;
        }
        try {
            JavaScriptFileSource source = new JavaScriptFileSource(file);
            return (source.getExecutionMode() & JavaScriptSource.EXECUTION_MODE_UI) != 0;
        } catch (Throwable error) {
            Log.w(TAG, "读取脚本执行模式失败，按普通脚本路由", error);
            return false;
        }
    }

    /** :script 报「暂存失败」时回退主进程执行（PocScriptHost 在主线程回调，不经过 staging）。 */
    private static void runLegacyInMainProcess(File scriptFile, File workDir) throws IOException {
        Log.w(TAG, "脚本进程暂存失败，回退主进程执行：" + scriptFile.getPath());
        executeFile(scriptFile, workDir);
    }

    /** 用脚本所在目录作为工作目录（相对 import/read 才能找到同目录资源）。 */
    private static void executeFile(File file, File workingDirectory) throws IOException {
        com.jdkshen.aijspro.autojs.AutoJs autojs = com.jdkshen.aijspro.autojs.AutoJs.getInstance();
        if (autojs == null || autojs.getScriptEngineService() == null) {
            throw new IOException("脚本引擎尚未初始化，请回到脚本页再试");
        }
        JavaScriptFileSource source = new JavaScriptFileSource(file);
        String workDir = workingDirectory == null ? file.getParent() : workingDirectory.getAbsolutePath();
        com.stardust.autojs.execution.ExecutionConfig config =
                com.stardust.autojs.execution.ExecutionConfig.getDefault();
        config.setWorkingDirectory(workDir == null ? "" : workDir);
        PocProjectEntry.configure(file, source, config);
        autojs.getScriptEngineService().execute(source, config);
    }

    private static void runProject(Activity activity, String path) throws IOException {
        ScriptFailureLog.submit(path, () -> {
            startProject(activity, path);
            return null;
        });
    }

    private static void startProject(Activity activity, String path) throws IOException {
        File project = new File(path).getCanonicalFile();
        if (project.isFile()) {
            startScript(activity, project.getPath(), com.jdkshen.runtime.contract.RunRequest.Origin.FILE);
            return;
        }
        if (!project.isDirectory()) {
            throw new IOException("项目目录不存在");
        }
        File config = new File(project, "project.json");
        if (!config.isFile()) {
            throw new IOException("项目缺少 project.json");
        }
        JSONObject projectConfig;
        try {
            projectConfig = new JSONObject(readSmall(config));
        } catch (Exception error) {
            throw new IOException("project.json 无法解析：" + error.getMessage());
        }
        File mainFile = PocProjectEntry.resolve(project, projectConfig);
        Log.i(TAG, "运行项目入口：" + mainFile.getPath());
        // 用配置入口规范化后的相对 key（与打包端同一个 key）解析：scripts 是相对路径，暂存目录
        // 绝对路径查不到。./main.js / src\main.js 都规范成 main.js / src/main.js；开发期 Node
        // 入口回退到根 main.node.js 时仍按配置 main 查，保持与打包选择一致。
        Object configuredMainValue = projectConfig.opt("main");
        String configuredMain = configuredMainValue == null || configuredMainValue == JSONObject.NULL
                ? "main.js" : configuredMainValue.toString();
        String entryKey = PocPackaging.entryKey(project, configuredMain);
        String preferredEngine = PocPackaging.preferredEngine(projectConfig, entryKey);
        if (preferredEngine.isEmpty()) preferredEngine = null;
        // 项目运行（有 project.json）：允许 native 递归检测。
        // 路由：UI → :script；native 项目 → :native；其余 → :script（失败回退主进程）。
        runFile(activity, mainFile, project, true, preferredEngine);
    }

    private static Object openTimedTaskSetting(Activity activity, String path) throws IOException {
        File file = new File(path).getCanonicalFile();
        if (!file.exists()) {
            throw new IOException("脚本文件不存在");
        }
        activity.startActivity(new Intent().setClassName(activity, TimedTaskSettingActivity.class.getName())
                .putExtra(ScriptIntents.EXTRA_KEY_PATH, file.getPath()));
        return Boolean.TRUE;
    }

    // ---- 任务列表 / 停止 ------------------------------------------------

    static JSONArray runningTasksForNotification() throws Exception {
        JSONArray running = new JSONArray();
        try {
            Collection<ScriptExecution> executions = AutoJs.getInstance()
                    .getScriptEngineService().getScriptExecutions();
            if (executions != null) {
                for (ScriptExecution execution : executions) {
                    ScriptSource source = execution.getSource();
                    String path = source instanceof JavaScriptFileSource
                            ? ((JavaScriptFileSource) source).getFile().getPath() : "";
                    running.put(new JSONObject()
                            .put("token", String.valueOf(execution.getId()))
                            .put("startedAt", execution.getEngine()!=null&&execution.getEngine().getTag("aijspro.notification.startedAt") instanceof Number?((Number)execution.getEngine().getTag("aijspro.notification.startedAt")).longValue():0)
                            .put("kind", "script")
                            .put("name", source.getName())
                            .put("path", path)
                            .put("engine", engineLabel(source))
                            .put("detail", "运行中")
                            .put("nextTime", 0));
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取运行中任务失败", error);
        }
        try {
            // :script 宿主进程里的任务由主进程侧客户端登记，合并进同一个运行列表（token 前缀 script:）。
            JSONArray scriptTasks = PocScriptHost.runningTasks();
            for (int i = 0; i < scriptTasks.length(); i++) {
                running.put(scriptTasks.get(i));
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取脚本进程任务失败", error);
        }
        try {
            // Phase0 的 :native 兜底路径继续合并（token 前缀 native:），旧任务/回退时都能看到、能停。
            JSONArray nativeTasks = PocNativeRunner.runningTasks();
            for (int i = 0; i < nativeTasks.length(); i++) {
                running.put(nativeTasks.get(i));
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取隔离进程任务失败", error);
        }
        try {
            // task-175：Node 已迁到 :node24_1..3 池，任务由 :script 的 PocScriptHost token 统一登记；
            // 只有显式 legacy 回退 :node24 时才合并旧的 PocNode24Jobs 登记，避免任务页出现重复行。
            boolean legacyNode = false;
            try {
                legacyNode = org.autojs.source.engine.android.Node24Pool.legacyEnabled(
                        com.stardust.app.GlobalAppContext.get());
            } catch (Throwable ignored) { }
            if (legacyNode) {
                JSONArray node24Tasks = PocNode24Jobs.snapshot();
                for (int i = 0; i < node24Tasks.length(); i++) {
                    running.put(node24Tasks.get(i));
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取 Node24 任务失败", error);
        }
        return running;
    }

    static boolean stopRunningTaskForNotification(String token) throws Exception {
        if (token == null || token.isEmpty() || token.startsWith("timed:") || token.startsWith("intent:")) return false;
        if (token.startsWith(PocScriptHost.TOKEN_PREFIX)) {
            return PocScriptHost.stop(token.substring(PocScriptHost.TOKEN_PREFIX.length()));
        }
        if (token.startsWith(PocNativeRunner.TOKEN_PREFIX)) {
            return PocNativeRunner.stop(token.substring(PocNativeRunner.TOKEN_PREFIX.length()));
        }
        stopTasks(new JSONArray().put(token));
        return true;
    }

    private static Object tasks() throws Exception {
        if (PocScriptHost.reconciling() || PocNativeRunner.reconciling()) {
            throw new IllegalStateException("正在核对宿主任务，暂时无法确认运行状态");
        }
        JSONArray running = runningTasksForNotification();
        JSONArray scheduled = new JSONArray();
        try {
            TimedTaskManager manager = TimedTaskManager.getInstance();
            List<TimedTask> timedTasks = manager.getAllTasksAsList();
            if (timedTasks != null) {
                for (TimedTask task : timedTasks) {
                    scheduled.put(new JSONObject()
                            .put("token", timedToken(task))
                            .put("kind", "timed")
                            .put("name", PFiles.getSimplifiedPath(task.getScriptPath()))
                            .put("path", task.getScriptPath())
                            .put("engine", engineOf(task.getScriptPath()))
                            .put("detail", "定时任务")
                            .put("nextTime", task.getNextTime()));
                }
            }
            List<IntentTask> intentTasks = manager.getAllIntentTasksAsList();
            if (intentTasks != null) {
                for (IntentTask task : intentTasks) {
                    scheduled.put(new JSONObject()
                            .put("token", intentToken(task))
                            .put("kind", "intent")
                            .put("name", PFiles.getSimplifiedPath(task.getScriptPath()))
                            .put("path", task.getScriptPath())
                            .put("engine", engineOf(task.getScriptPath()))
                            .put("detail", "事件任务 · " + task.getAction())
                            .put("nextTime", 0));
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取定时任务失败", error);
        }
        return new JSONObject().put("running", running).put("scheduled", scheduled);
    }

    private static Object stopTasks(JSONArray tokens) throws Exception {
        if (tokens == null || tokens.length() == 0) {
            return Boolean.TRUE;
        }
        // 即使一个宿主投递失败，仍尝试停止其余令牌，并将失败传回任务页。
        boolean accepted = true;
        for (int i = 0; i < tokens.length(); i++) {
            String token = tokens.optString(i, "");
            if (token.startsWith(PocScriptHost.TOKEN_PREFIX)) {
                // "script:<id>"：Phase1 的 :script 宿主进程任务。
                accepted &= PocScriptHost.stop(token.substring(PocScriptHost.TOKEN_PREFIX.length()));
                continue;
            }
            if (token.startsWith(PocNativeRunner.TOKEN_PREFIX)) {
                // "native:<id>"：Phase0 :native 兜底任务的旧 token，继续兼容。
                accepted &= PocNativeRunner.stop(token.substring(PocNativeRunner.TOKEN_PREFIX.length()));
                continue;
            }
            if (token.startsWith(PocNode24Jobs.TOKEN_PREFIX)) {
                // "node24:<id>"：运行在 :node24 的 Node UI/overlay 任务（task-167）。
                PocNode24Jobs.cancel(token);
                continue;
            }
            stopToken(token);
        }
        return accepted;
    }

    private static void stopToken(String token) throws Exception {
        if (token == null || token.isEmpty()) {
            return;
        }
        if (token.startsWith("timed:")) {
            TimedTaskManager manager = TimedTaskManager.getInstance();
            List<TimedTask> tasks = manager.getAllTasksAsList();
            if (tasks != null) {
                for (TimedTask task : tasks) {
                    if (timedToken(task).equals(token)) {
                        manager.removeTask(task);
                        return;
                    }
                }
            }
            return;
        }
        if (token.startsWith("intent:")) {
            TimedTaskManager manager = TimedTaskManager.getInstance();
            List<IntentTask> tasks = manager.getAllIntentTasksAsList();
            if (tasks != null) {
                for (IntentTask task : tasks) {
                    if (intentToken(task).equals(token)) {
                        manager.removeTask(task);
                        return;
                    }
                }
            }
            return;
        }
        try {
            int id = Integer.parseInt(token);
            ScriptExecution execution = AutoJs.getInstance()
                    .getScriptEngineService().getScriptExecution(id);
            if (execution != null) {
                ScriptEngine engine = execution.getEngine();
                if (engine != null && !AutoJs.getInstance().getScriptEngineService().stopExecution(execution)) {
                    engine.forceStop();
                }
            }
        } catch (NumberFormatException ignored) {
            // 未知 token：忽略，避免一个坏条目让整次停止失败。
        }
    }

    // ---- 悬浮控制条：宿主进程任务的查询/停止 -----------------------------
    // 统一放在这里判断，悬浮条不需要直接认识 :script/:native 两个客户端，避免两套路由逻辑打架。

    /** 某个脚本路径是否正在宿主进程（:script 或 :native）里运行。 */
    static boolean hasRunningScript(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        try {
            if (PocScriptHost.hasRunning(path)) {
                return true;
            }
        } catch (Throwable error) {
            Log.w(TAG, "查询脚本进程任务失败", error);
        }
        return !nativeIdsOf(path).isEmpty();
    }

    /** 停止某个脚本路径在宿主进程里的任务，返回是否真的提交了停止。 */
    static boolean stopRunningScript(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        boolean stopped = false;
        try {
            stopped = PocScriptHost.stopByPath(path);
        } catch (Throwable error) {
            Log.w(TAG, "停止脚本进程任务失败", error);
        }
        for (String id : nativeIdsOf(path)) {
            stopped |= PocNativeRunner.stop(id);
        }
        return stopped;
    }

    /**
     * task-165：「停止全部脚本」统一入口（任务页按钮 / 通知栏停止 / UI 兜底）。
     *
     * <p>宿主进程（:script/:native）+ 主进程旧引擎 + 前台通知一起收掉；调用方不需要先取任务列表，
     * 因此任务页列表过期/为空时也能停干净。
     */
    static boolean stopAllScripts(Context context) {
        return requestStopAllScripts(context);
    }

    private static boolean requestStopAllScripts(Context context) {
        boolean accepted;
        try {
            // 已在 Flutter 宿主内，不再经反射转回 void 入口丢失投递结果。
            accepted = requestStopAllHostScripts();
        } catch (Throwable error) {
            accepted = false;
            Log.w(TAG, "停止宿主进程脚本失败", error);
        }
        try {
            AutoJs autojs = AutoJs.getInstance();
            if (autojs != null && autojs.getScriptEngineService() != null) {
                autojs.getScriptEngineService().stopAll();
            }
        } catch (Throwable error) {
            accepted = false;
            Log.w(TAG, "停止主进程脚本失败", error);
        }
        try {
            // Node 悬浮窗（floating_window）跑在宿主进程；停脚本后 overlay 由 Node 侧清理。
            // 这里再清一次主进程侧的 Node UI 覆盖 Activity（若存在）兜底。
            com.jdkshen.aijspro.engine.NodeUiRenderService.closeAll(context);
        } catch (Throwable ignored) {
            // 非 flutterPoc/其它构建没有该入口时忽略。
        }
        try {
            com.stardust.autojs.overlay.OverlayRegistry.closeAll("global_stop_all");
        } catch (Throwable error) {
            Log.w(TAG, "关闭主进程脚本悬浮窗失败", error);
        }
        if (runningScriptCount() == 0) releaseForegroundLeases(context);
        return accepted;
    }

    /** 停止所有宿主进程脚本（悬浮条 ⏹ 用；主进程引擎的 stopAll 由悬浮条自己兜底）。 */
    static void stopAllHostScripts() {
        requestStopAllHostScripts();
    }

    private static boolean requestStopAllHostScripts() {
        boolean accepted = true;
        try {
            accepted &= PocScriptHost.requestStopAll();
        } catch (Throwable error) {
            accepted = false;
            Log.w(TAG, "停止全部脚本进程任务失败", error);
        }
        try {
            accepted &= PocNativeRunner.requestStopAll();
        } catch (Throwable error) {
            accepted = false;
            Log.w(TAG, "停止全部 native 任务失败", error);
        }
        try {
            // task-174：所有 stopAll 入口（通知栏/任务页/悬浮菜单/调试停止）统一触达 :node24。
            PocNode24Jobs.cancelAll();
        } catch (Throwable error) {
            accepted = false;
            Log.w(TAG, "取消 Node24 任务失败", error);
        }
        if (runningScriptCount() == 0) {
            releaseForegroundLeases(com.stardust.app.GlobalAppContext.get());
        }
        return accepted;
    }

    /** 从 Phase0 :native 客户端登记的任务里取协议 token；path 为 null 时返回全部。 */
    private static List<String> nativeIdsOf(String path) {
        List<String> ids = new ArrayList<>();
        try {
            JSONArray tasks = PocNativeRunner.runningTasks();
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject task = tasks.optJSONObject(i);
                if (task == null) {
                    continue;
                }
                if (path != null && !samePath(path, task.optString("path", ""))) {
                    continue;
                }
                String displayToken = task.optString("token", "");
                String prefix = PocNativeRunner.TOKEN_PREFIX;
                if (displayToken.startsWith(prefix)) {
                    ids.add(displayToken.substring(prefix.length()));
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "读取隔离进程任务失败", error);
        }
        return ids;
    }

    private static boolean samePath(String first, String second) {
        if (first == null || first.isEmpty() || second == null || second.isEmpty()) {
            return false;
        }
        try {
            return new File(first).getCanonicalPath().equals(new File(second).getCanonicalPath());
        } catch (IOException ignored) {
            return new File(first).getAbsolutePath().equals(new File(second).getAbsolutePath());
        }
    }

    private static String timedToken(TimedTask task) {
        return "timed:" + task.getMillis() + "|" + task.getTimeFlag() + "|" + task.getScriptPath();
    }

    private static String intentToken(IntentTask task) {
        return "intent:" + task.getAction() + "|" + task.getScriptPath();
    }

    /**
     * 执行中任务显示用的引擎名。注意 Rhino 的 getEngineName() 是基类常量
     * （不含 "rhino" 字样），不能直接拿来做界面标签，否则头像永远显示 N。
     */
    private static String engineLabel(ScriptSource source) {
        return PocScriptHost.engineLabel(source == null ? null : source.getEngineName());
    }

    /**
     * 定时/意图任务尚未启动，没有执行回执，只能按与运行入口一致的规则预测引擎
     * （项目配置 → 首行指令 → .node.js 后缀 → Rhino）。未知/读不出时返回 ""（待确认）。
     */
    private static String engineOf(String path) {
        if (path == null || path.isEmpty()) return "";
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        if (!lower.endsWith(".js") && !lower.endsWith(".mjs")) return "";
        File file = new File(path);
        if (!file.isFile()) return "";
        return PocScriptHost.previewEngineLabel(file, PocPackaging.preferredEngineForScript(file));
    }

    // ---- 运行日志 --------------------------------------------------------

    /**
     * Flutter 日志页的「最近一次脚本运行日志」。
     *
     * <p>文件格式见 {@link ScriptRunLog#line(int, CharSequence)}：{@code HH:mm:ss.SSS [I] 正文}
     * （不是 Pro log4j 的 {@code yyyy-MM-dd HH:mm:ss.SSS/INFO: 正文}）；日志页两种格式都解析。
     *
     * <p>注意排除 {@code app-crash*.log}：崩溃处理器也往同目录写 .log，不排除会抢走「最近一次脚本」；
     * 没有脚本日志时才退回最新 .log，保证日志页仍有内容可看。
     */
    private static Object logs(Activity activity, JSONObject args) throws Exception {
        File log = pickLatestScriptLog(ScriptRunLog.listRecent(activity, 20));
        if (log == null) {
            return new JSONObject().put("content", "").put("truncated", false)
                    .put("length", 0L).put("start", 0L).put("end", 0L)
                    .put("name", "").put("path", "").put("modified", 0L);
        }
        JSONObject result = readLogWindow(log, args);
        // 附加信息（向后兼容的增量字段）：日志页可显示文件名/路径/时间，便于排查。
        result.put("name", log.getName());
        result.put("path", log.getAbsolutePath());
        result.put("modified", log.lastModified());
        return result;
    }

    /** 在最近日志列表（新→旧）里挑最新一份「脚本运行日志」；没有脚本日志时退回最新 .log。 */
    private static File pickLatestScriptLog(java.util.List<File> recent) {
        if (recent == null || recent.isEmpty()) {
            return null;
        }
        for (File candidate : recent) {
            if (candidate != null && candidate.isFile()
                    && !candidate.getName().startsWith(ScriptRunLog.CRASH_FILE_PREFIX)) {
                return candidate;
            }
        }
        File fallback = recent.get(0);
        return fallback != null && fallback.isFile() ? fallback : null;
    }

    /**
     * 读日志文件的尾部窗口（首次/加载更早）或增量（带 {@code from}）。
     *
     * <p>返回字段与 Flutter LogPage 契约一致：{@code content/truncated/length/start/end}；
     * 外层 {@link #logs} 再补 name/path/modified。
     */
    private static JSONObject readLogWindow(File log, JSONObject args) throws Exception {
        long window = args.has("window") ? args.getLong("window") : 262144L;
        long end = args.has("end") ? args.getLong("end") : 0L;
        window = Math.max(4096L, Math.min(8L * 1024 * 1024, window));
        end = Math.max(0L, end);
        try (RandomAccessFile input = new RandomAccessFile(log, "r")) {
            long length = input.length();
            long stop = Math.max(0, length - end);
            long start;
            boolean incremental = args.has("from");
            if (incremental) {
                start = args.getLong("from");
                if (start < 0 || start > stop) {
                    start = Math.max(0, stop - window);
                }
            } else {
                start = Math.max(0, stop - window);
            }
            if (start >= stop) {
                return new JSONObject().put("content", "").put("truncated", false)
                        .put("length", length).put("start", stop).put("end", stop).put("appended", true);
            }
            input.seek(start);
            byte[] bytes = new byte[(int) (stop - start)];
            input.readFully(bytes);
            String content = new String(bytes, StandardCharsets.UTF_8);
            if (incremental) {
                int newline = content.lastIndexOf('\n');
                if (newline >= 0 && stop < length) {
                    content = content.substring(0, newline + 1);
                    stop = start + content.getBytes(StandardCharsets.UTF_8).length;
                }
            } else {
                if (start > 0) {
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
            return new JSONObject().put("content", content).put("truncated", start > 0)
                    .put("length", length).put("start", start).put("end", stop)
                    .put("incremental", incremental).put("window", window);
        }
    }

    private static String readSmall(File file) throws IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
                if (out.size() > 2 * 1024 * 1024) {
                    throw new IOException("文件过大");
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
