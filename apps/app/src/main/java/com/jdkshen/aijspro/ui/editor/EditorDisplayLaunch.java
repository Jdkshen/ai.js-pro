package com.jdkshen.aijspro.ui.editor;

import org.json.JSONException;
import org.json.JSONObject;

/** Uses the phone's display controller even when the MCP server is off. */
final class EditorDisplayLaunch {
    private EditorDisplayLaunch() {}

    interface Control {
        JSONObject call(JSONObject args);
    }

    static String run(String path, Control control) throws JSONException {
        return run(path, 1, control);
    }

    static String run(String path, int slot, Control backend) throws JSONException {
        if (slot < 1 || slot > 3) throw new IllegalArgumentException("请选择 1 至 3 号虚拟屏");
        Control control = args -> {
            try {
                return backend.call(args.put("slot", slot));
            } catch (JSONException error) {
                throw new IllegalStateException("虚拟屏编号无效", error);
            }
        };
        JSONObject state = request(control, new JSONObject().put("op", "status"));
        if (Boolean.FALSE.equals(state.opt("active"))) {
            state = request(control, new JSONObject().put("op", "start"));
        }
        int id = displayId(state);
        JSONObject script = request(control, new JSONObject().put("op", "script")
                .put("displayId", id).put("path", path));
        if (displayId(script) != id) throw new IllegalStateException("虚拟屏已变化，请查看运行日志");
        switch (script.optString("status")) {
            case "COMPLETED":
                return "脚本已完成，输出见运行日志";
            case "STARTED":
                return "脚本已启动，输出见运行日志";
            case "ATTACHED":
                // Do not reopen an existing minimized window or change its size.
                if (!script.getBoolean("previewActive")) {
                    try {
                        JSONObject shown = request(control, new JSONObject().put("op", "preview")
                                .put("displayId", id).put("on", true));
                        if (displayId(shown) != id || !shown.getBoolean("previewActive")) {
                            return "脚本已启动，请在虚拟屏页确认小窗状态";
                        }
                    } catch (Exception error) {
                        return "脚本已启动，显示小窗失败：" + error.getMessage();
                    }
                }
                return "已在虚拟屏运行，可从小窗顶部三点菜单或虚拟屏页停止";
            default:
                throw new IllegalStateException("未确认脚本运行状态，请查看运行日志");
        }
    }

    private static JSONObject request(Control control, JSONObject args) {
        JSONObject reply = control.call(args);
        if (!Boolean.TRUE.equals(reply.opt("ok"))) {
            throw new IllegalStateException(reply.optString("error", "虚拟屏操作未完成"));
        }
        boolean legacy = !reply.has("backend");
        boolean internal = "internal-adb".equals(reply.optString("backend"));
        boolean ready = (legacy || internal || "shizuku".equals(reply.optString("backend")))
                && Boolean.TRUE.equals(reply.opt(legacy ? "shizukuRunning" : "backendRunning"))
                && Boolean.TRUE.equals(reply.opt(legacy ? "shizukuAuthorized" : "backendAuthorized"));
        boolean canWake = internal && Boolean.TRUE.equals(reply.opt("backendOnDemand"))
                && Boolean.FALSE.equals(reply.opt("active")) && "status".equals(args.optString("op"));
        if (!ready && !canWake) {
            throw new IllegalStateException(internal ? "请在虚拟屏连接设置中检查内置 ADB 配对和无线调试"
                    : "请从侧栏打开「虚拟屏」，启动 Shizuku 并完成授权");
        }
        return reply;
    }

    private static int displayId(JSONObject state) {
        Object id = state.opt("displayId");
        if (!Boolean.TRUE.equals(state.opt("active")) || !(id instanceof Integer) || (int) id <= 0
                || !(state.opt("previewActive") instanceof Boolean)) {
            throw new IllegalStateException("未确认虚拟屏状态，请刷新");
        }
        return (int) id;
    }
}
