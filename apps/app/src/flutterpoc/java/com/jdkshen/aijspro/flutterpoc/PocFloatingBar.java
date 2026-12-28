package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import com.stardust.autojs.runtime.api.ScriptControllerBar;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.mcp.ManualViewHost;
import com.jdkshen.aijspro.model.sample.SampleFiles;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;
import com.jdkshen.aijspro.ui.floating.FloatingRunState;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.jdkshen.runtime.contract.RunRequest;

import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.script.JavaScriptFileSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.HashMap;

/**
 * 「悬浮运行」显示的原生悬浮控制条：
 * 可拖动（位置持久化），同一按钮闲置时 ▶ 运行当前脚本，运行时红色 ⏹ 停止全部，
 * 另有托管运行、编辑、运行日志和关闭。收起后保留可拖动的展开箭头。
 *
 * <p>「停止当前」入口已按用户要求移除（task-42）：停止只保留 ⏹ 停止全部，
 * 与音量上键/通知栏停止同一语义；切换脚本/关闭悬浮条时的内部清理不算 UI 入口。
 *
 * <p>Phase1 起运行/停止都交给主进程统一入口 {@link PocRuntime#runScript} /
 * {@link PocRuntime#stopRunningTaskForNotification}：默认跑在 :script 宿主进程里（崩了不影响主界面），
 * 宿主不可用时回退 :native/主进程；开关关闭时保持 Phase0 的主进程引擎路径。
 */
final class PocFloatingBar extends ScriptControllerBar {

    private static final String TAG = "GlassFlutterPoc";
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static WeakReference<Activity> permissionOwner = new WeakReference<>(null);
    private static File pendingFile;
    // WindowManager owns the attached panel. A delayed detach must not clear a newer bar.
    private static WeakReference<PocFloatingBar> active = new WeakReference<>(null);
    // Script handles are independent of the user-opened bar and of one another.
    // Only the app's main looper accesses this table, including detach callbacks.
    private static final HashMap<String, PocFloatingBar> controllers = new HashMap<>();
    private String controllerId;
    private String controllerOptions;
    private final ControllerLogSheet logSheet;
    private final Context appContext;
    private final AppThemeRepository themes;
    private final Runnable statusTick = weakStatusTick(this);
    private final AppThemeRepository.ThemeListener themeListener = ignored -> applyTheme();
    private boolean released;

    private long statusVisibleUntil;
    private final FloatingRunState runState = new FloatingRunState();

    private File scriptFile;
    private String ownedToken;
    private ScriptExecution execution;

    private PocFloatingBar(Context appContext, boolean manual) {
        super(appContext, true, manual, "floaty_bar");
        this.appContext = appContext;
        themes = AppThemeRepository.get(appContext);
        logSheet = new ControllerLogSheet(appContext);
    }

    private static Runnable weakStatusTick(PocFloatingBar owner) {
        WeakReference<PocFloatingBar> reference = new WeakReference<>(owner);
        return () -> {
            PocFloatingBar bar = reference.get();
            if (bar != null && active.get() == bar) bar.updateLabel();
            else if (bar != null && bar.controllerId != null
                    && controllers.get(bar.controllerId) == bar) bar.updateLabel();
        };
    }

    static boolean isShowing() {
        PocFloatingBar bar = active.get();
        return (bar != null && bar.barView != null) || !controllers.isEmpty();
    }

    static boolean command(Context context, String id, String method, Bundle args) throws Exception {
        if ("editor".equals(method)) {
            File file = new File(args.getString("file")).getCanonicalFile();
            if (!file.isFile() || !file.canRead()) throw new IOException("脚本不存在或不可读：" + file);
            if (!file.getName().matches("(?i).+\\.(js|mjs)")) throw new IOException("请选择 JavaScript 脚本");
            if (BuildVersion.overlayForbidden(context)) throw new IOException("请先开启悬浮窗权限");
            open(context, file);
            return true;
        }
        PocFloatingBar bar = controllers.get(id);
        if ("open".equals(method)) {
            if (bar != null) throw new IOException("控制条已打开");
            if (BuildVersion.overlayForbidden(context)) throw new IOException("请先开启悬浮窗权限");
            File file = new File(args.getString("file")).getCanonicalFile();
            if (!file.isFile() || !file.canRead()) throw new IOException("脚本不存在或不可读：" + file);
            if (!file.getName().matches("(?i).+\\.(js|mjs)")) throw new IOException("请选择 JavaScript 脚本");
            bar = new PocFloatingBar(context.getApplicationContext(), false);
            bar.controllerId = id;
            bar.controllerOptions = args.getString("config");
            try {
                bar.selectFile(file);
                if (bar.released) throw new IOException("控制条已分离");
                controllers.put(id, bar);
                return true;
            } catch (Exception error) {
                bar.release(true);
                throw error;
            }
        }
        if (bar == null || bar.released) return false;
        switch (method) {
            case "start": return bar.startControlled();
            case "running": return bar.isRunning();
            case "stop": return bar.stopControlled();
            case "close":
                // Pro's programmatic close detaches only. The visible X stops its own run.
                bar.ownedToken = null;
                bar.close();
                return true;
            case "logVisible": return bar.logSheet.isShowing();
            case "log": return bar.logSheet.toggle();
            default: throw new IllegalArgumentException("未知控制条操作");
        }
    }

    static Object show(Activity activity, String path) throws Exception {
        File file = new File(path).getCanonicalFile();
        if (!file.isFile()) {
            throw new IOException("脚本不存在：" + file.getName());
        }
        if (!file.getName().toLowerCase(java.util.Locale.ROOT).matches(".+\\.(js|mjs)")) {
            throw new IOException("请选择 JavaScript 脚本");
        }
        if (BuildVersion.overlayForbidden(activity)) {
            permissionOwner = new WeakReference<>(activity);
            pendingFile = file;
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (RuntimeException error) {
                forgetPermission(activity);
                throw new IOException("无法打开悬浮窗授权页", error);
            }
            return new JSONObject().put("needsPermission", true);
        }
        forgetPermission(activity);
        open(activity, file);
        return new JSONObject().put("needsPermission", false);
    }

    static void resumePermission(Activity activity) {
        if (permissionOwner.get() != activity) return;
        File file = pendingFile;
        forgetPermission(activity);
        if (file == null || BuildVersion.overlayForbidden(activity)) return;
        try {
            open(activity, file);
        } catch (IOException error) {
            Toast.makeText(activity, error.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    static void forgetPermission(Activity activity) {
        if (permissionOwner.get() != activity) return;
        permissionOwner.clear();
        pendingFile = null;
    }

    private static void open(Context activity, File file) throws IOException {
        if (!file.isFile()) throw new IOException("脚本不存在：" + file.getName());
        PocFloatingBar bar = active.get();
        if (bar == null) {
            bar = new PocFloatingBar(activity.getApplicationContext(), true);
            active = new WeakReference<>(bar);
        }
        try {
            bar.selectFile(file);
        } catch (IOException | RuntimeException error) {
            bar.release(true);
            throw error;
        }
    }

    private void selectFile(File file) throws IOException {
        // 换一个脚本时先停掉控制条上正在跑的那个，避免「标题是 A、跑的是 B」。
        // 这是内部清理，不是用户可见的「停止当前」入口（该按钮已移除）。
        if (scriptFile != null && !scriptFile.getPath().equals(file.getPath())) {
            stopCurrentScript();
        }
        if (released) return;
        scriptFile = file;
        statusVisibleUntil = 0;
        install();
        setCollapsed(false);
        updateLabel();
    }

    private void install() throws IOException {
        installBar(controllerId == null ? 0 : (controllers.size() % 3) * 110);
    }

    @Override protected void onBarAttached() { themes.addListener(themeListener); }
    @Override protected void onBarDetached() { release(false); }
    @Override protected void closeFromButton() { close(); }

    /**
     * ▶ 运行当前脚本：默认交给 {@link PocRuntime#runScript} 统一入口（:script / :native / 回退
     * 主进程都在这条路由里决定）。
     *
     * <p>以下两种保留 Phase0 的主进程引擎路径（由悬浮条自己持有 execution，用于 ● 运行状态显示）：
     * <ul>
     *   <li>{@code "auto";} 执行模式脚本且 AUTO 门控关闭
     *       （{@link PocRuntime#isAutoInScriptEnabled()} 默认 false；P1 验收后打开开关，
     *       auto 脚本也会和普通脚本一样交给 :script，远程自动化代理见 task-20）；</li>
     *   <li>{@link PocScriptHost#isEnabled()} 关闭（回退开关）。</li>
     * </ul>
     */
    private void start() {
        statusVisibleUntil = 0L;
        if (scriptFile == null || !scriptFile.isFile()) {
            runState.startFailed();
            updateLabel("脚本不存在，请重新选择");
            return;
        }
        if (isRunning()) {
            // 已经在跑（宿主进程或旧的主进程执行对象）：重复点 ▶ 不重复启动。
            runState.launchReturned(true);
            updateLabel();
            return;
        }
        // A new run starts a new stop cycle; the previous stop's debounce must not block it.
        sLastStopAllAt = 0L;
        ownedToken = null;
        execution = null;
        // auto 脚本在 AUTO 门控关闭时仍留主进程；门控打开（P1 验收后）即和普通脚本一样走 :script。
        boolean autoStaysInMainProcess = PocRuntime.isAutoModeScript(scriptFile)
                && !PocRuntime.isAutoInScriptEnabled();
        if (PocScriptHost.isEnabled() && !autoStaysInMainProcess) {
            try {
                ownedToken = PocRuntime.runScript(appContext, scriptFile.getPath(), com.jdkshen.runtime.contract.RunRequest.Origin.FLOATING);
            } catch (Throwable error) {
                runState.startFailed();
                Log.w(TAG, "悬浮运行启动失败", error);
                updateLabel("启动失败：" + error.getMessage());
            } finally {
                if (released) stopCurrentScript(); // detach can precede delivery of the token
                else {
                    runState.launchReturned(isRunning());
                    updateLabel();
                }
            }
            return;
        }
        // 旧路径：auto 脚本需要主进程 Accessibility；或 PocScriptHost 回退开关关闭。
        try {
            JavaScriptFileSource source = new JavaScriptFileSource(scriptFile);
            ExecutionConfig config = ExecutionConfig.getDefault();
            config.setWorkingDirectory(scriptFile.getParent() == null ? "" : scriptFile.getParent());
            execution = ScriptEngineService.getInstance().execute(source, config);
            if (execution == null) runState.startFailed();
            updateLabel();
        } catch (Throwable error) {
            runState.startFailed();
            Log.w(TAG, "悬浮运行启动失败", error);
            execution = null;
            updateLabel("启动失败：" + error.getMessage());
        } finally {
            if (released) stopCurrentScript();
            else {
                runState.launchReturned(isRunning());
                updateLabel();
            }
        }
    }

    /** 与通知/任务管理同源，含 :script/:native/Node 和主进程；不把旧 execution 引用当运行事实。 */
    private boolean isRunning() {
        return relevantTasks().length() > 0;
    }

    private JSONArray relevantTasks() {
        if (controllerId == null) return HostScripts.runningNotificationTasks();
        JSONArray own = new JSONArray();
        if (ownedToken == null) return own;
        JSONArray tasks = HostScripts.runningNotificationTasks();
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.optJSONObject(i);
            if (task != null && ownedToken.equals(task.optString("token"))) {
                own.put(task);
                break;
            }
        }
        return own;
    }

    private boolean startControlled() throws IOException {
        if (isRunning()) return false;
        statusVisibleUntil = 0;
        ownedToken = PocRuntime.runFromController(appContext, scriptFile.getPath(), controllerOptions);
        if (ownedToken == null) throw new IOException("脚本未提交");
        runState.launchReturned(true);
        updateLabel();
        return true;
    }

    private boolean stopControlled() throws Exception {
        JSONObject task = relevantTasks().optJSONObject(0);
        if (task == null || "stopping".equals(task.optString("state"))) return false;
        boolean accepted = PocRuntime.stopRunningTaskForNotification(ownedToken);
        updateLabel();
        return accepted;
    }

    @Override protected void launchHosted(View view) {
        if (collapsed || transitioning() || scriptFile == null
                || !runState.beginHosted(android.os.SystemClock.elapsedRealtime())) return;
        // The hosted tab owns this execution. Closing/switching this bar must not stop that tab.
        ManualViewHost.launch(appContext, scriptFile, RunRequest.Origin.FLOATING);
        setCollapsed(true);
    }

    @Override protected void toggleRun() {
        if (barView == null || collapsed || transitioning()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        boolean displayedStop = runState.stopAction();
        runState.update(isRunning(), now);
        if (displayedStop != runState.stopAction()) { updateLabel(); return; }
        if (controllerId != null) {
            try {
                if (runState.stopAction()) {
                    if (runState.beginStop(now)) stopControlled();
                } else if (runState.beginStart(now)) startControlled();
            } catch (Exception error) {
                runState.startFailed();
                updateLabel(error.getMessage() == null ? "操作失败，请重试" : error.getMessage());
                return;
            }
        } else if (runState.stopAction()) {
            if (runState.beginStop(now)) stopAll();
        } else if (runState.beginStart(now)) start();
        updateLabel();
    }

    /** 换脚本和关闭时只停止本条启动的实例。同一路径还可能由编辑器、MCP 或定时任务运行。 */
    private void stopCurrentScript() {
        String token = ownedToken;
        ScriptExecution current = execution;
        ownedToken = null;
        execution = null;
        if (token != null) {
            try {
                PocRuntime.stopRunningTaskForNotification(token);
            } catch (Throwable error) {
                Log.w(TAG, "停止宿主进程脚本失败", error);
            }
        }
        if (current != null) {
            try {
                if (!ScriptEngineService.getInstance().stopExecution(current) && current.getEngine() != null) {
                    current.getEngine().forceStop();
                }
            } catch (Throwable error) {
                Log.w(TAG, "悬浮运行停止失败", error);
            }
        }
        if (!released) updateLabel();
    }

    /** ⏹ 停止全部：宿主进程（:script/:native）里的任务 + 旧主进程引擎任务一起停。 */
    /** task-165：悬浮条 ⏹ 1.2s 防抖，避免连点重复触发停止/通知栏反复刷新。 */
    private static long sLastStopAllAt;

    private void stopAll() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sLastStopAllAt < 1200L) {
            return;
        }
        sLastStopAllAt = now;
        // task-165：统一停止入口（宿主进程 + 主进程 + Node UI overlay + 前台通知）。
        try {
            PocRuntime.stopAllScripts(appContext);
            ownedToken = null;
            execution = null;
            updateLabel();
        } catch (RuntimeException error) {
            Log.w(TAG, "悬浮运行停止失败", error);
            updateLabel("停止失败，请重试");
        }
    }

    /** task-166：调试广播复验悬浮菜单停止入口（仅 flutterPoc debug）。 */
    static void debugStopAll() {
        PocFloatingBar bar = active.get();
        if (bar != null) {
            bar.stopAll();
        } else {
            PocRuntime.stopAllScripts(com.stardust.app.GlobalAppContext.get());
        }
    }

    /** 原厂控制条的 ✎：在原生 Ace 工作区打开当前脚本。 */
    @Override protected void openEditor() {
        if (released || scriptFile == null) {
            return;
        }
        try {
            if (!scriptFile.isFile()) {
                updateLabel("脚本不存在，请重新选择");
                return;
            }
            File samples = SampleFiles.sampleRoot(appContext).getCanonicalFile();
            String asset = PocIntegration.bundledSampleAssetPath(appContext, samples, scriptFile);
            Intent intent = asset == null
                    ? ProCodeEditorActivity.intent(appContext, scriptFile)
                    : ProCodeEditorActivity.sampleIntent(appContext, scriptFile, asset);
            appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable error) {
            Log.w(TAG, "打开编辑器失败", error);
            updateLabel("打开编辑器失败，请重试");
        }
    }

    @Override protected void openLog() {
        if (released || transitioning()) return;
        try {
            logSheet.toggle();
        } catch (RuntimeException error) {
            Log.w(TAG, "无法显示悬浮日志", error);
            if (!com.jdkshen.aijspro.log.UnifiedLogNavigation.open(appContext)) updateLabel("无法打开运行日志");
        }
    }

    private void close() {
        release(true);
    }

    /** Close and unsolicited detach can call each other synchronously. Unpublish before callbacks. */
    private void release(boolean removeWindow) {
        if (released) return;
        released = true;
        if (controllerId != null) controllers.remove(controllerId, this);
        try {
            logSheet.dismiss();
        } catch (RuntimeException error) {
            // Losing overlay permission must not prevent stopping this controller's worker.
            Log.w(TAG, "无法移除悬浮日志", error);
        }
        if (active.get() == this) active.clear();
        MAIN.removeCallbacks(statusTick);
        themes.removeListener(themeListener);

        scriptFile = null;
        stopCurrentScript();
        disposeBar(removeWindow);
    }

    @Override protected void updateLabel() { updateLabel(null); }

    @Override protected void applyTheme() {
        if (barView == null) return;
        paintTheme(FloatingUiStyle.palette(appContext).isDark);
        updateLabel();
    }

    private void updateLabel(String status) {
        if (released || barView == null || scriptFile == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        JSONArray tasks = relevantTasks();
        boolean running = tasks.length() > 0;
        runState.update(running, now);
        MAIN.removeCallbacks(statusTick);
        MAIN.postDelayed(statusTick, runState.nextRefreshDelay(now));
        boolean stop = runState.stopAction();
        boolean enabled = runState.enabled(now);
        if (status != null) statusVisibleUntil = now + 8000L;
        if (now < statusVisibleUntil) {
            render(scriptFile.getName(), status, stop, enabled, false);
            return;
        }
        String currentStatus = null;
        for (int index = 0; index < tasks.length(); index++) {
            JSONObject task = tasks.optJSONObject(index);
            if (task != null && scriptFile.getPath().equals(task.optString("path"))) {
                switch (task.optString("state")) {
                    case "queued":
                    case "starting":
                        currentStatus = "启动中";
                        break;
                    case "stopping":
                        currentStatus = "停止中";
                        break;
                    default:
                        currentStatus = "运行中";
                }
                break;
            }
        }
        if (running && controllerId == null && tasks.length() > 1) {
            currentStatus = tasks.length() + " 项 · 停止全部";
        }
        render(scriptFile.getName(), currentStatus != null ? currentStatus
                : running ? tasks.length() + " 个脚本运行中" : "待运行", stop, enabled, currentStatus != null);
    }

    /** 系统版本兼容的小工具，避免在布局代码里散落 Build 判断。 */
    static final class BuildVersion {
        static boolean overlayForbidden(Context context) {
            return !Settings.canDrawOverlays(context);
        }

        static int overlayType() {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
    }
}
