package com.jdkshen.aijspro.ui.editor;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The same v1 contract applies to imported JSON, local edits and script exports. */
public final class StudioDocument {
    public static final int MAX_BYTES = 32 * 1024;
    public static final int MAX_CHILDREN = 24;
    public static final int MAX_TEXT = 512;
    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    private static final Pattern COLOR = Pattern.compile("#[A-Fa-f0-9]{6}");
    private static final Pattern BLANK = Pattern.compile("[\\s\\p{Z}\\uFEFF]*");

    private StudioDocument() {}

    /** Always return a fresh document, so choosing the template never shares edits. */
    public static JSONObject sample() {
        return parse("{\"version\":1,\"root\":{\"type\":\"vertical\",\"padding\":16,\"children\":["
                + "{\"type\":\"text\",\"id\":\"status\",\"text\":\"等待检测\"},"
                + "{\"type\":\"button\",\"id\":\"simulate\",\"text\":\"模拟检测\"},"
                + "{\"type\":\"button\",\"id\":\"close\",\"text\":\"关闭\"}]},\"actions\":["
                + "{\"source\":\"simulate\",\"event\":\"click\",\"type\":\"setText\","
                + "\"target\":\"status\",\"value\":\"模拟完成，发现 2 个目标\"},"
                + "{\"source\":\"close\",\"event\":\"click\",\"type\":\"close\"}]}");
    }

    public static JSONObject parse(String json) {
        checkSize(json);
        JSONObject document = parseObject(json, 8);
        validate(document);
        return document;
    }

    /** Only the upgrade route may supply a missing v1 version outside the document. */
    static JSONObject parseForUpgrade(String json, Object versionHint) throws JSONException {
        checkSize(json);
        JSONObject doc = parseObject(json, 8);
        if (doc.has("pages") || (doc.has("version") && Integer.valueOf(2).equals(doc.opt("version"))))
            throw new IllegalArgumentException("upgrade 只接受 v1 的 root 和 actions。pages 属于 v2，请用 validate 检查 version=2 的稿件");
        if (!doc.has("version") && Integer.valueOf(1).equals(versionHint)) doc.put("version", 1);
        Checks checks = new Checks(true);
        validate(doc, checks);
        checks.finish();
        return doc;
    }

    /** Read the actual numeric version before dispatching. Never trust a filename or marker. */
    public static JSONObject parseAny(String json) {
        require(json != null && json.length() <= StudioV2.MAX_BYTES
                && json.getBytes(StandardCharsets.UTF_8).length <= StudioV2.MAX_BYTES, "$", "源稿不能超过 128 KiB");
        JSONObject document = parseObject(json, 18);
        int version = number(document.opt("version"), "version");
        if (version == 1) {
            checkSize(json);
            validate(document);
        } else if (version == 2) {
            StudioV2.validate(document);
        } else {
            throw new IllegalArgumentException("version · 只支持版本 1 或 2");
        }
        return document;
    }

    static JSONObject fragment(String json) {
        require(json != null && json.length() <= StudioV2.MAX_BYTES &&
                json.getBytes(StandardCharsets.UTF_8).length <= StudioV2.MAX_BYTES, "$", "请使用 128 KiB 以内的 JSON 对象");
        return parseObject(json, 18);
    }

    private static JSONObject parseObject(String json, int maxDepth) {
        checkEscapes(json);
        // Android's JSONObject(String) accepts non-JSON syntax and overwrites duplicate keys.
        JsonReader reader = new JsonReader(new StringReader(json));
        try {
            JSONObject document = object(read(reader, maxDepth), "$");
            require(reader.peek() == JsonToken.END_DOCUMENT, "$", "内容末尾有多余字符");
            return document;
        } catch (IOException | JSONException | NumberFormatException e) {
            throw new IllegalArgumentException(reader.getPath() + " · JSON 格式错误", e);
        }
    }

    private static Object read(JsonReader reader, int remaining) throws IOException, JSONException {
        String path = reader.getPath();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                require(remaining > 0, path, "嵌套过深");
                JSONObject obj = new JSONObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    require(!obj.has(key), reader.getPath(), "重复字段");
                    obj.put(key, read(reader, remaining - 1));
                }
                reader.endObject();
                return obj;
            case BEGIN_ARRAY:
                require(remaining > 0, path, "嵌套过深");
                JSONArray arr = new JSONArray();
                reader.beginArray();
                while (reader.hasNext()) arr.put(read(reader, remaining - 1));
                reader.endArray();
                return arr;
            case STRING:
                return reader.nextString();
            case NUMBER:
                return integer(reader.nextString(), path);
            case BOOLEAN:
                return reader.nextBoolean();
            default:
                throw new IllegalArgumentException(path + " · 仅支持对象、数组、字符串、布尔值和整数");
        }
    }

    // Gson 2.8 accepts raw control characters and backslash-apostrophe even in strict mode.
    private static void checkEscapes(String json) {
        boolean quoted = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (quoted && c == '\\') {
                require(++i < json.length() && "\"\\/bfnrtu".indexOf(json.charAt(i)) >= 0,
                        "$@" + i, "无效的转义字符");
            } else if (quoted && c < 32) {
                throw new IllegalArgumentException("$@" + i + " · 文本中的控制字符需要转义");
            } else if (!quoted && c >= 'A' && c <= 'Z' && c != 'E') {
                throw new IllegalArgumentException("$@" + i + " · JSON 字面量必须小写");
            }
        }
    }

    public static void validate(JSONObject document) {
        validate(document, new Checks(false));
    }

    private static void validate(JSONObject document, Checks c) {
        c.fields(document, "$", "version", "root", "actions");
        if (document.has("version"))
            c.check(c.integerValue(document.opt("version"), "version") == 1, "version", "只支持版本 1");
        JSONObject root = document.optJSONObject("root");
        c.check(root != null, "root", "需要对象");
        if (root == null) root = new JSONObject();
        c.fields(root, "root", "type", "padding", "children", "background");
        if (root.has("background")) {
            Object bg = root.opt("background");
            c.check(bg instanceof String && COLOR.matcher((String) bg).matches(),
                    "root.background", "背景颜色需要使用 #RRGGBB 格式");
        }
        c.check("vertical".equals(root.opt("type")), "root.type", "只支持纵向布局 vertical");
        int padding = c.integerValue(root.opt("padding"), "root.padding");
        c.check(padding >= 0 && padding <= 48, "root.padding", "内边距应在 0 到 48 之间");
        JSONArray children = root.optJSONArray("children");
        c.check(children != null && children.length() >= 1 && children.length() <= MAX_CHILDREN,
                "root.children", "需要 1 到 24 个控件");
        Map<String, String> types = new HashMap<>();
        for (int i = 0; children != null && i < Math.min(children.length(), MAX_CHILDREN); i++) {
            String path = "root.children[" + i + "]";
            JSONObject child = children.optJSONObject(i);
            if (!c.check(child != null, path, "需要对象")) continue;
            c.fields(child, path, "type", "id", "text", "color", "size", "background");
            Object type = child.opt("type");
            c.check("text".equals(type) || "button".equals(type), path + ".type", "只支持 text 和 button");
            if (child.has("background")) {
                Object background = child.opt("background");
                c.check("button".equals(type) && background instanceof String && COLOR.matcher((String) background).matches(),
                        path + ".background", "按钮背景需要 #RRGGBB 格式");
            }
            Object id = child.opt("id");
            c.check(id instanceof String && ID.matcher((String) id).matches(), path + ".id",
                    "ID 须以英文字母开头，最多 32 位字母、数字或下划线");
            if (id instanceof String && type instanceof String)
                c.check(types.put((String) id, (String) type) == null, path + ".id", "重复 ID " + id);
            String text = c.text(child.opt("text"), path + ".text");
            c.check(!"button".equals(type) || !BLANK.matcher(text).matches(),
                    path + ".text", "按钮名称不能为空");
            if (child.has("color")) {
                Object color = child.opt("color");
                c.check(color instanceof String && COLOR.matcher((String) color).matches(),
                        path + ".color", "颜色需要使用 #RRGGBB 格式");
            }
            if (child.has("size")) {
                int size = c.integerValue(child.opt("size"), path + ".size");
                c.check(size >= 12 && size <= 32, path + ".size", "字号应在 12 到 32 sp 之间");
            }
        }

        JSONArray actions = document.optJSONArray("actions");
        c.check(actions != null && actions.length() <= MAX_CHILDREN, "actions", "需要最多 24 个动作的数组");
        Set<String> bound = new HashSet<>();
        for (int i = 0; actions != null && i < Math.min(actions.length(), MAX_CHILDREN); i++) {
            String path = "actions[" + i + "]";
            JSONObject action = actions.optJSONObject(i);
            if (!c.check(action != null, path, "需要对象")) continue;
            boolean close = "close".equals(action.opt("type"));
            c.check(close || "setText".equals(action.opt("type")), path + ".type", "只支持 close 和 setText");
            if (close) c.fields(action, path, "type", "event", "source");
            else c.fields(action, path, "type", "event", "source", "target", "value");
            c.check("click".equals(action.opt("event")), path + ".event", "只支持 click 事件");
            Object source = action.opt("source");
            c.check("button".equals(types.get(source)), path + ".source", "来源必须指向按钮");
            if (source instanceof String) c.check(bound.add((String) source), path + ".source", "同一按钮只能绑定一次");
            if (!close) {
                c.check("text".equals(types.get(action.opt("target"))), path + ".target", "目标必须指向文本控件");
                c.text(action.opt("value"), path + ".value");
            }
        }
        for (Map.Entry<String, String> entry : types.entrySet()) {
            c.check(!"button".equals(entry.getValue()) || bound.contains(entry.getKey()),
                    "actions", "按钮 " + entry.getKey() + " 未绑定动作");
        }
        // An edited document must remain readable after serialisation.
        checkSize(document.toString());
    }

    private static void checkSize(String json) {
        require(json != null && json.length() <= MAX_BYTES
                && json.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES, "$", "需要不超过 32 KiB 的源稿");
    }

    static int number(Object value, String path) {
        require(value instanceof Number, path, "需要整数");
        return integer(value.toString(), path);
    }

    private static int integer(String token, String path) {
        try {
            return new BigDecimal(token).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException(path + " · 需要有效范围内的整数", e);
        }
    }

    private static JSONObject object(Object value, String path) {
        require(value instanceof JSONObject, path, "需要对象");
        return (JSONObject) value;
    }

    // Ordinary editing/export still fails at the first error. Upgrade can show
    // independent fixes together without accepting a repaired or partial document.
    private static final class Checks {
        private final Map<String,String> errors;

        Checks(boolean collect) {
            errors = collect ? new java.util.LinkedHashMap<>() : null;
        }

        boolean check(boolean valid, String path, String message) {
            if (valid) return true;
            if (errors == null) throw new IllegalArgumentException(path + " · " + message);
            if (errors.size() < 20 && !errors.containsKey(path)) errors.put(path, message);
            return false;
        }

        int integerValue(Object value, String path) {
            try { return number(value, path); }
            catch (IllegalArgumentException e) {
                if (errors == null) throw e;
                check(false, path, "需要整数");
                return 0;
            }
        }

        String text(Object value, String path) {
            try { return literal(value, path); }
            catch (IllegalArgumentException e) {
                if (errors == null) throw e;
                check(false, path, e.getMessage().substring((path + " · ").length()));
                return "";
            }
        }

        void finish() {
            if (errors.isEmpty()) return;
            StringBuilder out = new StringBuilder("upgrade 的 v1 稿件有以下字段错误");
            if (errors.containsKey("$.version"))
                out.append("，请补 document.version=1 或请求顶层 version=1");
            for (Map.Entry<String,String> e : errors.entrySet())
                out.append('\n').append(e.getKey()).append(" · ").append(e.getValue());
            throw new IllegalArgumentException(out
                    .append("\nv1 可接受字段为 version、root、actions。root 必填 type=vertical、padding（整数 0..48）、children，可选 background。")
                    .append("\nchildren[] 支持 type、id、text、color、size 和按钮 background。顶层 actions[] 支持 type、event、source，setText 还需要 target、value。")
                    .append("\n最小示例 {\"version\":1,\"root\":{\"type\":\"vertical\",\"padding\":0,\"children\":[{\"type\":\"text\",\"id\":\"title\",\"text\":\"示例\"}]},\"actions\":[]}")
                    .toString());
        }

        void fields(JSONObject obj, String path, String... expected) {
            check(obj != null, path, "需要对象");
            java.util.List<String> names = java.util.Arrays.asList(expected);
            for (Iterator<String> it = obj.keys(); it.hasNext();) {
                String key = it.next();
                check(names.contains(key), path + "." + key, "不支持这个字段");
            }
            for (String key : expected) {
                if (!"color".equals(key) && !"size".equals(key) && !"background".equals(key)) {
                    check(obj.has(key), path + "." + key, "缺少字段");
                }
            }
        }
    }

    static String literal(Object value, String path) {
        require(value instanceof String && ((String) value).length() <= MAX_TEXT,
                path, "文本最多 512 个 UTF-16 单元");
        String text = (String) value;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                require(++i < text.length() && Character.isLowSurrogate(text.charAt(i)), path, "无效的 Unicode 文本");
            } else {
                require(c != 0 && !Character.isLowSurrogate(c), path, "文本含空字符或无效的 Unicode 字符");
            }
        }
        return text;
    }

    private static void require(boolean valid, String path, String message) {
        if (!valid) throw new IllegalArgumentException(path + " · " + message);
    }
}
