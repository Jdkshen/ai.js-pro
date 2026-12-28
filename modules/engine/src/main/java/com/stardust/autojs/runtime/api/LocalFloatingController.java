package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.WindowManager;

import com.stardust.autojs.R;
import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.project.ProjectConfig;
import com.stardust.autojs.script.CompiledJavaScriptSource;
import com.stardust.autojs.script.QuickJsBytecodeSource;
import com.stardust.autojs.script.EncryptedScriptFileHeader;
import com.stardust.autojs.script.EncryptedScripts;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.ScriptSource;
import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.engine.ScriptUiTasks;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.execution.ScriptExecutionListener;
import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.overlay.OverlayRegistry;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.script.JavaScriptFileSource;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Native fallback for standalone APKs and display-bound scripts. */
final class LocalFloatingController extends ScriptControllerBar {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScriptEngineService service = ScriptEngineService.getInstance();
    private final Context app;
    private final ScriptUiDisplay display;
    private final String path;
    private final ExecutionConfig config;
    private final AtomicReference<Run> current = new AtomicReference<>();
    private volatile boolean closed;
    private final Context visual;
    private final String preferredEngine;
    private final String projectDir;
    private final ControllerLogSheet logs;
    private volatile boolean failed;

    LocalFloatingController(ScriptRuntime runtime, String absolutePath, ExecutionConfig config) {
        this(runtime, absolutePath, config, findDisplay(runtime, config));
    }

    private static ScriptUiDisplay findDisplay(ScriptRuntime runtime, ExecutionConfig config) {
        ScriptEngine owner = runtime.engines.myEngine();
        Object tag = owner == null ? null : owner.getTag(ExecutionConfig.getTag());
        // The Node parent keeps its target in the execution tag before runtime.init().
        ScriptUiDisplay target = ownerDisplay(runtime.getScriptDisplay(), tag instanceof ExecutionConfig
                ? ((ExecutionConfig) tag).getUiDisplay() : null, config.getUiDisplay());
        if (target != null && owner == null) throw new IllegalStateException("虚拟屏所属脚本已结束");
        return target;
    }

    private LocalFloatingController(ScriptRuntime runtime, String path, ExecutionConfig config, ScriptUiDisplay display) {
        this(runtime, path, config, display, runtime.uiHandler.getContext().getApplicationContext());
    }

    private LocalFloatingController(ScriptRuntime runtime, String path, ExecutionConfig config,
                                    ScriptUiDisplay display, Context app) {
        this(runtime, path, config, display, app, new ContextThemeWrapper(
                display == null ? app : display.overlayContext(app), R.style.ScriptTheme));
    }

    private LocalFloatingController(ScriptRuntime runtime, String absolutePath, ExecutionConfig config,
                                    ScriptUiDisplay display, Context app, Context visual) {
        super(visual, false, false, display == null ? "standalone_bar" : "virtual_bar");
        if (service == null) throw new IllegalStateException("脚本引擎服务尚未初始化");
        this.visual = visual;
        this.display = display;
        this.app = app;
        this.path = absolutePath;
        this.config = config;
        JavaScriptEngine owner = runtime.engines.myEngine();
        int ownerId = display == null ? ScriptExecution.NO_ID : owner.getId();
        ScriptSource source = owner == null ? null : owner.getSource();
        preferredEngine = source == null ? null : source.getEngineName();
        projectDir = owner == null ? null : owner.cwd();
        logs = new ControllerLogSheet(visual, display, ownerId);
        try {
            ScriptUiTasks.runAndWait(() -> attach(ownerId), 3000);
        } catch (RuntimeException error) {
            close();
            throw error;
        }
        if (display != null) {
            WeakReference<LocalFloatingController> ref = new WeakReference<>(this);
            runtime.addCleanable(() -> {
                LocalFloatingController controller = ref.get();
                if (controller != null) controller.close();
            });
        }
    }

    static ScriptUiDisplay ownerDisplay(ScriptUiDisplay active, ScriptUiDisplay owner,
                                        ScriptUiDisplay requested) {
        ScriptUiDisplay target = active != null ? active : owner;
        if ((owner != null && !sameOwner(target, owner))
                || (requested != null && !sameOwner(target, requested))) {
            throw new IllegalStateException("虚拟屏控制器与所属脚本的显示目标不匹配");
        }
        return target;
    }

    private static boolean sameOwner(ScriptUiDisplay a, ScriptUiDisplay b) {
        return a != null && a.getId() == b.getId() && a.getAuthRunId().equals(b.getAuthRunId());
    }

    private void attach(int ownerId) {
        if (closed) return;
        WindowManager windows = (WindowManager) visual.getSystemService(Context.WINDOW_SERVICE);
        if (display != null && windows.getDefaultDisplay().getDisplayId() != display.getId()) {
            throw new IllegalStateException("无法将悬浮控制器绑定到指定虚拟屏");
        }
        try {
            installBar(0);
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error.getMessage(), error);
        }
        OverlayRegistry.register(ownerId, "floating-controller", "local",
                OverlayRegistry.Kind.OTHER, barView, windows, true);
        if (display != null) display.confirm(visual, barView);
    }

    @Override protected void applyTheme() {
        boolean dark = (visual.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        logs.setDark(dark);
        paintTheme(dark);
        updateLabel();
    }

    @Override protected void updateLabel() {
        if (closed) return;
        Run run = current.get();
        boolean stopping = run != null && run.stopping.get();
        String status = run == null ? (failed ? "运行失败" : "待运行")
                : stopping ? "停止中" : run.execution == null ? "启动中" : "运行中";
        render(new File(path).getName(), status, run != null, !stopping, run != null);
    }

    @Override protected void toggleRun() {
        if (closed || transitioning() || collapsed) return;
        click(() -> {
            if (isRunning()) stop();
            else submit(true);
        });
    }

    @Override protected void openLog() { click(this::toggleLog); }

    @Override protected void closeFromButton() {
        click(() -> {
            if (isRunning()) stop();
            close();
        });
    }

    private void click(Runnable action) {
        if (closed) return;
        try { action.run(); }
        catch (RuntimeException failure) {
            Log.e("FloatingController", "Controller action failed", failure);
            if (!closed) render(new File(path).getName(), "操作失败", isRunning(), true, false);
            service.getGlobalConsole().error(failure.toString());
        }
    }

    static void selectEngine(JavaScriptSource source, File file, String project, String fallback) {
        // Bytecode has no source directive. Never dispatch it to a different interpreter.
        if (source instanceof QuickJsBytecodeSource) {
            source.setPreferredEngine(JavaScriptSource.ENGINE_QUICKJS);
        } else if (source instanceof CompiledJavaScriptSource) {
            source.setPreferredEngine(JavaScriptSource.ENGINE_RHINO);
        } else if (file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".node.js")) {
            source.setPreferredEngine(JavaScriptSource.ENGINE_NODE24);
        } else {
            if (project != null && !project.isEmpty()) {
                java.nio.file.Path base = new File(project).toPath().toAbsolutePath().normalize();
                java.nio.file.Path path = file.toPath().toAbsolutePath().normalize();
                if (path.startsWith(base) && base.resolve(ProjectConfig.CONFIG_FILE_NAME).toFile().isFile()) {
                    ProjectConfig prefs = ProjectConfig.fromProjectDir(base.toString());
                    if (prefs != null) {
                        String key = ProjectConfig.normalizeEntryKey(base.relativize(path).toString());
                        String configured = prefs.getEngine(key);
                        if (configured != null && !configured.trim().isEmpty()) fallback = configured;
                    }
                }
            }
            // Source directives still take priority over these defaults.
            if (fallback != null) source.setPreferredEngine(fallback);
        }
    }

    public boolean start() { return submit(false); }

    private boolean submit(boolean fromButton) {
        Run run = new Run();
        if (closed || !current.compareAndSet(null, run)) return false;
        failed = false;
        refresh();
        try {
            if (!fromButton) return launch(run);
            // Resolving the project, decrypting the entry and entering the engine may block.
            new Thread(() -> {
                try { launch(run); }
                catch (RuntimeException error) {
                    Log.e("FloatingController", "Controller launch failed", error);
                    service.getGlobalConsole().error(error.toString());
                }
            }, "FloatingController-launch").start();
            return true;
        } catch (RuntimeException | Error error) {
            run.finish(true);
            throw error;
        }
    }

    private boolean launch(Run run) {
        try {
            if (closed || run.stopping.get()) { run.finish(false); return false; }
            if (display != null) display.checkAvailable(app);
            File file = new File(path);
            JavaScriptSource source = display == null ? readPackaged(file) : null;
            if (source == null) source = new JavaScriptFileSource(file);
            selectEngine(source, file, projectDir, preferredEngine);
            if (closed || run.stopping.get()) { run.finish(false); return false; }
            ScriptExecution execution = service.execute(source, run,
                    display == null ? config : config.forChildDisplay(display));
            if (execution == null) throw new IllegalStateException("脚本未提交");
            run.accept(execution);
            refresh();
            return true;
        } catch (RuntimeException | Error error) {
            run.finish(true);
            throw error;
        }
    }

    private static JavaScriptSource readPackaged(File file) {
        try {
            return EncryptedScriptFileHeader.INSTANCE.getHeaderFlags(file)
                    == EncryptedScriptFileHeader.FLAG_INVALID_FILE ? null : EncryptedScripts.toSource(file);
        } catch (Exception error) {
            throw new IllegalStateException("无法读取打包脚本：" + file.getName(), error);
        }
    }

    public boolean isRunning() { return current.get() != null; }

    public boolean stop() {
        Run run = current.get();
        if (run == null || !run.stopping.compareAndSet(false, true)) return false;
        run.accept(run.execution);
        refresh();
        return true;
    }

    // execute() can finish before returning, and a stop may arrive before engine creation.
    // An old execution must never clear a newer run or receive its stop request.
    private final class Run implements ScriptExecutionListener {
        final AtomicBoolean stopping = new AtomicBoolean();
        final AtomicBoolean sent = new AtomicBoolean();
        volatile ScriptExecution execution;

        void accept(ScriptExecution value) {
            if (value == null || current.get() != this) return;
            execution = value;
            if (!stopping.get() || !sent.compareAndSet(false, true)) return;
            try {
                if (service.stopExecution(value)) return;
                ScriptEngine engine = value.getEngine();
                if (engine != null) engine.forceStop();
                else {
                    sent.set(false);
                    if (value.getEngine() != null) accept(value);
                }
            } catch (RuntimeException error) {
                sent.set(false);
                stopping.set(false);
                refresh();
                throw error;
            }
        }

        @Override public void onStart(ScriptExecution value) {
            ScriptEngine engine = value.getEngine();
            ScriptRuntime child = engine instanceof JavaScriptEngine
                    ? ((JavaScriptEngine) engine).getRuntime() : null;
            if (child != null) {
                Console next = child.console;
                main.post(() -> {
                    Run active = current.get();
                    if (closed || (active != null && active != this)) return;
                    logs.setConsole(next);
                });
            }
            accept(value);
        }

        @Override public void onSuccess(ScriptExecution value, Object result) { finish(false); }
        @Override public void onException(ScriptExecution value, Throwable error) { finish(!stopping.get()); }

        void finish(boolean error) {
            if (!current.compareAndSet(this, null)) return;
            failed = error;
            refresh();
        }
    }

    private void refresh() { main.post(this::updateLabel); }

    public boolean toggleLog() {
        boolean[] result = {false};
        ScriptUiTasks.runAndWait(() -> {
            if (!closed) result[0] = logs.toggle();
        }, 2000);
        return result[0];
    }

    public boolean isLogVisible() { return !closed && logs.isShowing(); }

    /** Only the window is closed. An independently started child keeps running. */
    public void close() {
        closed = true;
        if (Looper.myLooper() == Looper.getMainLooper()) detach(true);
        else main.post(() -> detach(true));
    }

    @Override protected void onBarDetached() { detach(false); }

    private void detach(boolean remove) {
        closed = true;
        if (barView == null) return;
        OverlayRegistry.unregister(barView);
        try {
            logs.dismiss();
        } catch (RuntimeException error) {
            Log.w("FloatingController", "无法移除运行日志", error);
        } finally {
            logs.setConsole(null);
            disposeBar(remove);
        }
    }
}
