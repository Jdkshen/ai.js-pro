package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.jdkshen.aijspro.ui.editor.StudioV2.*;

final class StudioV2Validator {
    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    private static final Pattern COLOR = Pattern.compile("#[a-fA-F0-9]{6}");
    private static final Set<String> TYPES = new HashSet<>(Arrays.asList("text", "button", "input", "switch",
            "checkbox", "slider", "progress", "image", "card", "group", "divider", "materialButton", "fab"));
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("id", "type", "x", "y", "width", "height",
            "text", "size", "color", "background", "gradient", "backgroundImage", "backgroundScale",
            "radius", "padding", "alpha", "bold", "hidden", "locked",
            "paddingLeft", "paddingTop", "paddingRight", "paddingBottom", "paddingX", "paddingY", "inset",
            "maxLines", "ellipsize",
            "checked", "align", "value", "action", "weight", "fillWidth", "autoHeight", "allowOverlap", "password"));
    private static final Set<String> CONTAINER = new HashSet<>(Arrays.asList("children", "layout", "gap", "scroll"));

    private final Set<String> allIds = new HashSet<>();
    private final Set<String> pageIds = new HashSet<>();
    private final Map<String, String> textPages = new HashMap<>();
    private final List<Runnable> links = new ArrayList<>();
    private final JSONArray errors = new JSONArray();
    private JSONObject theme;
    private int count;
    private String pageId, id;

    static boolean acceptsType(String type) { return TYPES.contains(type); }

    static boolean acceptsKey(String type, String key) {
        return KEYS.contains(key) || ("card".equals(type) || "group".equals(type)) && CONTAINER.contains(key);
    }

    static void validate(JSONObject doc) {
        StudioV2Validator index = new StudioV2Validator();
        index.inspect(doc);
        if (index.errors.length() > 0) throw new ValidationException(index.errors);
        String raw = doc.toString();
        check(raw != null && raw.length() <= MAX_BYTES && raw.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES,
                "$", "源稿不能超过 128 KiB");
    }

    private void inspect(JSONObject doc) {
        if (doc == null) { error("$", "需要对象"); return; }
        fields(doc, "$", "version", "pages", "theme");
        range(doc, "version", 2, 2, "$");
        if (doc.has("theme")) {
            theme = doc.optJSONObject("theme");
            if (theme == null || theme.length() > 64) error("theme", "主题需要对象，最多 64 个颜色变量");
            else for (Iterator<String> it = theme.keys(); it.hasNext();) {
                String key = it.next();
                if (!ID.matcher(key).matches()) error("theme." + key, "变量名应符合 ID 格式");
                if (!isColor(theme.opt(key))) error("theme." + key,
                        "当前 theme 仅支持 #RRGGBB 颜色变量。圆角、间距和字号请分别写入 radius、gap 和 size");
            }
        }
        JSONArray pages = doc.optJSONArray("pages");
        if (pages == null || pages.length() < 1 || pages.length() > MAX_PAGES) {
            error("pages", "需要 1 至 8 个页面");
            return;
        }
        for (int i = 0; i < pages.length(); i++) {
            String at = "pages[" + i + "]";
            JSONObject page = pages.optJSONObject(i);
            pageId = id = null;
            if (page == null) { error(at, "需要页面对象"); continue; }
            pageId = claim(page, at);
            if (pageId != null) pageIds.add(pageId);
            fields(page, at, "id", "name", "width", "height", "background", "gradient", "backgroundImage", "backgroundScale", "children",
                    "layout", "gap", "scroll", "padding", "autoHeight",
                    "paddingLeft", "paddingTop", "paddingRight", "paddingBottom", "paddingX", "paddingY", "inset", "fitMode");
            if (page.has("fitMode") && !Arrays.asList("auto", "proportional", "width").contains(page.opt("fitMode")))
                error(at + ".fitMode", "适配方式仅支持 auto、proportional 或 width");
            String name = literal(page.opt("name"), at + ".name");
            if (name != null && name.trim().isEmpty()) error(at + ".name", "页面名称不能为空");
            range(page, "width", 240, 800, at);
            range(page, "height", 240, 2400, at);
            padding(page, at);
            flag(page, "autoHeight", at);
            background(page, at, true);
            visit(page, at, 1);
        }
        // Resolve references only after every target was collected, even when geometry was invalid.
        for (Runnable link : links) link.run();
    }

    private void padding(JSONObject box, String at) {
        for (String key : new String[]{"padding", "paddingLeft", "paddingTop", "paddingRight", "paddingBottom",
                "paddingX", "paddingY", "inset"})
            if (box.has(key)) range(box, key, 0, 96, at);
    }

    private String claim(JSONObject obj, String path) {
        Object value = obj.opt("id");
        id = null;
        if (!(value instanceof String) || !ID.matcher((String) value).matches()) {
            error(path + ".id", "ID 须以英文字母开头，最多 32 位字母、数字或下划线");
            return null;
        }
        id = (String) value;
        if (!allIds.add(id)) error(path + ".id", "重复 ID " + id);
        return id;
    }

    private void visit(JSONObject owner, String parent, int depth) {
        if (owner.has("layout") && !Arrays.asList("absolute", "row", "column").contains(owner.opt("layout"))) {
            error(parent + ".layout", "布局仅支持 absolute、row、column");
        }
        if (owner.has("gap")) range(owner, "gap", 0, 96, parent);
        flag(owner, "scroll", parent);
        JSONArray list = owner.optJSONArray("children");
        if (list == null) { error(parent + ".children", "需要控件数组"); return; }
        if (list.length() == 0) return;
        if (depth > MAX_DEPTH) { error(parent + ".children", "控件最多嵌套 6 层"); return; }
        if (list.length() > MAX_NODES - count) { error(parent + ".children", "整稿最多 128 个控件"); return; }
        count += list.length();
        String layout = owner.optString("layout", "absolute");
        for (int i = 0; i < list.length(); i++) {
            String at = parent + ".children[" + i + "]";
            JSONObject n = list.optJSONObject(i);
            id = null;
            if (n == null) { error(at, "需要控件对象"); continue; }
            String nodeId = claim(n, at);
            if (!TYPES.contains(n.opt("type"))) error(at + ".type", "不支持此控件类型");
            String type = n.optString("type");
            boolean container = type.equals("card") || type.equals("group");
            for (Iterator<String> it = n.keys(); it.hasNext();) {
                String key = it.next();
                if (!KEYS.contains(key) && !(container && CONTAINER.contains(key))) error(at + "." + key, "不支持这个字段");
            }
            if (type.equals("text") && nodeId != null) textPages.put(nodeId, pageId);
            range(n, "x", 0, 2400, at);
            range(n, "y", 0, 2400, at);
            range(n, "width", 8, 2400, at);
            range(n, "height", 8, 2400, at);
            if (n.has("weight")) {
                range(n, "weight", 1, 100, at);
                if ("absolute".equals(layout)) error(at + ".weight", "等分需要父容器为 row 或 column");
                if ("column".equals(layout) && (owner.optBoolean("autoHeight") || n.optBoolean("autoHeight"))) {
                    error(at + ".weight", "纵向等分需要容器和等分项关闭自动高度");
                }
            }
            if (n.optBoolean("fillWidth") && "row".equals(layout)) error(at + ".fillWidth", "横排请使用 weight 分配宽度");
            if (n.has("text")) {
                String text = literal(n.opt("text"), at + ".text");
                if ("image".equals(type) && text != null && !text.isEmpty()
                        && !text.matches("[a-zA-Z_][a-zA-Z_0-9]*") && !(text.startsWith("/") && !text.startsWith("//")
                        && !text.contains("/../") && !text.matches("(?s).*\\p{Cntrl}.*"))) {
                    error(at + ".text", "图片只接受本地资源名或绝对路径");
                }
            }
            if (n.has("size")) range(n, "size", 10, 48, at);
            if (n.has("radius")) range(n, "radius", 0, 200, at);
            padding(n, at);
            if (n.has("maxLines")) {
                if (!"text".equals(type)) error(at + ".maxLines", "仅文本 text 支持行数上限");
                range(n, "maxLines", 1, 64, at);
            }
            if (n.has("ellipsize")) {
                if (!"text".equals(type)) error(at + ".ellipsize", "仅文本 text 支持省略方式");
                else if (!Arrays.asList("end", "none").contains(n.opt("ellipsize")))
                    error(at + ".ellipsize", "省略方式仅支持 end 或 none");
            }
            if (n.has("alpha")) range(n, "alpha", 0, 100, at);
            if (n.has("value")) {
                if ("input".equals(type)) literal(n.opt("value"), at + ".value");
                else if ("slider".equals(type) || "progress".equals(type)) range(n, "value", 0, 100, at);
                else error(at + ".value", "仅 input、slider 和 progress 支持 value");
            }
            if (n.has("color")) color(n, "color", at);
            background(n, at, false);
            for (String key : new String[]{"bold", "hidden", "locked", "checked", "autoHeight", "fillWidth",
                    "allowOverlap", "password"}) flag(n, key, at);
            if (n.has("password") && !"input".equals(type)) error(at + ".password", "密码掩码仅支持 input");
            if (n.has("align") && !Arrays.asList("start", "center", "end").contains(n.opt("align"))) {
                error(at + ".align", "对齐方式仅支持 start、center、end");
            }
            if (n.has("action")) {
                String page = pageId;
                links.add(() -> {
                    id = nodeId;
                    pageId = page;
                    link(n.optJSONObject("action"), at + ".action");
                });
            }
            if (container) visit(n, at, depth + 1);
        }
    }

    private void link(JSONObject action, String at) {
        if (action == null) { error(at, "需要动作对象"); return; }
        Object type = action.opt("type");
        if ("close".equals(type)) fields(action, at, "type");
        else if ("page".equals(type)) {
            fields(action, at, "type", "target");
            if (!pageIds.contains(action.opt("target"))) error(at + ".target", "目标页面不存在，请先修改控件 " + id + " 的动作");
        } else if ("setText".equals(type)) {
            fields(action, at, "type", "target", "value");
            if (pageId == null || !pageId.equals(textPages.get(action.opt("target")))) {
                error(at + ".target", "目标必须是本页文本，请先修改控件 " + id + " 的动作");
            }
            literal(action.opt("value"), at + ".value");
        } else error(at + ".type", "只支持 close、page、setText");
    }

    private void fields(JSONObject obj, String path, String... allowed) {
        for (Iterator<String> it = obj.keys(); it.hasNext();) {
            String key = it.next();
            if (!Arrays.asList(allowed).contains(key)) error(path + "." + key, "不支持这个字段");
        }
    }

    private void error(String path, String reason) {
        // Bound diagnostics for invalid client input as well as document size and tree depth.
        try {
            if (errors.length() == 64) {
                errors.optJSONObject(63).put("truncated", true);
                return;
            }
            JSONObject detail = new JSONObject().put("path", path.length() <= 256 ? path : path.substring(0, 256))
                    .put("message", reason);
            if (pageId != null) detail.put("pageId", pageId);
            if (id != null) detail.put("id", id);
            errors.put(detail);
        } catch (JSONException e) {
            throw new IllegalArgumentException(path + " · " + reason, e);
        }
    }

    private String literal(Object value, String path) {
        try {
            return StudioDocument.literal(value, path);
        } catch (IllegalArgumentException e) {
            error(path, e.getMessage().substring(path.length() + 3));
            return null;
        }
    }

    private void range(JSONObject obj, String key, int min, int max, String path) {
        String at = path + "." + key;
        try {
            int n = StudioDocument.number(obj.opt(key), at);
            if (n < min || n > max) error(at, "取值范围 " + min + " 至 " + max);
        } catch (IllegalArgumentException e) {
            error(at, "需要有效范围内的整数");
        }
    }

    private static boolean isColor(Object value) {
        return value instanceof String && COLOR.matcher((String) value).matches();
    }

    private void background(JSONObject obj, String path, boolean required) {
        try { StudioBackground.validate(obj); }
        catch (IllegalArgumentException ex) { error(path + "." + StudioBackground.field(obj), ex.getMessage()); }
        if (StudioBackground.inline(obj)) return;
        if (obj.has("backgroundImage")) required = false;
        boolean css = LinearGradientSpec.matches(obj.optString("background"));
        if (css || obj.has("gradient")) {
            try {
                StudioGradient.resolve(StudioGradient.background(obj, ""), theme);
            } catch (IllegalArgumentException ex) {
                error(path + (obj.has("gradient") ? ".gradient" : ".background"), ex.getMessage());
            }
            if (css || !obj.has("background")) return;
        }
        if (required || obj.has("background")) color(obj, "background", path);
    }

    private void color(JSONObject obj, String key, String path) {
        Object value = obj.opt(key);
        if (isColor(value)) return;
        if (value instanceof String && ((String) value).startsWith("$")) {
            if (theme == null || !theme.has(((String) value).substring(1))) error(path + "." + key, "未定义主题颜色变量");
        } else error(path + "." + key, "background".equals(key)
                ? "需要 #RRGGBB、$变量名、linear-gradient(...) 或 image:资源名"
                : "需要 #RRGGBB 颜色或 $变量名");
    }

    private void flag(JSONObject n, String key, String at) {
        if (n.has(key) && !(n.opt(key) instanceof Boolean)) error(at + "." + key, "需要布尔值");
    }

    static void exact(JSONObject obj, String path, String... names) {
        check(obj != null, path, "需要对象");
        for (String name : names) check(obj.has(name), path + "." + name, "缺少字段");
        if (obj.length() != names.length) {
            for (Iterator<String> it = obj.keys(); it.hasNext();) {
                String key = it.next();
                check(Arrays.asList(names).contains(key), path + "." + key, "不支持这个字段");
            }
        }
    }

    static void check(boolean valid, String at, String message) {
        if (!valid) throw new IllegalArgumentException(at + " · " + message);
    }
}
