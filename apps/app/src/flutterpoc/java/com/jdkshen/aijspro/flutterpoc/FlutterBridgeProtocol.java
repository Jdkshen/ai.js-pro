package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** One instance per Flutter messenger. The channel is FIFO, so a per-session high
 * water mark also rejects duplicate writes after the original reply was delivered. */
final class FlutterBridgeProtocol {
    private static final List<String> METHODS = Arrays.asList(
            "tasks", "logs", "liveLogs", "logAppearance", "list", "mcpState",
            "run", "runProject", "floatRun", "hostedRun", "stopTasks", "stopAllScripts", "cancelTask",
            "projectBuild", "projectBuildStatus", "projectBuildList", "projectBuildInstall",
            "projectBuildCancelInstall", "projectBuildUpdate");
    private final String session = UUID.randomUUID().toString();
    private final Map<String, Call> pending = new HashMap<>();
    private long sequence;
    private boolean closed;

    interface Dispatcher {
        void dispatch(JSONObject request, Call reply);
    }

    /** Only the channel owner admits requests and cancels waits. Jobs may finish on workers. */
    void handle(String message, Consumer<String> sink, Dispatcher dispatcher) {
        final JSONObject request;
        try {
            request = message == null || message.trim().isEmpty()
                    ? new JSONObject() : new JSONObject(message);
        } catch (JSONException e) {
            sink.accept(json(null, null, e));
            return;
        }
        String method = request.optString("method", "");
        if (!request.has("bridgeProtocol") && !request.has("requestId")) {
            if (closed) {
                sink.accept(error(null, "BRIDGE_SESSION", "页面连接已断开", false, false));
                return;
            }
            boolean offer = ("bootstrap".equals(method) || "appearance".equals(method))
                    && Integer.valueOf(2).equals(request.opt("bridgeMaxProtocol"));
            dispatcher.dispatch(request, new Call(null, offer, sink));
            return;
        }
        String id = request.opt("requestId") instanceof String ? request.optString("requestId") : "";
        if (!Integer.valueOf(2).equals(request.opt("bridgeProtocol"))) {
            sink.accept(error(id, "BRIDGE_PROTOCOL", "不支持的桥协议版本", false, false));
            return;
        }
        if (id.isEmpty() || id.length() > 64) {
            sink.accept(error("", "BRIDGE_INVALID_ARGUMENT", "缺少或无效的 requestId", false, false));
            return;
        }
        if (!id.startsWith(session + ".") || closed) {
            sink.accept(error(id, "BRIDGE_SESSION", "页面连接已更换，请刷新状态", false, false));
            return;
        }
        long order;
        try {
            String suffix = id.substring(session.length() + 1);
            order = Long.parseLong(suffix);
            if (order <= 0 || !Long.toString(order).equals(suffix)) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            sink.accept(error(id, "BRIDGE_INVALID_ARGUMENT", "无效的请求序号", false, false));
            return;
        }
        if (order <= sequence) {
            sink.accept(error(id, "BRIDGE_DUPLICATE", "请求重复或乱序，请核对原操作结果", false, true));
            return;
        }
        sequence = order;
        JSONObject args = request.optJSONObject("args");
        boolean cancel = "cancelBridgeWait".equals(method);
        if (args == null || (!cancel && !METHODS.contains(method))) {
            sink.accept(error(id, "BRIDGE_INVALID_ARGUMENT", "方法或参数格式不正确", false, false));
            return;
        }
        String problem = validate(method, args);
        if (problem != null) {
            sink.accept(error(id, "BRIDGE_INVALID_ARGUMENT", problem, false, false));
            return;
        }
        if (cancel) {
            Call target;
            synchronized (pending) { target = pending.get(args.optString("requestId")); }
            boolean released = target != null && target.reply(error(target.id, "BRIDGE_CANCELLED",
                    "已取消等待，原操作可能仍在执行", false, true));
            sink.accept(json(id, released, null));
            return;
        }
        Call current = new Call(id, false, sink);
        synchronized (pending) { pending.put(id, current); }
        try {
            dispatcher.dispatch(request, current);
        } catch (RuntimeException e) {
            current.reply(current.json(null, e));
        }
    }

    private static String validate(String method, JSONObject args) {
        if ("stopTasks".equals(method)) {
            JSONArray tokens = args.optJSONArray("tokens");
            if (tokens == null || tokens.length() == 0) return "tokens 需要非空数组";
            for (int i = 0; i < tokens.length(); i++) {
                if (!text(tokens.opt(i))) return "tokens 需要有效任务标识";
            }
        } else if ("cancelBridgeWait".equals(method)) {
            if (!text(args.opt("requestId"))) return "缺少要取消等待的 requestId";
        } else if ("cancelTask".equals(method)) {
            if (!text(args.opt("token"))) return "缺少任务 token";
        } else if ("run".equals(method) || "runProject".equals(method) || "floatRun".equals(method)
                || "hostedRun".equals(method)
                || (method.startsWith("projectBuild") && !"projectBuildInstall".equals(method))) {
            if (!text(args.opt("path"))) return "缺少项目或脚本 path";
        }
        if (("projectBuildInstall".equals(method) || "projectBuildUpdate".equals(method)
                || "projectBuildCancelInstall".equals(method)) && !text(args.opt("id"))) {
            return "缺少构建 id";
        }
        if ("projectBuildCancelInstall".equals(method) && !text(args.opt("installationId"))) {
            return "缺少 installationId";
        }
        if ("projectBuildUpdate".equals(method)) {
            if (!Arrays.asList("archive", "restore", "trial", "final").contains(args.opt("action"))) {
                return "无效的构建记录 action";
            }
            if (!text(args.opt("expectedSha256")) || !text(args.opt("expectedStage"))
                    || !(args.opt("expectedArchived") instanceof Boolean)) {
                return "构建记录需要 expectedSha256、expectedStage 和布尔类型的 expectedArchived";
            }
        }
        if ("projectBuild".equals(method)) {
            if (args.has("compileSource") && !(args.opt("compileSource") instanceof Boolean)) {
                return "compileSource 需要布尔值";
            }
            if (args.has("web") && args.optJSONObject("web") == null) return "web 需要对象";
        }
        if ("logs".equals(method) || "liveLogs".equals(method)) {
            for (String key : new String[] {"from", "end", "window", "since", "generation", "maxLines"}) {
                if (!args.has(key)) continue;
                Object value = args.opt(key);
                if (!(value instanceof Integer) && !(value instanceof Long)) return key + " 需要整数";
            }
            if (args.has("textOnly") && !(args.opt("textOnly") instanceof Boolean)) {
                return "textOnly 需要布尔值";
            }
        }
        return null;
    }

    private static boolean text(Object value) {
        return value instanceof String && !((String) value).trim().isEmpty();
    }

    void close() {
        closed = true;
        synchronized (pending) {
            for (Call call : pending.values()) call.sink = null;
            pending.clear();
        }
    }

    final class Call {
        private final String id;
        private final boolean offer;
        private Consumer<String> sink;

        Call(String id, boolean offer, Consumer<String> sink) {
            this.id = id;
            this.offer = offer;
            this.sink = sink;
        }

        // Encode on the same worker as before. Avoid parsing large directory or log replies twice.
        String json(Object data, Throwable error) {
            if (offer && data instanceof JSONObject && error == null) {
                try {
                    ((JSONObject) data).put("bridgeProtocol", 2).put("bridgeSession", session)
                            .put("bridgeMethods", new JSONArray(METHODS));
                } catch (JSONException e) {
                    return FlutterBridgeProtocol.json(null, null, e);
                }
            }
            return FlutterBridgeProtocol.json(id, data, error);
        }

        void rejected(String legacy) {
            reply(id == null ? legacy : error(id, "BRIDGE_BUSY", "请求队列已满，请稍后重试", true, false));
        }

        // Check on the channel thread immediately before launching external UI.
        // Legacy calls have no pending-map entry, but still belong to this owner.
        boolean active() {
            synchronized (pending) { return !closed && sink != null; }
        }

        boolean reply(String value) {
            Consumer<String> target;
            synchronized (pending) {
                if (sink == null) return false;
                target = sink;
                sink = null;
                if (id != null) pending.remove(id);
            }
            target.accept(value);
            return true;
        }
    }

    private static String json(String id, Object data, Throwable failure) {
        if (failure != null) {
            String message = failure.getMessage();
            if (message == null || message.trim().isEmpty()) message = failure.toString();
            String code = failure instanceof SecurityException ? "BRIDGE_PERMISSION_DENIED"
                    : failure instanceof IllegalArgumentException || failure instanceof JSONException
                    ? "BRIDGE_INVALID_ARGUMENT" : failure instanceof UnsupportedOperationException
                    ? "BRIDGE_UNSUPPORTED" : failure instanceof IOException ? "BRIDGE_IO" : "BRIDGE_FAILED";
            return error(id, code, message, false, true);
        }
        try {
            JSONObject response = new JSONObject().put("ok", true).put("data", data == null ? JSONObject.NULL : data);
            if (id != null) response.put("bridgeProtocol", 2).put("requestId", id);
            String result = response.toString();
            if (result != null) return result;
        } catch (JSONException ignored) {
            // The operation already ran. A serialization failure does not authorize replay.
        }
        return error(id, "BRIDGE_ENCODING", "无法编码操作结果", false, true);
    }

    private static String error(String id, String code, String message, boolean retry, boolean unknown) {
        try {
            JSONObject out = new JSONObject().put("ok", false).put("error", message);
            if (id != null) {
                out.put("bridgeProtocol", 2).put("requestId", id).put("message", message)
                        .put("errorCode", code).put("retryable", retry).put("unknownOutcome", unknown);
                if (retry) out.put("retryAfterMs", 1000);
            }
            return out.toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
