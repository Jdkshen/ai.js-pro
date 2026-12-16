package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;

/** Normalize the object form without ever replacing a theme token in the saved draft. */
final class StudioGradient {
    private StudioGradient() {}

    static String background(JSONObject box, String fallback) {
        String value = box.optString("background", fallback);
        if (!box.has("gradient")) return value;
        if (LinearGradientSpec.matches(value))
            throw new IllegalArgumentException("请只在 gradient 或 background 中指定一次渐变");
        Object gradient = box.opt("gradient");
        if (gradient instanceof String && LinearGradientSpec.matches((String) gradient))
            return (String) gradient;
        if (!(gradient instanceof JSONObject))
            throw new IllegalArgumentException("需要 {angle:180,colors:[\"#7C5CFF\",\"#22D3A6\"]} 或 linear-gradient(...)");
        JSONObject data = (JSONObject) gradient;
        for (Iterator<String> keys = data.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!key.equals("angle") && !key.equals("colors"))
                throw new IllegalArgumentException("渐变仅支持 angle 和 colors");
        }
        Object angle = data.has("angle") ? data.opt("angle") : 180;
        if (!(angle instanceof Number)) throw new IllegalArgumentException("渐变 angle 需要数字");
        JSONArray stops = data.optJSONArray("colors");
        if (stops == null || stops.length() < 2 || stops.length() > 8)
            throw new IllegalArgumentException("渐变需要 2 至 8 个颜色");
        StringBuilder result = new StringBuilder("linear-gradient(").append(angle).append("deg");
        for (int i = 0; i < stops.length(); i++) {
            Object stop = stops.opt(i);
            if (!(stop instanceof String) || ((String) stop).contains(","))
                throw new IllegalArgumentException("渐变 colors[" + i + "] 需要单个颜色");
            result.append(',').append(stop);
        }
        return result.append(')').toString();
    }

    static String resolve(String value, JSONObject theme) {
        LinearGradientSpec spec = LinearGradientSpec.parse(value);
        StringBuilder result = new StringBuilder("linear-gradient(")
                .append(java.math.BigDecimal.valueOf(spec.angle).stripTrailingZeros().toPlainString()).append("deg");
        for (String stop : spec.colors) {
            if (stop.startsWith("$")) {
                if (theme == null || !theme.has(stop.substring(1)))
                    throw new IllegalArgumentException("渐变引用未定义的主题色 " + stop);
                stop = theme.optString(stop.substring(1));
            }
            result.append(',').append(stop);
        }
        return result.append(')').toString();
    }

    // Keep per-stop variable names even when two palette entries resolve to the same RGB.
    static JSONObject palette(JSONObject source, String resolved) throws JSONException {
        LinearGradientSpec raw = LinearGradientSpec.parse(background(source, ""));
        LinearGradientSpec fill = LinearGradientSpec.parse(resolved);
        JSONArray stops = new JSONArray();
        for (int i = 0; i < raw.colors.size(); i++) {
            stops.put(new JSONObject().put("key", raw.colors.get(i)).put("value", fill.colors.get(i)));
        }
        return new JSONObject().put("angle", fill.angle).put("stops", stops);
    }
}
