package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Version 2 stores pages with nested, independently positioned controls. No script evaluation. */
public final class StudioV2 {
    public static final int MAX_BYTES = 128 * 1024;
    public static final int MAX_PAGES = 8;
    public static final int MAX_NODES = 128;
    public static final int MAX_DEPTH = 6;

    private StudioV2() {}

    /** Semantic issues have independent paths. Syntax errors still come from the strict parser. */
    public static final class ValidationException extends IllegalArgumentException {
        private final JSONArray errors;

        ValidationException(JSONArray errors) {
            super(errors.optJSONObject(0).optString("path") + " · " + errors.optJSONObject(0).optString("message")
                    + (errors.length() > 1 ? "（共 " + errors.length() + " 处）" : ""));
            this.errors = errors;
        }

        public JSONArray errors() { return errors; }
    }

    public static JSONObject parse(String json) {
        JSONObject doc = StudioDocument.parseAny(json);
        if (doc.optInt("version") != 2) throw new IllegalArgumentException("version · 需要版本 2 的源稿");
        return doc;
    }

    public static void validate(JSONObject doc) {
        StudioV2Validator.validate(doc == null ? null : StudioPatterns.expand(doc));
    }

    public static JSONObject edit(JSONObject doc, JSONObject op) {
        validate(doc);
        try {
            JSONObject result = new JSONObject(doc.toString());
            StudioV2Edit.apply(result, op);
            validate(result);
            // Detach nested objects supplied by the caller (node, page or action).
            return new JSONObject(result.toString());
        } catch (JSONException e) {
            throw new IllegalArgumentException("无法应用修改 · " + e.getMessage(), e);
        }
    }

    public static JSONObject find(JSONObject doc, String id) {
        if (doc == null || id == null) return null;
        return find(doc.optJSONArray("pages"), id, MAX_DEPTH);
    }

    private static JSONObject find(JSONArray siblings, String id, int remaining) {
        if (siblings == null) return null;
        for (int i = 0; i < siblings.length(); i++) {
            JSONObject item = siblings.optJSONObject(i);
            if (item == null) continue;
            if (id.equals(item.optString("id"))) return item;
            if (remaining > 0 && !item.has("repeat")) {
                JSONObject child = find(item.optJSONArray("children"), id, remaining - 1);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static JSONObject page(String id, String name, int height, String background, JSONArray children)
            throws JSONException {
        return new JSONObject().put("id", id).put("name", name).put("width", 340).put("height", height)
                .put("background", background).put("children", children);
    }

    private static JSONObject node(String id, String type, int x, int y, int w, int h, String text)
            throws JSONException {
        JSONObject n = new JSONObject().put("id", id).put("type", type).put("x", x).put("y", y)
                .put("width", w).put("height", h);
        if (text != null) n.put("text", text);
        return n;
    }

    private static JSONObject action(String type, String target) throws JSONException {
        JSONObject action = new JSONObject().put("type", type);
        if (target != null) action.put("target", target);
        return action;
    }

    public static JSONObject sample() {
        try {
            JSONArray header = new JSONArray()
                    .put(node("badge", "text", 0, 0, 260, 24, "图色工具").put("color", "#C7DAFF").put("size", 14))
                    .put(node("title", "text", 0, 30, 260, 42, "图片检测").put("color", "#FFFFFF")
                            .put("size", 28).put("bold", true))
                    .put(node("status", "text", 0, 80, 260, 42, "等待检测").put("color", "#FFFFFF"));
            JSONArray home = new JSONArray()
                    .put(node("hero", "card", 16, 16, 308, 158, null).put("background", "#173565")
                            .put("radius", 22).put("padding", 18).put("children", header))
                    .put(node("note", "text", 20, 186, 300, 40, "本地模拟，不读取图片").put("size", 14).put("color", "#526380"))
                    .put(node("meter", "progress", 20, 226, 300, 18, null).put("value", 65))
                    .put(node("run", "materialButton", 16, 266, 308, 54, "模拟检测").put("radius", 16)
                            .put("action", action("setText", "status").put("value", "模拟完成，发现 2 个目标")))
                    .put(node("settings", "button", 16, 332, 148, 50, "设置").put("radius", 14)
                            .put("background", "#DFE8FB").put("color", "#153D83").put("action", action("page", "page2")))
                    .put(node("close", "button", 176, 332, 148, 50, "关闭").put("radius", 14)
                            .put("background", "#EAEFF7").put("color", "#30405F").put("action", action("close", null)));
            JSONArray options = new JSONArray()
                    .put(node("optionsTitle", "text", 20, 20, 300, 44, "设置").put("size", 26).put("bold", true))
                    .put(node("label", "text", 20, 72, 300, 32, "演示控件，仅供试用").put("size", 14).put("color", "#526380"))
                    .put(node("taskName", "input", 20, 116, 300, 54, "任务名称"))
                    .put(node("alerts", "switch", 20, 182, 300, 48, "完成后提醒").put("checked", true))
                    .put(node("keep", "checkbox", 20, 234, 300, 48, "保留检测结果"))
                    .put(node("line", "divider", 20, 288, 300, 8, null).put("background", "#DFE8FB"))
                    .put(node("thresholdLabel", "text", 20, 308, 300, 36, "识别阈值"))
                    .put(node("threshold", "slider", 20, 348, 300, 46, null).put("value", 65))
                    .put(node("back", "materialButton", 16, 412, 308, 50, "返回首页").put("radius", 14)
                            .put("action", action("page", "page1")))
                    .put(node("closeSettings", "button", 16, 474, 308, 50, "关闭").put("radius", 14)
                            .put("background", "#EAEFF7").put("color", "#30405F").put("action", action("close", null)));
            JSONObject doc = new JSONObject().put("version", 2).put("pages", new JSONArray()
                    .put(page("page1", "首页", 560, "#F5F7FB", home))
                    .put(page("page2", "设置", 560, "#F5F7FB", options)));
            validate(doc);
            return doc;
        } catch (JSONException e) {
            throw new IllegalArgumentException("模板初始化失败", e);
        }
    }

    /** Convert flow to a single vertical lane. Existing IDs and click targets remain unchanged. */
    public static JSONObject upgrade(JSONObject v1) {
        StudioDocument.validate(v1);
        try {
            JSONObject root = v1.getJSONObject("root");
            JSONArray children = root.getJSONArray("children"), actions = v1.getJSONArray("actions");
            int padding = root.getInt("padding"), y = padding;
            JSONArray rows = new JSONArray();
            String pageId = "page1";
            for (int i = 0; i < children.length(); i++) {
                JSONObject old = children.getJSONObject(i);
                String id = old.getString("id");
                int height = Math.max(50, old.optInt("size", 16) * 2);
                JSONObject row = node(id, old.getString("type"), padding, y, 340 - padding * 2, height, old.getString("text"));
                if (old.has("size")) row.put("size", old.getInt("size"));
                if (old.has("color")) row.put("color", old.getString("color"));
                if (old.has("background")) row.put("background", old.getString("background"));
                for (int j = 0; j < actions.length(); j++) {
                    JSONObject wire = actions.getJSONObject(j);
                    if (!id.equals(wire.getString("source"))) continue;
                    JSONObject mapped = action(wire.getString("type"), wire.has("target") ? wire.getString("target") : null);
                    if (wire.has("value")) mapped.put("value", wire.getString("value"));
                    row.put("action", mapped);
                }
                rows.put(row);
                y += height + 8;
            }
            for (int i = 2; find(rows, pageId, 0) != null; i++) pageId = "page" + i;
            JSONObject first = page(pageId, "首页", Math.max(560, y + padding), root.optString("background", "#F5F7FB"), rows);
            JSONObject result = new JSONObject().put("version", 2).put("pages", new JSONArray().put(first));
            validate(result);
            return result;
        } catch (JSONException e) {
            throw new IllegalArgumentException("旧稿升级失败", e);
        }
    }
}
