package com.stardust.autojs.runtime.api;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.execution.ScriptExecutionListener;
import com.stardust.autojs.runtime.ScriptBridges;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.script.AutoFileSource;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.StringScriptSource;

import java.util.ArrayList;
import java.util.Set;

/**
 * Created by Stardust on 2017/8/4.
 */

public class Engines {

    private ScriptEngineService mEngineService;
    private JavaScriptEngine mScriptEngine;
    private ScriptRuntime mScriptRuntime;

    public Engines(ScriptEngineService engineService, ScriptRuntime scriptRuntime) {
        mEngineService = engineService;
        mScriptRuntime = scriptRuntime;
    }

    private ExecutionConfig destination(ExecutionConfig config) {
        if (mScriptRuntime.getScriptDisplay() == null) return config;
        return (config == null ? new ExecutionConfig() : config).forChildDisplay(mScriptRuntime.getScriptDisplay());
    }

    public ScriptExecution execScript(String name, String script, ExecutionConfig config) {
        return mEngineService.execute(new StringScriptSource(name, script), destination(config));
    }

    public ScriptExecution execScript(String name, String script, ExecutionConfig config,
                                      ScriptExecutionListener listener) {
        return mEngineService.execute(new StringScriptSource(name, script), listener, destination(config));
    }

    public ScriptExecution execScriptFile(String path, ExecutionConfig config) {
        return mEngineService.execute(new JavaScriptFileSource(mScriptRuntime.files.path(path)), destination(config));
    }

    public ScriptExecution execScriptFile(String path, ExecutionConfig config,
                                          ScriptExecutionListener listener) {
        return mEngineService.execute(
                new JavaScriptFileSource(mScriptRuntime.files.path(path)), listener, destination(config));
    }

    public ScriptExecution execAutoFile(String path, ExecutionConfig config) {
        if (mScriptRuntime.getScriptDisplay() != null) throw new IllegalStateException("虚拟屏暂不支持 .auto 录制文件");
        return mEngineService.execute(new AutoFileSource(mScriptRuntime.files.path(path)), destination(config));
    }

    public ScriptExecution execAutoFileAdb(String path, ExecutionConfig config) {
        if (mScriptRuntime.getScriptDisplay() != null || (config != null && config.getUiDisplay() != null))
            throw new IllegalStateException("虚拟屏不支持 .auto 录制文件");
        if (config != null && config.getLoopTimes() != 1)
            throw new IllegalArgumentException("ADB .auto 仅支持单次播放");
        AutoFileSource source = AutoFileSource.forAdb(
                new java.io.File(mScriptRuntime.files.path(path)), ScriptRuntime.getApplicationContext());
        return mEngineService.execute(source, destination(config));
    }

    public Object all() {
        if (mScriptRuntime.getScriptDisplay() == null) {
            return toScriptArray(mEngineService.getEngines(), mScriptRuntime.bridges);
        }
        int displayId = mScriptRuntime.getScriptDisplay().getId();
        Set<Object> engines = new java.util.LinkedHashSet<>();
        for (ScriptExecution run : mEngineService.getScriptExecutions()) {
            ExecutionConfig config = run.getConfig();
            if (config != null && config.getUiDisplay() != null && config.getUiDisplay().getId() == displayId
                    && run.getEngine() != null) engines.add(run.getEngine());
        }
        return toScriptArray(engines, mScriptRuntime.bridges);
    }

    static Object toScriptArray(Set<?> engines, ScriptBridges bridges) {
        // ScriptEngineManager 增删引擎也锁这个集合。只在锁内取快照，脚本回调放在锁外。
        ArrayList<?> snapshot;
        synchronized (engines) {
            snapshot = new ArrayList<>(engines);
        }
        return bridges.toArray(snapshot);
    }

    /**
     * PDF §2.12（Pro 9.1.10 新增）：启动一个悬浮控制器（带启动/暂停/日志等按钮），
     * 用于控制给定路径的脚本引擎的启停。`options.runImmediately` 决定是否立即启动。
     */
    public FloatingController startFloatingController(String path, ExecutionConfig config,
                                                       boolean runImmediately) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        return FloatingController.start(mScriptRuntime, path,
                config == null ? new ExecutionConfig() : config, runImmediately);
    }

    public ExecutionConfig floatingArguments(ExecutionConfig config, String json) {
        FloatingControllerConfig.readArguments(config, json);
        return config;
    }

    public int stopAll() {
        if (mScriptRuntime.getScriptDisplay() != null) {
            return mEngineService.stopOnDisplay(mScriptRuntime.getScriptDisplay().getId(), java.util.Collections.emptySet());
        }
        return ScriptEngineService.stopAllAcrossProcesses();
    }

    public void stopAllAndToast() {
        if (mScriptRuntime.getScriptDisplay() != null) {
            int count = stopAll();
            if (count > 0) mScriptRuntime.toast("已停止虚拟屏脚本 " + count + " 个");
            return;
        }
        ScriptEngineService.stopAllAcrossProcessesAndToast();
    }


    public void setCurrentEngine(JavaScriptEngine engine) {
        if (mScriptEngine != null)
            throw new IllegalStateException();
        mScriptEngine = engine;
    }

    public JavaScriptEngine myEngine() {
        return mScriptEngine;
    }
}
