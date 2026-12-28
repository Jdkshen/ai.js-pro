package com.stardust.autojs.engine;

import com.stardust.autojs.core.console.ConsoleView;
import com.stardust.autojs.core.plugin.Plugin;
import com.stardust.autojs.core.content.BroadcastReceiverRegistry;
import com.stardust.autojs.core.content.ScriptBroadcastReceivers;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.api.Images;
import com.stardust.autojs.runtime.api.TouchSession;
import java.util.concurrent.ConcurrentHashMap;

/** Asset-based APIs use the existing Java bridge without rebuilding native binaries. */
public final class QuickJsApiExtensions {
    private static final ConcurrentHashMap<Integer, QuickJsApiExtensions> ACTIVE = new ConcurrentHashMap<>();
    private final ScriptRuntime runtime;
    private final QuickJsHostBridge host;
    private QuickJsApiExtensions(ScriptRuntime runtime, QuickJsHostBridge host) { this.runtime = runtime; this.host = host; }
    static void install(ScriptRuntime runtime, QuickJsHostBridge host) {
        int id = runtime.engines.myEngine().getId();
        QuickJsApiExtensions api = new QuickJsApiExtensions(runtime, host);
        ACTIVE.put(id, api);
        runtime.addCleanable(() -> {
            ACTIVE.remove(id, api);
            api.closeLogFilters();
            api.closeBroadcasts();
        });
    }
    public static QuickJsApiExtensions forEngine(int id) {
        QuickJsApiExtensions api = ACTIVE.get(id);
        if (api == null) throw new IllegalStateException("脚本引擎已经结束");
        return api;
    }
    public Images getImages() { return (Images) runtime.getImages(); }
    public ScriptRuntime getRuntime() { return runtime; }

    public com.stardust.autojs.runtime.api.FloatingController startFloatingController(
            String path, String configJson, String workingDirectory, boolean runImmediately) {
        // Reuse execScriptFile's JSON bridge for nested arguments. The shared controller
        // resolves the target directory if neither workingDirectory nor path is specified.
        com.stardust.autojs.execution.ExecutionConfig config = host.buildExecConfig(configJson, workingDirectory);
        if (!workingDirectory.isEmpty()) config.setWorkingDirectory(workingDirectory);
        return runtime.engines.startFloatingController(path, config, runImmediately);
    }

    // AutoJs.createRuntime() gives each script a separate AccessibilityBridge. Only a
    // snapshot of accepted IDs may cross threads. A UI-thread search must never call JS.
    public void selectWindows(String json) throws org.json.JSONException {
        if (json == null) {
            runtime.accessibilityBridge.setWindowFilter(null);
            return;
        }
        if (com.stardust.autojs.runtime.api.remote.RemoteAutomationBridge.isActive()) {
            throw new UnsupportedOperationException("远程无障碍后端不支持自定义窗口过滤");
        }
        org.json.JSONArray ids = new org.json.JSONArray(json);
        java.util.HashSet<Integer> selected = new java.util.HashSet<>();
        for (int i = 0; i < ids.length(); i++) selected.add(ids.getInt(i));
        runtime.accessibilityBridge.setWindowFilter(window -> selected.contains(window.getId()));
    }
    private final java.util.Set<String> broadcasts = new java.util.HashSet<>();
    private boolean broadcastsClosed;

    public synchronized String registerBroadcast(String[] actions, String[] categories, String[] schemes,
            String permission, boolean exported, long callback, long token) {
        if (broadcastsClosed) throw new IllegalStateException("脚本引擎已经结束");
        BroadcastReceiverRegistry.Handle handle = ScriptBroadcastReceivers.registerNative(
                runtime.uiHandler.getContext().getApplicationContext(), actions, categories, schemes,
                permission, exported, new BroadcastReceiverRegistry.Listener() {
                    @Override public void onIntent(Object intent) {
                        host.postBroadcastIntent(callback, token, intent);
                    }
                    @Override public void onError(Throwable error) {
                        host.postJsCallback(callback, new org.json.JSONArray().put(token)
                                .put(org.json.JSONObject.NULL).put(error.toString()).toString());
                    }
                });
        broadcasts.add(handle.id);
        return ScriptBroadcastReceivers.handleJson(handle);
    }

    public synchronized boolean unregisterBroadcast(String id) {
        return broadcasts.remove(id) && ScriptBroadcastReceivers.unregister(id);
    }

    private synchronized void closeBroadcasts() {
        broadcastsClosed = true;
        for (String id : broadcasts) ScriptBroadcastReceivers.unregister(id);
        broadcasts.clear();
    }
    private static boolean delegateInstalled;
    private volatile long accessibilityCallback;

    // One process-wide delegate, like Events, but separate from Rhino. Iterate active
    // engines instead of retaining a script listener in AccessibilityService forever.
    public void observeAccessibility(long token) {
        if (token == 0) { accessibilityCallback = 0; return; }
        if (runtime.getScriptDisplay() == null) runtime.accessibilityBridge.requestAccessibilityIfNeeded();
        if (com.stardust.view.accessibility.AccessibilityService.Companion.getInstance() == null) {
            throw new IllegalStateException("当前进程没有连接无障碍服务");
        }
        accessibilityCallback = token;
        ensureAccessibilityDelegate();
    }

    private static void ensureAccessibilityDelegate() {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (delegateInstalled) return;
            com.stardust.view.accessibility.AccessibilityService.Companion.addDelegate(9301,
                    new com.stardust.view.accessibility.AccessibilityDelegate() {
                        @Override public java.util.Set<Integer> getEventTypes() { return null; }
                        @Override public boolean onAccessibilityEvent(
                                android.accessibilityservice.AccessibilityService service,
                                android.view.accessibility.AccessibilityEvent event) {
                            if (event == null) return false;
                            String args = null;
                            for (QuickJsApiExtensions api : ACTIVE.values()) {
                                long callback = api.accessibilityCallback;
                                if (callback == 0) continue;
                                try {
                                    if (args == null) args = "[" + com.stardust.view.accessibility
                                            .AccessibilityEventSnapshot.wrapperOf(event).toJson() + "]";
                                    api.host.postJsCallback(callback, args);
                                } catch (RuntimeException error) {
                                    android.util.Log.w("QuickJsApiExtensions", "事件派发失败", error);
                                }
                            }
                            return false;
                        }
                    });
            delegateInstalled = true;
        });
    }
    public long getTouchEventTimeout() { return host.eventsGetTouchTimeout(); }
    public okhttp3.OkHttpClient httpClient() { return host.quickHttpClient(); }

    public okhttp3.RequestBody fileBody(String path, String mime) {
        java.io.File file = new java.io.File(path);
        if (!file.isFile()) throw new IllegalArgumentException("上传文件不存在: " + path);
        if (mime == null || mime.isEmpty()) mime = java.net.URLConnection.guessContentTypeFromName(path);
        return okhttp3.RequestBody.create(okhttp3.MediaType.parse(
                mime == null ? "application/octet-stream" : mime), file);
    }
    public String stageUiRoot(android.view.View view) { return host.stageUiRoot(view); }
    public void discardUiRoot(String token) { host.discardUiRoot(token); }

    public com.stardust.autojs.core.ui.inflater.ProjectResources projectResources() {
        runtime.ui.get(com.stardust.autojs.runtime.api.UI.PROP_ANDROID_RESOURCES, runtime.ui);
        com.stardust.autojs.core.ui.inflater.ProjectResources resources =
                runtime.ui.getResourceParser().getProjectResources();
        if (resources == null) {
            throw new IllegalStateException("请在启用 androidResources 的工程中运行");
        }
        return resources;
    }

    // Existing Java APIs take Scriptable options. Convert data only, without running Rhino code.
    public org.mozilla.javascript.NativeObject options(String json) throws org.json.JSONException {
        org.json.JSONObject values = new org.json.JSONObject(json);
        org.mozilla.javascript.NativeObject result = new org.mozilla.javascript.NativeObject();
        java.util.Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = values.get(key);
            if (value != org.json.JSONObject.NULL) result.put(key, result, value);
        }
        return result;
    }

    public com.stardust.autojs.core.image.ImageWrapper copyImage(org.opencv.core.Mat source) {
        com.stardust.autojs.core.opencv.Mat copy = new com.stardust.autojs.core.opencv.Mat();
        try {
            source.copyTo(copy);
            return com.stardust.autojs.core.image.ImageWrapper.ofMat(copy);
        } catch (RuntimeException | Error e) {
            copy.release();
            throw e;
        }
    }
    // The callback only wakes the script loop. Never evaluate JS in a View's draw/refresh path.
    private final ConcurrentHashMap<String, ConsoleView> logFilters = new ConcurrentHashMap<>();
    private boolean filtersClosed;

    private ConsoleView requireConsole(int windowId, String id) {
        android.view.View view = host.findScriptView(windowId, id);
        if (!(view instanceof ConsoleView)) throw new IllegalArgumentException("需要控制台控件：" + id);
        return (ConsoleView) view;
    }

    public String getLogFilterToken(int windowId, String id) {
        return getLogFilterToken(requireConsole(windowId, id));
    }

    public String getLogFilterToken(ConsoleView view) {
        for (java.util.Map.Entry<String, ConsoleView> entry : logFilters.entrySet())
            if (entry.getValue() == view) return entry.getKey();
        return null;
    }

    public void reloadConsole(int windowId, String id) {
        requireConsole(windowId, id).reload();
    }

    public String bindLogFilter(int windowId, String id, long callback) {
        return bindLogFilter(requireConsole(windowId, id), callback);
    }

    public String bindLogFilter(ConsoleView console, long callback) {
        if (console == null || callback <= 0) throw new IllegalArgumentException("setLogFilter 需要控制台控件和函数");
        synchronized (logFilters) {
            if (filtersClosed) throw new IllegalStateException("脚本引擎已经结束");
            if (!console.hasConsole()) console.setConsole(runtime.console);
            String token = console.beginLogFilter();
            logFilters.put(token, console);
            console.setLogFilterReadyListener(token, () -> {
                if (logFilters.containsKey(token))
                    host.postJsCallback(callback, new org.json.JSONArray().put(token).toString());
            });
            return token;
        }
    }

    public String pollLogFilter(String token) {
        ConsoleView view = logFilters.get(token);
        return view == null ? null : view.pollLogFilter(token);
    }

    public void applyLogFilter(String token, String batch, String mask) {
        ConsoleView view = logFilters.get(token);
        if (view != null) view.applyLogFilter(token, batch, mask);
    }

    public void unbindLogFilter(String token) {
        ConsoleView view = logFilters.remove(token);
        if (view != null) view.endLogFilter(token);
    }

    private void closeLogFilters() {
        synchronized (logFilters) {
            filtersClosed = true;
            for (String token : logFilters.keySet()) unbindLogFilter(token);
        }
    }

    public int bindStudioValue(android.view.View view, String type, long callback) {
        return host.bindStudioValue(view, type, callback);
    }
    public int muteStudioValue(int token, boolean muted) {
        return host.studioEvents.mute(token, muted);
    }
    public void unbindStudioValue(int token) {
        host.studioEvents.unbind(token);
    }
    public TouchSession createTouch(boolean adb) { return new TouchSession(runtime, adb); }

    public String pluginDisplayInfoJson() { return runtime.plugins.displayInfoJson(); }
    public boolean launchPlugin(String packageName) { return runtime.plugins.launch(packageName); }

    public boolean isPluginInstalled(String packageName) {
        return runtime.plugins.isInstalled(packageName);
    }

    /**
     * QuickJS 侧的 `$plugins.load(包名)`：拿插件 SDK 实例 + 入口脚本路径
     * （scripts/qjs-plugins.js 再 require 入口 index.js 并把本对象交给它）。
     *
     * <p>与 Rhino 走的是同一段 Java（{@link com.stardust.autojs.runtime.api.Plugins#load}）：
     * 优先加载文件组件，旧插件走 APK 注册类。QuickJS 没有 TopLevelScope，传给插件的 scope 是 null，
     * 插件不应依赖它（官方 SDK 的插件会自己判空）。
     *
     * @return 宿主侧插件包装对象（getMainScriptPath/getAssetsScriptDir/unwrap）
     */
    public Plugin loadPlugin(String packageName) {
        Plugin plugin = runtime.plugins.load(packageName);
        if (plugin == null) {
            throw new IllegalStateException("插件没安装或缺少 org.autojs.plugin.sdk.registry 元数据：" + packageName);
        }
        return plugin;
    }
    public com.stardust.autojs.core.graphics.ScriptCanvasView findCanvasView(int windowId, String id) {
        return host.findCanvasView(windowId, id);
    }
}
