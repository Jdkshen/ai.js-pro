package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import com.stardust.autojs.annotation.ScriptInterface;
import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.util.FloatingPermission;

import java.io.File;
import java.util.UUID;

/** Pro-compatible script launcher. The bar is independent of the page that opened it. */
public final class FloatingController {
    private final String path;
    private final LocalFloatingController local;
    private final Context app;
    private final Uri endpoint;
    private final String id = UUID.randomUUID().toString();

    private FloatingController(ScriptRuntime runtime, String requested, ExecutionConfig config) {
        app = runtime.getUiHandler().getContext().getApplicationContext();
        JavaScriptEngine owner = runtime.engines.myEngine();
        Object tag = owner == null ? null : owner.getTag(ExecutionConfig.getTag());
        ExecutionConfig parent = tag instanceof ExecutionConfig ? (ExecutionConfig) tag : null;
        String cwd = owner == null ? null : owner.cwd();
        if ((cwd == null || cwd.isEmpty()) && parent != null) cwd = parent.getWorkingDirectory();
        File base = cwd == null ? null : new File(cwd);
        boolean display = runtime.getScriptDisplay() != null || config.getUiDisplay() != null
                || (parent != null && parent.getUiDisplay() != null);
        String authority = app.getPackageName() + ".floating.controller";
        endpoint = !display && app.getPackageManager().resolveContentProvider(authority, 0) != null
                ? Uri.parse("content://" + authority) : null;
        // Standalone packages and virtual screens retain their own script tree.
        ExecutionConfig mapping = endpoint == null ? null : parent;
        File file = FloatingControllerConfig.target(base, requested, mapping);
        path = file.getPath();
        FloatingControllerConfig.resolveOptions(config, base, mapping);
        if (!FloatingPermission.canDrawOverlays(app)) {
            throw new IllegalStateException("未授权悬浮窗，请先调用 $floaty.requestPermission() 并在系统设置中允许");
        }
        if (endpoint == null) {
            if (config.getWorkingDirectory().isEmpty()) config.setWorkingDirectory(file.getParent());
            if (config.getPath().length == 0) config.setPath(new String[]{config.getWorkingDirectory()});
            local = new LocalFloatingController(runtime, path, config);
        } else {
            local = null;
            Bundle request = new Bundle();
            request.putString("file", path);
            request.putString("config", FloatingControllerConfig.encode(config));
            if (!call("open", request)) throw new IllegalStateException("无法显示脚本悬浮控制条");
        }
    }

    public static FloatingController start(ScriptRuntime runtime, String path, ExecutionConfig config,
                                           boolean runImmediately) {
        FloatingController controller = new FloatingController(runtime, path, config);
        if (runImmediately) {
            try {
                if (!controller.start()) throw new IllegalStateException("脚本控制条未能启动脚本");
            } catch (RuntimeException error) {
                controller.close();
                throw error;
            }
        }
        return controller;
    }

    private boolean call(String method, Bundle extras) {
        Bundle result = app.getContentResolver().call(endpoint, method, id, extras);
        if (result == null) throw new IllegalStateException("脚本控制条服务未响应");
        String error = result.getString("error");
        if (error != null) throw new IllegalStateException(error);
        return result.getBoolean("result");
    }

    @ScriptInterface public boolean start() { return local != null ? local.start() : call("start", null); }
    @ScriptInterface public boolean stop() { return local != null ? local.stop() : call("stop", null); }
    @ScriptInterface public boolean isRunning() { return local != null ? local.isRunning() : call("running", null); }
    @ScriptInterface public boolean toggleLog() { return local != null ? local.toggleLog() : call("log", null); }
    @ScriptInterface public boolean isLogVisible() { return local != null ? local.isLogVisible() : call("logVisible", null); }
    @ScriptInterface public String getPath() { return path; }

    /** Closing from code detaches the bar. Use stop() first to stop the controlled script. */
    @ScriptInterface public void close() {
        if (local != null) local.close();
        else call("close", null);
    }
}
