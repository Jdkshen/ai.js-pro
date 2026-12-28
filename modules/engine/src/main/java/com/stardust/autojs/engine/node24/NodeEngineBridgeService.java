package com.stardust.autojs.engine.node24;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.engine.Node24JavaScriptEngine;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.execution.SimpleScriptExecutionListener;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.api.FloatingController;
import com.stardust.autojs.script.JavaScriptFileSource;
import com.stardust.autojs.script.ScriptSource;
import com.stardust.autojs.script.StringScriptSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 真实引擎进程里的 app-private 引擎桥，供 :node24 的 Node prelude 调用真实
 * {@link ScriptEngineService}。不使用 AIDL，也不导出；协议为一次 Binder transact 里的 JSON。
 *
 * <p>这份实现同时运行在<b>主进程</b>和 {@code :script} 脚本宿主进程：Node 父引擎可能由任一
 * 进程创建（Flutter 主界面的外部 Run 走 {@code :script}，旧入口仍在主进程）。本服务只暴露
 * 自己进程内真实的 {@link ScriptEngineService} / {@link Node24JavaScriptEngine} 注册表；
 * {@link NodeEngineBridgeScriptService} 是 {@code :script} 的同一实现子类。客户端先查询两个
 * 进程的 {@link NodeEngineBridgeProtocol#OP_STATUS}，选中真正有活动 Node 引擎的进程并全程固定，
 * 不允许把主进程的 id 和 {@code :script} 的 id 混用，也不伪造虚拟 id。
 *
 * <p>职责边界：
 * <ul>
 *   <li>Node→Rhino：在 Node 父引擎所在进程真实创建 Rhino 子执行（并行，不占 :node24 的单任务槽）；</li>
 *   <li>Node→已有引擎：emit/forceStop 落到<b>同一进程</b>的真实 {@link ScriptEngine}；</li>
 *   <li>Rhino→Node：Rhino 侧 {@code execution.engine.emit()} 由
 *       {@link Node24JavaScriptEngine#emit} 直接投递到 Node 轮询队列；本服务负责把
 *       子执行 start/success/exception 事件投递给同进程正在运行的 Node 任务。</li>
 * </ul>
 */
public class NodeEngineBridgeService extends Service {

    private static final String TAG = "NodeEngineBridge";
    private static final Map<String, ExecutionRecord> EXECUTIONS = new ConcurrentHashMap<>();
    private static final AtomicInteger CONTROLLER_SEQ = new AtomicInteger(1);

    private final Binder mBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code != NodeEngineBridgeProtocol.TRANSACT_JSON) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(NodeEngineBridgeProtocol.SERVICE_ACTION);
            String requestJson = data.readString();
            JSONObject response;
            try {
                response = handle(new JSONObject(requestJson == null ? "{}" : requestJson));
            } catch (Throwable error) {
                Log.w(TAG, "engine bridge request failed", error);
                response = error(error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage());
            }
            reply.writeNoException();
            reply.writeString(response.toString());
            return true;
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    @Override public boolean onUnbind(Intent intent) {
        stopOwnedExecutions();
        return false;
    }

    @Override public void onDestroy() {
        stopOwnedExecutions();
        super.onDestroy();
    }

    private void stopOwnedExecutions() { stopOwnedExecutions(-1); }

    public static void stopOwnedExecutions(int ownerId) {
        for (Map.Entry<String, ExecutionRecord> entry : EXECUTIONS.entrySet()) {
            ExecutionRecord record = entry.getValue();
            if (ownerId >= 0 && record.ownerId != ownerId) continue;
            if (!EXECUTIONS.remove(entry.getKey(), record)) continue;
            ScriptEngine child = record.execution == null ? null : record.execution.getEngine();
            try {
                if (child != null && !child.isDestroyed()) child.forceStop();
            } catch (Throwable error) { Log.w(TAG, "Cannot stop owned child", error); }
        }
    }

    private JSONObject handle(JSONObject request) throws Exception {
        String action = request.optString("action", "");
        JSONObject args = request.optJSONObject("args");
        if (args == null) {
            args = new JSONObject();
        }
        ScriptEngineService service = ScriptEngineService.getInstance();
        int ownerId = request.optInt("ownerEngineId", -1);
        if (NodeEngineBridgeProtocol.OP_STATUS.equals(action)) {
            // 发现阶段必须能回答「本进程有没有活动 Node 引擎」，即使 ScriptEngineService
            // 尚未初始化也不能抛错，否则客户端无法区分「不是 owner」与「进程坏了」。
            return ok(engineStatus(ownerId));
        }
        if (service == null) {
            throw new IllegalStateException("ScriptEngineService 尚未初始化");
        }
        switch (action) {
            case NodeEngineBridgeProtocol.OP_MY:
                return ok(myEngine(ownerId));
            case NodeEngineBridgeProtocol.OP_LIST:
                return ok(listEngines(service, ScriptUiDisplay.read(request)));
            case NodeEngineBridgeProtocol.OP_FLOATING_CONTROLLER:
            case NodeEngineBridgeProtocol.OP_EXEC:
                Node24JavaScriptEngine owner = Node24JavaScriptEngine.getRunningEngine(ownerId);
                if (owner == null || owner.isDestroyed()) {
                    throw new IllegalStateException("当前没有正在运行的 Node 引擎");
                }
                Object parentConfig = owner.getTag(ExecutionConfig.getTag());
                ScriptUiDisplay parent = parentConfig instanceof ExecutionConfig
                        ? ((ExecutionConfig) parentConfig).getUiDisplay() : null;
                ScriptUiDisplay expected = ScriptUiDisplay.read(request);
                if (parent != null || expected != null) {
                    if (ownerId < 0 || parent == null || expected == null
                            || parent.getId() != expected.getId() || !parent.action(this).equals(expected.action(this))) {
                        throw new IllegalStateException("Node 父脚本虚拟屏目标已失效，拒绝启动子脚本");
                    }
                    parent.checkAvailable(this);
                }
                if (NodeEngineBridgeProtocol.OP_FLOATING_CONTROLLER.equals(action)) {
                    if (ownerId < 0) throw new IllegalStateException("悬浮控制器缺少所属 Node 引擎");
                    return ok(floatingController(owner.getRuntime(), args, parent));
                }
                return ok(exec(service, args, owner.getId(), parent));
            case NodeEngineBridgeProtocol.OP_EXECUTION:
                return ok(executionState(args.optString("token", "")));
            case NodeEngineBridgeProtocol.OP_EMIT:
                return ok(emit(args));
            case NodeEngineBridgeProtocol.OP_STOP:
                return ok(stop(args));
            case NodeEngineBridgeProtocol.OP_STOP_ALL:
                ScriptUiDisplay source = ScriptUiDisplay.read(request);
                if (source != null) {
                    Node24JavaScriptEngine caller = Node24JavaScriptEngine.getRunningEngine(ownerId);
                    Object tag = caller == null ? null : caller.getTag(ExecutionConfig.getTag());
                    ScriptUiDisplay display = tag instanceof ExecutionConfig ? ((ExecutionConfig) tag).getUiDisplay() : null;
                    if (ownerId < 0 || display == null || display.getId() != source.getId()
                            || !display.action(this).equals(source.action(this))) {
                        throw new IllegalStateException("Node 脚本虚拟屏目标已失效");
                    }
                    return ok(service.stopOnDisplay(display.getId(), java.util.Collections.emptySet()));
                }
                return ok(ScriptEngineService.stopAllAcrossProcesses());
            default:
                throw new IllegalArgumentException("不支持 engines." + action);
        }
    }

    /**
     * 本进程的 owner 状态：是否有活动 Node 引擎、真实 engine id、启动时刻（elapsedRealtime）。
     * 这是客户端在多个候选进程之间做选择的唯一依据，不包含任何虚拟 id。
     */
    private JSONObject engineStatus(int ownerId) throws Exception {
        Node24JavaScriptEngine engine = Node24JavaScriptEngine.getRunningEngine(ownerId);
        JSONObject value = new JSONObject();
        value.put("process", processName());
        value.put("pid", android.os.Process.myPid());
        value.put("serviceReady", ScriptEngineService.getInstance() != null);
        value.put("hasNode", engine != null);
        if (engine != null) {
            value.put("engineId", engine.getId());
            value.put("engine", engine.getClass().getSimpleName());
            value.put("startedAt", engine.getStartedAt());
        }
        return value;
    }

    /** 真实进程名；API 28 以下回退 /proc/self/cmdline（只用于诊断/owner 报告）。 */
    private String processName() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                String name = android.app.Application.getProcessName();
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            byte[] bytes = new byte[256];
            int count;
            try (java.io.FileInputStream input =
                         new java.io.FileInputStream("/proc/self/cmdline")) {
                count = input.read(bytes);
            }
            int length = 0;
            while (length < count && bytes[length] != 0) {
                length++;
            }
            String name = new String(bytes, 0, length,
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            if (!name.isEmpty()) {
                return name;
            }
        } catch (Throwable ignored) {
        }
        return getPackageName();
    }

    /**
     * 当前 Node 任务的真实主进程引擎 id / execArgv。id 就是 ScriptEngineService 里的
     * Node24JavaScriptEngine id，因此 Rhino 的 engines.all() 能按同一 id 找到父引擎。
     */
    private JSONObject myEngine(int ownerId) throws Exception {
        Node24JavaScriptEngine engine = Node24JavaScriptEngine.getRunningEngine(ownerId);
        if (engine == null) {
            throw new IllegalStateException("当前没有正在运行的 Node 引擎");
        }
        return describe(engine);
    }

    private JSONArray listEngines(ScriptEngineService service, ScriptUiDisplay screen) throws Exception {
        JSONArray result = new JSONArray();
        List<ScriptEngine> engines;
        synchronized (service.getEngines()) {
            engines = new ArrayList<>(service.getEngines());
        }
        for (ScriptEngine engine : engines) {
            if (screen != null) {
                Object tag = engine.getTag(ExecutionConfig.getTag());
                ScriptUiDisplay target = tag instanceof ExecutionConfig ? ((ExecutionConfig) tag).getUiDisplay() : null;
                if (target == null || target.getId() != screen.getId()) continue;
            }
            result.put(describe(engine));
        }
        return result;
    }

    private JSONObject describe(ScriptEngine engine) throws Exception {
        JSONObject value = new JSONObject();
        value.put("id", engine.getId());
        value.put("engine", engine.getClass().getSimpleName());
        value.put("className", engine.getClass().getName());
        if (engine instanceof JavaScriptEngine) {
            Object source = ((JavaScriptEngine) engine).getSource();
            value.put("source", source == null ? "" : source.toString());
        }
        Object configTag = engine.getTag(ExecutionConfig.getTag());
        JSONObject arguments = new JSONObject();
        if (configTag instanceof ExecutionConfig) {
            for (Map.Entry<String, Object> entry
                    : ((ExecutionConfig) configTag).getArguments().entrySet()) {
                arguments.put(entry.getKey(), NodeEngineBridgeProtocol.jsonValue(entry.getValue()));
            }
        }
        value.put("execArgv", arguments);
        return value;
    }

    /**
     * execScript 的 source 与 execScriptFile 的 path 共用一个执行入口：
     * - source 模式使用 {@link StringScriptSource}，不落临时文件；
     * - path 模式保持 {@link JavaScriptFileSource}，由脚本自身的引擎指令决定路由；
     * - delay/interval/loopTimes/path/workingDirectory/arguments 全部写入真实
     *   {@link ExecutionConfig}，由 ScriptEngineService 的现有执行循环生效。
     */
    private JSONObject exec(ScriptEngineService service, JSONObject args, int ownerId,
                            ScriptUiDisplay parent) throws Exception {
        String token = args.optString("token", "");
        if (token.isEmpty()) {
            throw new IllegalArgumentException("子执行缺少 token");
        }
        boolean sourceMode = args.has("source") && !args.isNull("source");
        String script = sourceMode ? args.optString("source", "") : "";
        String name = args.optString("name", "");
        File file = null;
        if (!sourceMode) {
            String path = args.optString("path", "");
            if (path.isEmpty()) {
                throw new IllegalArgumentException("execScriptFile 路径不能为空");
            }
            file = new File(path);
            if (!file.isAbsolute()) {
                throw new IllegalArgumentException("execScriptFile 必须是绝对路径：" + path);
            }
            if (!file.isFile()) {
                throw new IllegalArgumentException("脚本不存在：" + path);
            }
        }

        ExecutionConfig config = executionConfig(args, parent, file);
        JSONObject arguments = args.optJSONObject("arguments");

        ScriptSource source = sourceMode
                ? new StringScriptSource(name.isEmpty() ? "Tmp" : name, script)
                : new JavaScriptFileSource(file);
        // 先登记 token 再 execute：子执行线程可能在 execute() 返回前就触发 onStart，
        // 否则会丢掉 engineId，Node 侧 execution.engine() 将永远等不到。
        ExecutionRecord record = new ExecutionRecord(null, ownerId);
        record.source = sourceMode
                ? (name.isEmpty() ? "Tmp" : name) : file.getAbsolutePath();
        record.arguments = arguments;
        EXECUTIONS.put(token, record);
        ScriptExecution execution;
        try {
            execution = service.execute(source, new SimpleScriptExecutionListener() {
            @Override
            public void onStart(ScriptExecution execution) {
                ScriptEngine engine = execution.getEngine();
                Integer engineId = engine == null ? null : engine.getId();
                if (engine != null) {
                    record.engineName = engine.getClass().getSimpleName();
                }
                record.engineId = engineId;
                postToNode(ownerId, NodeEngineBridgeProtocol.executionEvent(
                        token, "start", engineId, new JSONArray()));
            }

            @Override
            public void onSuccess(ScriptExecution execution, Object result) {
                record.done = true;
                record.success = true;
                record.error = null;
                postToNode(ownerId, NodeEngineBridgeProtocol.executionEvent(
                        token, "success", null, new JSONArray()));
            }

            @Override
            public void onException(ScriptExecution execution, Throwable error) {
                record.done = true;
                record.success = false;
                String message = error == null ? "未知异常"
                        : (error.getMessage() == null ? error.toString() : error.getMessage());
                record.error = message;
                JSONArray eventArgs = new JSONArray();
                eventArgs.put(message);
                postToNode(ownerId, NodeEngineBridgeProtocol.executionEvent(
                        token, "exception", null, eventArgs));
            }
            }, config);
        } catch (Throwable error) {
            EXECUTIONS.remove(token);
            throw error;
        }
        record.execution = execution;
        return new JSONObject().put("token", token).put("executionId", execution.getId());
    }

    private static ExecutionConfig executionConfig(JSONObject args, ScriptUiDisplay parent,
                                                   File defaultFile) throws Exception {
        String cwd = args.optString("workingDirectory", "");
        String[] paths = readConfigPath(args);
        if (cwd.isEmpty() && paths.length > 0) cwd = paths[0];
        if (cwd.isEmpty() && defaultFile != null && defaultFile.getParent() != null) {
            cwd = defaultFile.getParent();
        }
        ExecutionConfig config = new ExecutionConfig();
        // SEC-03: share the authorized display, never the parent's UI attach identity.
        if (parent != null) config.setUiDisplay(parent.forChild());
        config.setWorkingDirectory(cwd);
        config.setPath(paths.length == 0 && !cwd.isEmpty() ? new String[]{cwd} : paths);
        config.setDelay(args.optLong("delay", 0));
        config.setInterval(args.optLong("interval", 0));
        config.setLoopTimes(args.optInt("loopTimes", 1));
        applyArguments(config, args.optJSONObject("arguments"));
        return config;
    }

    // A controller belongs to the app, not to the launching Node job. Only its RPC
    // handle is local to this runtime, so another process slot cannot reuse it.
    private static final class ControllerHandle implements AutoCloseable {
        final int id = CONTROLLER_SEQ.getAndIncrement();
        final ScriptRuntime runtime;
        final FloatingController controller;

        ControllerHandle(ScriptRuntime runtime, FloatingController controller) {
            this.runtime = runtime;
            this.controller = controller;
            runtime.putProperty(key(id), this);
            runtime.addCleanable(this);
        }

        static String key(int id) { return "node.floatingController." + id; }

        @Override public void close() {
            runtime.removeProperty(key(id));
            runtime.removeCleanable(this);
        }
    }

    private static Object floatingController(ScriptRuntime runtime, JSONObject args,
                                             ScriptUiDisplay parent) throws Exception {
        String method = args.getString("method");
        if ("open".equals(method)) {
            String path = args.getString("path");
            if (!new File(path).isAbsolute()) {
                throw new IllegalArgumentException("悬浮控制器必须使用绝对路径：" + path);
            }
            FloatingController controller = runtime.engines.startFloatingController(
                    path, executionConfig(args, parent, null), args.optBoolean("runImmediately"));
            return new ControllerHandle(runtime, controller).id;
        }
        Object entry = runtime.getProperty(ControllerHandle.key(args.getInt("handle")));
        if (!(entry instanceof ControllerHandle)) throw new IllegalStateException("悬浮控制器已失效");
        ControllerHandle handle = (ControllerHandle) entry;
        FloatingController controller = handle.controller;
        switch (method) {
            case "start": return controller.start();
            case "stop": return controller.stop();
            case "isRunning": return controller.isRunning();
            case "getPath": return controller.getPath();
            case "toggleLog": return controller.toggleLog();
            case "isLogVisible": return controller.isLogVisible();
            case "close":
                controller.close();
                handle.close();
                return true;
            default: throw new IllegalArgumentException("不支持的悬浮控制器操作：" + method);
        }
    }

    /**
     * ExecutionConfig.path 接受字符串或字符串数组；wire 字段叫 configPath，
     * 以便和 execScriptFile 自己的脚本文件字段 path 区分。
     */
    private static String[] readConfigPath(JSONObject args) throws Exception {
        Object raw = args.opt("configPath");
        if (raw == null || raw == JSONObject.NULL) {
            return new String[0];
        }
        List<String> values = new ArrayList<>();
        if (raw instanceof JSONArray) {
            JSONArray array = (JSONArray) raw;
            for (int i = 0; i < array.length(); i++) {
                Object item = array.opt(i);
                if (item == null || item == JSONObject.NULL) {
                    continue;
                }
                String value = String.valueOf(item);
                if (!value.isEmpty()) {
                    values.add(value);
                }
            }
        } else if (!(raw instanceof JSONObject)) {
            String value = String.valueOf(raw);
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return values.toArray(new String[0]);
    }

    private static void applyArguments(ExecutionConfig config, JSONObject arguments)
            throws Exception {
        if (arguments == null) {
            return;
        }
        java.util.Iterator<String> keys = arguments.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = javaValue(arguments.opt(key));
            config.setArgument(key, value);
        }
    }

    private JSONObject executionState(String token) throws Exception {
        ExecutionRecord record = EXECUTIONS.get(token);
        if (record == null) {
            throw new IllegalArgumentException("未知 execution token：" + token);
        }
        JSONObject value = new JSONObject();
        value.put("token", token);
        if (record.execution != null) {
            value.put("executionId", record.execution.getId());
        }
        if (record.engineId != null) {
            value.put("engineId", record.engineId.intValue());
        }
        if (record.engineName != null) {
            value.put("engine", record.engineName);
            value.put("className", "com.stardust.autojs.engine." + record.engineName);
        }
        value.put("source", record.source);
        value.put("execArgv", record.arguments == null ? new JSONObject() : record.arguments);
        value.put("done", record.done);
        // 子执行结束状态如实回报：成功/异常都是真实 listener 回调，不把「已结束」伪装成仍在运行。
        if (record.done) {
            value.put("success", record.success);
        }
        if (record.error != null) {
            value.put("error", record.error);
        }
        return value;
    }

    private boolean emit(JSONObject args) throws Exception {
        int targetId = args.optInt("target", Integer.MIN_VALUE);
        String event = args.optString("event", "");
        if (targetId == Integer.MIN_VALUE || event.isEmpty()) {
            throw new IllegalArgumentException("emit 需要 target 与 event");
        }
        // 兼容两种 payload：数组（新协议）与单个对象（历史调用）。
        JSONArray rawArgs = args.optJSONArray("args");
        if (rawArgs == null) {
            rawArgs = new JSONArray();
            if (args.has("payload")) {
                rawArgs.put(args.opt("payload"));
            }
        }
        ScriptEngine target = findEngine(targetId);
        if (target == null) {
            throw new IllegalArgumentException("目标引擎不存在或已结束：" + targetId);
        }
        if (target instanceof Node24JavaScriptEngine) {
            JSONObject payload = NodeEngineBridgeProtocol.engineEvent(targetId, event, rawArgs);
            if (!((Node24JavaScriptEngine) target).postEvent(
                    NodeEngineBridgeProtocol.EVENT_ENGINE, payload)) {
                throw new IllegalStateException("目标 Node 引擎不在运行：" + targetId);
            }
            return true;
        }
        if (target instanceof JavaScriptEngine) {
            Object[] values = target instanceof com.stardust.autojs.engine.RhinoJavaScriptEngine
                    ? NodeRhinoEventArguments.decode(
                            ((com.stardust.autojs.engine.RhinoJavaScriptEngine) target).getScriptable(), rawArgs)
                    : NodeEngineBridgeProtocol.javaArgs(rawArgs);
            ((JavaScriptEngine) target).emit(event, values);
            return true;
        }
        throw new UnsupportedOperationException("引擎不支持 emit：" + target.getClass().getName());
    }

    private boolean stop(JSONObject args) {
        int targetId = args.optInt("target", Integer.MIN_VALUE);
        if (targetId == Integer.MIN_VALUE) {
            throw new IllegalArgumentException("stop 需要 target");
        }
        ScriptEngine target = findEngine(targetId);
        if (target == null) {
            return false;
        }
        target.forceStop();
        return true;
    }

    private static ScriptEngine findEngine(int id) {
        ScriptEngineService service = ScriptEngineService.getInstance();
        if (service == null) {
            return null;
        }
        synchronized (service.getEngines()) {
            for (ScriptEngine engine : service.getEngines()) {
                if (engine.getId() == id) {
                    return engine;
                }
            }
        }
        return null;
    }

    private static void postToNode(int ownerId, JSONObject payload) {
        try {
            Node24JavaScriptEngine owner = Node24JavaScriptEngine.getRunningEngine(ownerId);
            if (owner != null) owner.postEvent(NodeEngineBridgeProtocol.EVENT_ENGINE, payload);
        } catch (Throwable error) {
            Log.w(TAG, "post execution event to Node failed", error);
        }
    }

    private static Object javaValue(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return null;
        }
        if (value instanceof JSONObject) {
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            JSONObject object = (JSONObject) value;
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                map.put(key, javaValue(object.opt(key)));
            }
            return map;
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            List<Object> list = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) {
                list.add(javaValue(array.opt(i)));
            }
            return list;
        }
        return value;
    }

    private static JSONObject ok(Object value) {
        JSONObject response = new JSONObject();
        try {
            response.put("ok", true);
            if (value != null) {
                response.put("value", value);
            }
        } catch (Throwable ignored) {
        }
        return response;
    }

    private static JSONObject error(String message) {
        JSONObject response = new JSONObject();
        try {
            response.put("ok", false).put("error", message == null ? "引擎桥失败" : message);
        } catch (Throwable ignored) {
        }
        return response;
    }

    private static final class ExecutionRecord {
        final int ownerId;
        String source;
        JSONObject arguments;
        volatile ScriptExecution execution;
        volatile Integer engineId;
        volatile String engineName;
        volatile boolean done;
        volatile boolean success;
        volatile String error;

        ExecutionRecord(ScriptExecution execution, int ownerId) {
            this.execution = execution;
            this.ownerId = ownerId;
        }
    }
}
