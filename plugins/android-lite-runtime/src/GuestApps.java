// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.os.Bundle;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** User 0 of the running Android 13 guest. No granting or revoking permissions here.
 * LiteProvider serializes these requests with instance and session changes. */
final class GuestApps {
    private static final String CMD = "/system/bin/cmd";
    private static final String CONTROLLER = "com.android.permissioncontroller";
    private static final String SETTINGS = "com.android.settings";
    private static final String PACKAGE = "[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)*";
    private static final Pattern APP = Pattern.compile("package:(" + PACKAGE + ")\\s+versionCode:([0-9]{1,19})");
    private static final Pattern GRANT = Pattern.compile("([^\\s:]+):\\s+granted=(true|false)(?:,.*)?");
    private final Helper engine;
    private final String instance;

    private GuestApps(Helper engine, String instance) {
        this.engine = engine;
        this.instance = instance;
    }

    static Bundle handle(Helper engine, String selected, String session, String state, JSONObject args)
            throws IOException, JSONException {
        if (session == null || session.isEmpty() || !session.equals(args.opt("sessionId"))
                || selected == null || !selected.matches("i[0-9a-f]{8}") || !selected.equals(args.opt("instanceId")))
            throw new IOException("实例或会话已变化");
        if (engine == null || !"RUNNING".equals(state)) throw new IOException("请先启动虚拟机并等待桌面就绪");
        JSONObject result = new GuestApps(engine, selected).dispatch(args);
        String json = result.put("instanceId", selected).put("sessionId", session).toString();
        if (json.length() > 320000) throw new IOException("客体应用信息过大");
        Bundle out = new Bundle();
        out.putString("json", json);
        return out;
    }

    private JSONObject dispatch(JSONObject args) throws IOException, JSONException {
        String op = args.optString("op");
        if ("list".equals(op)) {
            JSONArray rows = new JSONArray();
            for (Map.Entry<String, Long> app : packages().entrySet()) {
                rows.put(new JSONObject().put("packageName", app.getKey()).put("versionCode", app.getValue()));
            }
            return new JSONObject().put("apps", rows).put("count", rows.length());
        }
        if (!"inspect".equals(op) && !"open".equals(op) && !"permissions".equals(op) && !"details".equals(op))
            throw new IOException("不支持的客体应用操作");
        String pkg = args.optString("packageName");
        // Check exact membership now, not just the supplied name or an old list result.
        if (pkg.length() > 255 || !pkg.matches(PACKAGE) || !packages().containsKey(pkg))
            throw new IOException("客体中未找到这个第三方应用，请刷新列表");
        if ("inspect".equals(op)) return inspect(pkg, command("/system/bin/dumpsys", "package", pkg));
        String page;
        if ("open".equals(op)) {
            // Launcher filters often lack CATEGORY_DEFAULT. Resolve the actual entry
            // like a launcher instead of sending an implicit start-activity intent.
            String entries = command(CMD, "package", "query-activities", "--components", "--user", "0",
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", pkg);
            String component = null;
            for (String line : entries.split("\\n")) {
                String entry = line.trim();
                if (entry.startsWith(pkg + "/") && entry.substring(pkg.length()+1).matches(
                        "\\.?[\\p{L}_$][\\p{L}\\p{N}_$.]*")) {
                    component = entry;
                    break;
                }
            }
            if (component == null || !start(component, "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER"))
                throw new IOException("找不到此应用的桌面启动入口，可打开应用详情");
            page = "app";
        } else if ("permissions".equals(op) && start(CONTROLLER,
                "-a", "android.intent.action.MANAGE_APP_PERMISSIONS", "--es", "android.intent.extra.PACKAGE_NAME", pkg)) {
            page = "permissions";
        } else {
            if (!start(SETTINGS, "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", "package:" + pkg))
                throw new IOException("客体设置无法打开应用详情");
            page = "details";
        }
        return new JSONObject().put("packageName", pkg).put("opened", true).put("page", page);
    }

    private Map<String, Long> packages() throws IOException {
        Map<String, Long> result = new TreeMap<>();
        String raw = command(CMD, "package", "list", "packages", "-3", "--show-versioncode", "--user", "0");
        for (String line : raw.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("WARNING: linker:") || s.startsWith("linker: Warning:")) continue;
            Matcher app = APP.matcher(s);
            if (s.length() > 320 || !app.matches()) throw new IOException("客体返回的应用列表格式异常");
            try {
                result.put(app.group(1), Long.parseLong(app.group(2)));
            } catch (NumberFormatException e) {
                throw new IOException("客体应用版本号无效", e);
            }
        }
        return result;
    }

    // Only the selected package and user, never installer permissions or shared-user peers.
    private static JSONObject inspect(String pkg, String dump) throws IOException, JSONException {
        Set<String> requested = new LinkedHashSet<>();
        Map<String, Boolean> runtime = new LinkedHashMap<>();
        boolean packages = false, found = false, user = false, reported = false;
        boolean inRequests = false, inRuntime = false;
        for (String line : dump.split("\n")) {
            String text = line.trim();
            if (text.isEmpty()) continue;
            if (!packages) {
                packages = text.equals("Packages:");
                continue;
            }
            if (!line.startsWith("  ")) break;
            if (!line.startsWith("    ")) {
                if (found) break;
                found = text.startsWith("Package [" + pkg + "] ");
                continue;
            }
            if (!found) continue;
            if (!line.startsWith("      ")) {
                if (user) break;
                user = text.startsWith("User 0:") && text.contains("installed=true");
                inRequests = text.equals("requested permissions:");
            } else if (inRequests && !text.contains(" ") && !text.contains(":")) {
                requested.add(text);
            } else if (user) {
                if (!line.startsWith("        ")) {
                    inRuntime = text.equals("runtime permissions:");
                    reported |= inRuntime;
                } else if (inRuntime) {
                    Matcher entry = GRANT.matcher(text);
                    if (!entry.matches()) throw new IOException("客体权限状态格式异常");
                    runtime.put(entry.group(1), Boolean.valueOf(entry.group(2)));
                }
            }
        }
        if (!found || !user) throw new IOException("客体未返回此应用的安装信息，请刷新列表");
        JSONArray all = new JSONArray(), rows = new JSONArray();
        int granted = 0;
        for (String name : requested) all.put(name);
        for (Map.Entry<String, Boolean> entry : runtime.entrySet()) {
            if (entry.getValue()) ++granted;
            rows.put(new JSONObject().put("name", entry.getKey()).put("granted", entry.getValue()));
        }
        return new JSONObject().put("packageName", pkg).put("requested", all).put("runtime", rows)
                .put("requestedCount", all.length()).put("runtimeCount", rows.length())
                .put("grantedCount", granted).put("runtimeReported", reported);
    }

    // -W checks the activity manager's result. The helper may return exit=0 even
    // when Android rejected the intent. Restrict the handler to a known package.
    private boolean start(String target, String... intent) throws IOException {
        String[] argv = new String[intent.length + 8];
        String[] prefix = {CMD, "activity", "start-activity", "-W", "--user", "0"};
        System.arraycopy(prefix, 0, argv, 0, prefix.length);
        System.arraycopy(intent, 0, argv, prefix.length, intent.length);
        argv[argv.length-2] = target.contains("/") ? "-n" : "-p";
        argv[argv.length-1] = target;
        String output = exec(argv);
        if (output.contains("unable to resolve Intent") || output.contains("Permission Denial")
                || output.contains("SecurityException") || output.contains("does not exist")) return false;
        if (!output.startsWith("exit=0\n") || output.contains("Error:")
                || !output.contains("\nStatus: ok\n"))
            throw new IOException("客体未确认打开页面，请查看虚拟机画面");
        return true;
    }

    private String command(String... argv) throws IOException {
        String raw = exec(argv);
        if (!raw.startsWith("exit=0\n") && !"exit=0".equals(raw))
            throw new IOException("无法读取客体应用信息，请等待系统就绪");
        return raw.substring("exit=0".length());
    }

    private String exec(String... argv) throws IOException {
        String[] request = new String[argv.length + 3];
        request[0] = "exec";
        request[1] = instance;
        request[2] = "5500";
        System.arraycopy(argv, 0, request, 3, argv.length);
        String raw = engine.call(request).replace("\r\n", "\n");
        if (raw.startsWith("exit=-1\n") || "exit=-1".equals(raw))
            throw new IOException("客体响应超时，请先检查当前画面");
        if (raw.length() >= (1 << 20)) throw new IOException("客体应用信息被截断");
        return raw;
    }
}
