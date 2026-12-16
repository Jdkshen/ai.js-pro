// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Process;
import java.io.IOException;
import java.util.Arrays;
import org.json.JSONObject;

/** Local UI only. The provider serializes requests and revokes the grant on session changes.
 * The helper is an unprivileged app process; UID 0 is tawcroot's guest identity only. */
final class GuestAdmin {
    private static final String[] KEYS = {
            "window_animation_scale", "transition_animation_scale", "animator_duration_scale"
    };
    private static final String CMD = "/system/bin/cmd";
    private static final String WARNING =
            "linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"";
    private final SharedPreferences prefs;
    private String grant, instance;
    private Helper owner;

    GuestAdmin(SharedPreferences prefs) { this.prefs = prefs; }

    void clear() {
        grant = instance = null;
        owner = null;
    }

    boolean enabled(String session) {
        return grant != null && grant.equals(session);
    }

    Bundle handle(Helper engine, String selected, String session, String state, JSONObject args) throws Exception {
        if (session == null || session.isEmpty() || !session.equals(args.opt("sessionId"))
                || selected == null || !selected.matches("i[0-9a-f]{8}") || !selected.equals(args.opt("instanceId")))
            throw new IOException("实例或会话已变化");
        String op = args.optString("op");
        if ("disable".equals(op)) {
            clear(); // Never wait for guest I/O to revoke local access.
            return reply(false, "已关闭本次客体管理", "");
        }
        if (engine == null || !"RUNNING".equals(state)) throw new IOException("客体尚未运行");
        if ("enable".equals(op)) clear();
        else if (!enabled(session) || owner != engine || !selected.equals(instance))
            throw new IOException("客体管理未开启");
        if (!"enable".equals(op) && !"check".equals(op) && !"fast".equals(op) && !"restore".equals(op))
            throw new IOException("不支持此管理动作");
        int uid = Process.myUid();
        try {
            String hello = "\n" + engine.call("hello") + "\n";
            if (uid <= 0 || !hello.contains("\nengine=rootless\n") || !hello.contains("\nuid=" + uid + "\n"))
                throw new IOException("运行组件身份不符");
            if (!"0".equals(exec(engine, selected, "/system/bin/id", "-u")))
                throw new IOException("客体虚拟 UID 核验失败");
        } catch (IOException | RuntimeException e) {
            clear();
            throw e;
        }
        String[] values = read(engine, selected);
        if ("fast".equals(op) || "restore".equals(op))
            values = change(engine, selected, values, "restore".equals(op));
        owner = engine;
        instance = selected;
        grant = session;
        return reply(true, "客体虚拟 UID 0 · 宿主应用 UID " + uid + " · 不提供 su",
                "窗口 " + show(values[0]) + " · 过渡 " + show(values[1]) + " · 动画 " + show(values[2]));
    }

    private static Bundle reply(boolean enabled, String proof, String scale) throws Exception {
        Bundle out = new Bundle();
        out.putString("json", new JSONObject().put("enabled", enabled).put("proof", proof)
                .put("scale", scale).toString());
        return out;
    }

    private static String show(String value) { return "null".equals(value) ? "默认" : value + "×"; }

    // Only fixed argument vectors reach exec. An "ok" helper reply is not the guest exit code.
    private static String exec(Helper h, String id, String... argv) throws IOException {
        String[] request = new String[argv.length + 3];
        request[0] = "exec"; request[1] = id; request[2] = "3000";
        System.arraycopy(argv, 0, request, 3, argv.length);
        String[] lines = h.call(request).split("\n");
        if (lines.length == 0 || !"exit=0".equals(lines[0])) throw new IOException("客体管理命令未成功");
        String output = "";
        for (int i=1; i<lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || WARNING.equals(line) || ("WARNING: " + WARNING).equals(line)) continue;
            if (!output.isEmpty()) throw new IOException("客体管理回执异常");
            output = line;
        }
        return output;
    }

    private static String scale(String value) throws IOException {
        if ("null".equals(value)) return value; // Unset is distinct from the default multiplier.
        if (value.length() > 32 || !value.matches("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]+)?")
                || Float.isInfinite(Float.parseFloat(value))) throw new IOException("客体动画倍率无效");
        return value;
    }

    private static String[] read(Helper h, String id) throws IOException {
        String[] values = new String[KEYS.length];
        for (int i=0; i<KEYS.length; i++)
            values[i] = scale(exec(h, id, CMD, "settings", "get", "global", KEYS[i]));
        return values;
    }

    private static void write(Helper h, String id, int i, String value) throws IOException {
        String result = "null".equals(value)
                ? exec(h, id, CMD, "settings", "delete", "global", KEYS[i])
                : exec(h, id, CMD, "settings", "put", "global", KEYS[i], scale(value));
        if (!result.isEmpty() && !("null".equals(value) && result.matches("Deleted [01] rows?")))
            throw new IOException("客体未确认动画设置");
    }

    private String[] change(Helper h, String id, String[] before, boolean restore) throws IOException {
        String key = "guestAdmin.scale." + id;
        String saved = prefs.getString(key, null);
        if (restore && saved == null) throw new IOException("此实例没有待恢复的动画倍率");
        String[] original = saved == null ? before : saved.split(",", -1);
        if (original.length != KEYS.length) throw new IOException("动画备份无效");
        for (String v : original) scale(v);
        String[] target = restore ? original : new String[]{"0.5", "0.5", "0.5"};
        if (saved == null && !prefs.edit().putString(key, String.join(",", before)).commit()) {
            prefs.edit().remove(key).commit();
            throw new IOException("无法备份原动画倍率，未修改客体");
        }
        int attempted = -1;
        String[] actual;
        try {
            for (int i=0; i<KEYS.length; i++) if (!before[i].equals(target[i])) {
                attempted = i;
                write(h, id, i, target[i]);
            }
            actual = read(h, id);
            if (!Arrays.equals(actual, target)) throw new IOException("动画倍率回读不一致");
        } catch (IOException | RuntimeException failure) {
            // Even a timed-out write might have reached SettingsProvider.
            for (int i=attempted; i>=0; --i) if (!before[i].equals(target[i])) {
                try { write(h, id, i, before[i]); }
                catch (IOException | RuntimeException rollback) { failure.addSuppressed(rollback); }
            }
            try {
                if (!Arrays.equals(read(h, id), before)) throw new IOException("倍率仍不一致");
            } catch (IOException | RuntimeException rollback) {
                failure.addSuppressed(rollback);
                throw new IOException("动画修改失败，回滚未确认；保留备份，请重新连接并还原", failure);
            }
            if (saved == null) prefs.edit().remove(key).commit();
            throw new IOException("动画修改失败，已回滚 · " + failure.getMessage(), failure);
        }
        if (restore && !prefs.edit().remove(key).commit()) {
            prefs.edit().putString(key, saved).commit();
            throw new IOException("动画已还原，备份清理失败");
        }
        return actual;
    }
}
