// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.text.format.DateFormat;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Arrays;

/** User-initiated display preferences. No phone settings, radio or grants are changed. */
final class GuestPhone {
    static final String KEY = "phoneStyle.";
    private final Helper engine;
    private final String id;

    private GuestPhone(Helper engine, String id) {
        this.engine = engine;
        this.id = id;
    }

    static Bundle handle(Context context, SharedPreferences prefs, Helper owner, String instance,
                         JSONObject args) throws Exception {
        GuestPhone phone = new GuestPhone(owner, instance);
        String op = args.getString("op");
        JSONObject result;
        if ("settings".equals(op)) {
            String out = phone.run("activity", "start-activity", "-W", "--user", "0", "-a",
                    "android.settings.SETTINGS", "-p", "com.android.settings");
            if (!out.contains("Status: ok") || !out.contains("com.android.settings/"))
                throw new IOException("客体未确认打开系统设置");
            result = new JSONObject().put("opened", true);
        } else if ("inspect".equals(op) || "sync".equals(op) || "restore".equals(op)) {
            result = phone.display(context, prefs, op);
        } else throw new IOException("不支持的系统操作");
        Bundle reply = new Bundle();
        reply.putString("json", result.toString());
        return reply;
    }

    private static Object bluetoothAudio(Context context) {
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio == null) return JSONObject.NULL;
            for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                switch (device.getType()) {
                    case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                    case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    case AudioDeviceInfo.TYPE_BLE_HEADSET:
                    case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                    case AudioDeviceInfo.TYPE_HEARING_AID:
                    case AudioDeviceInfo.TYPE_BLE_BROADCAST:
                        return true;
                    default:
                        // A wired, USB or built-in output does not rule out a later BT output.
                        break;
                }
            }
            return false;
        } catch (RuntimeException ignored) { return JSONObject.NULL; }
    }

    private String run(String... args) throws IOException {
        String[] request = new String[args.length + 4];
        request[0] = "exec"; request[1] = id; request[2] = "6000"; request[3] = "/system/bin/cmd";
        System.arraycopy(args, 0, request, 4, args.length);
        String result = engine.call(request);
        String[] lines = result.split("\n");
        if (lines.length == 0 || !"exit=0".equals(lines[0]))
            throw new IOException("客体未确认系统设置请求");
        StringBuilder text = new StringBuilder();
        for (int i = 1; i < lines.length; ++i) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("WARNING: linker:") || line.startsWith("linker: Warning:")) continue;
            if (text.length() > 0) text.append('\n');
            text.append(line);
        }
        return text.toString();
    }

    private static String[] valid(String[] values) throws IOException {
        if (values.length != 3 || !values[0].matches("yes|no|auto|custom_schedule|custom_bedtime")
                || !values[1].matches("12|24|null")
                || (!values[2].equals("null") && (!values[2].matches("[0-9]{1,2}(?:\\.[0-9]{1,8})?")
                     || Float.parseFloat(values[2]) > 5 || Float.parseFloat(values[2]) < 0.3f)))
            throw new IOException("当前显示参数无法安全同步");
        return values;
    }

    private String[] read() throws IOException {
        String night = run("uimode", "night").replaceFirst("^Night mode: ", "");
        return valid(new String[]{night, run("settings", "get", "system", "time_12_24"),
                run("settings", "get", "system", "font_scale")});
    }

    private void write(int index, String value) throws IOException {
        if (index == 0) { run("uimode", "night", value); return; }
        String field = index == 1 ? "time_12_24" : "font_scale";
        if ("null".equals(value)) run("settings", "delete", "system", field);
        else run("settings", "put", "system", field, value);
    }

    private static JSONObject style(String[] s) throws Exception {
        return new JSONObject().put("night", s[0]).put("clock", s[1]).put("font", s[2]);
    }

    private JSONObject display(Context context, SharedPreferences prefs, String op) throws Exception {
        Configuration config = Resources.getSystem().getConfiguration();
        boolean dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        String[] phone = valid(new String[]{dark ? "yes" : "no", DateFormat.is24HourFormat(context) ? "24" : "12",
                Float.toString(config.fontScale)});
        String[] guest = read();
        String key = KEY + id;
        String saved = prefs.getString(key, null);
        if (!"inspect".equals(op)) {
            boolean restore = "restore".equals(op);
            if (restore && saved == null) throw new IOException("此实例没有待恢复的原值");
            String[] next = restore ? valid(saved.split(",", -1)) : phone;
            if (saved == null && !Arrays.equals(guest, next)
                    && !prefs.edit().putString(key, String.join(",", guest)).commit())
                throw new IOException("无法备份显示设置");
            int attempted = -1;
            try {
                for (int i = 0; i < 3; i++) if (!guest[i].equals(next[i])) {
                    attempted = i;
                    write(i, next[i]);
                }
                String[] actual = read();
                if (!Arrays.equals(next, actual)) throw new IOException("显示设置回读不一致");
                guest = actual;
            } catch (Exception error) {
                for (int i = attempted; i >= 0; i--) if (!guest[i].equals(next[i])) {
                    try { write(i, guest[i]); } catch (Exception e) { error.addSuppressed(e); }
                }
                try {
                    if (!Arrays.equals(guest, read())) throw new IOException("原值不一致");
                } catch (Exception rollback) {
                    error.addSuppressed(rollback);
                    throw new IOException("无法确认还原结果，请检查客体设置", error);
                }
                throw new IOException("同步失败，已恢复本次修改前的设置", error);
            }
            if (restore) prefs.edit().remove(key).apply();
        }
        return new JSONObject().put("phone",style(phone)).put("guest",style(guest))
                .put("canRestore",prefs.contains(key)).put("bluetoothAudio",bluetoothAudio(context));
    }
}
