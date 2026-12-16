package com.jdkshen.aijspro.ui.editor;

import com.google.gson.JsonParser;
import com.jdkshen.aijspro.ui.editor.StudioLegacyLiteral.Edit;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Field;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Tag;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Flat preview of an immutable script. No script execution or inference of its listeners. */
public final class StudioLegacy {
    final StudioLegacyLiteral literal;
    final List<Tag> tags;
    private final JSONObject original;
    final Tag root;
    final List<Row> rows = new ArrayList<>();
    private int skipped, simplified;

    public static StudioLegacy parse(String source) {
        return find(source, -1);
    }

    public static List<StudioLegacy> parseAll(String source) {
        List<StudioLegacy> result = new ArrayList<>();
        StudioLegacyLiteral.scan(source, (literal,tags) -> {
            StudioLegacy item = from(literal,tags);
            if (item != null) result.add(item);
            return true;
        });
        return Collections.unmodifiableList(result);
    }

    private static StudioLegacy from(StudioLegacyLiteral literal,List<Tag> tags) {
        try { return new StudioLegacy(literal,tags); }
        catch (JSONException | IllegalArgumentException e) { return null; }
    }

    private static StudioLegacy find(String source, int offset) {
        StudioLegacy[] result = new StudioLegacy[1];
        StudioLegacyLiteral.scan(source, (literal,tags) -> {
            if (offset < 0 || literal.start == offset) result[0] = from(literal,tags);
            return result[0] == null && (offset < 0 || literal.start < offset);
        });
        return result[0];
    }

    // An edit only touches this literal. Its opening offset stays fixed even when several
    // layouts start on the same line, share IDs, or have identical contents.
    StudioLegacy reparse(String out) { return find(out,literal.start); }
    public int lineNumber() { return literal.line; }
    public String location() { return literal.call + " · 第 " + lineNumber() + " 行"; }
    boolean floating() { return literal.call.contains("floaty."); }
    public JSONObject document() { return StudioDocument.parse(original.toString()); }
    public JSONObject design() {
        JSONObject flow = document();
        return StudioLegacyTree.supports(this) ? canvas(flow) : flow;
    }

    public String summary() {
        if (StudioLegacyTree.supports(this)) return location() + " · " + StudioLegacyTree.SUMMARY
                + (floating() ? "悬浮窗设计预览会展开隐藏容器，保留源码中的初始可见性。" : "");
        return location() + " · " + rows.size() + " 项，简化 " + simplified + " 项，跳过 " + skipped
                + " 项。预览仅模拟。按原控件定位布局和样式，保留原事件与业务代码。运行时赋值可能覆盖修改。";
    }

    private StudioLegacy(StudioLegacyLiteral literal, List<Tag> tags) throws JSONException {
        this.literal = literal;
        this.tags = tags;
        root = tags.get(0);
        JSONObject layout = new JSONObject().put("type", "vertical");
        Integer padding = dimension(root.get("padding"), "dp", 0, 48);
        layout.put("padding", padding == null ? 0 : padding.intValue());
        layout.put("background", color(root.get("bg", "background", "backgroundColor")));
        JSONArray children = new JSONArray(), actions = new JSONArray();
        Set<String> ids = new HashSet<>();
        String target = null;
        for (Tag tag : tags) {
            Row row = new Row(tag);
            if (!row.styles && row.caption == null && !row.nativeControl()) {
                if (!row.container()) skipped++;
                continue;
            }
            String text = row.caption == null ? "" : row.caption.value;
            if (text == null || text.length() > StudioDocument.MAX_TEXT
                    || (row.button && text.matches("[\\s\\p{Z}\\uFEFF]*"))
                    || rows.size() == StudioDocument.MAX_CHILDREN) {
                skipped++;
                continue;
            }
            String id = idFor(tag, ids, rows.size() + 1);
            JSONObject item = new JSONObject().put("id", id).put("type", row.button ? "button" : "text")
                    .put("text", text);
            if (row.styles) {
                item.put("color", color(row.color()));
                item.put("size", dimension(row.size(), "sp", 12, 32));
            } else simplified++;
            if (!row.button && target == null) target = id;
            children.put(item);
            rows.add(row);
        }
        // Image-only and custom console windows still need one stable v1 handle so the
        // existing v2 tree mapper can expose their actual XML controls, without fake text.
        if (rows.isEmpty()) {
            for (Tag tag : tags) {
                Row row = new Row(tag);
                if (!row.kind.matches("img|image|imageview|jsimageview|consoleview")) continue;
                rows.add(row);
                children.put(new JSONObject().put("id",idFor(tag,ids,1)).put("type","text").put("text",""));
                break;
            }
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("无静态控件");
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).button) continue;
            String id = children.getJSONObject(i).getString("id");
            JSONObject action = new JSONObject().put("source", id).put("event", "click");
            if (target == null || "close".equalsIgnoreCase(id) || "quit".equalsIgnoreCase(id)) {
                action.put("type", "close");
            } else {
                action.put("type", "setText").put("target", target).put("value", "预览点击 · " + id);
            }
            actions.put(action);
        }
        layout.put("children", children);
        original = new JSONObject().put("version", 1).put("root", layout).put("actions", actions);
        StudioDocument.validate(original);
    }

    static String idFor(Tag tag, Set<String> ids, int index) {
        Field field = tag.get("id");
        if (field != null && field.value != null) {
            String id = field.value.replaceFirst("^@\\+?id/", "");
            if (id.matches("[A-Za-z][A-Za-z0-9_]{0,31}") && ids.add(id)) return id;
        }
        while (!ids.add("view" + index)) index++;
        return "view" + index;
    }

    static String color(Field field) {
        if (field == null || field.value == null) return null;
        String value = field.value;
        if (value.matches("#[fF]{2}[0-9a-fA-F]{6}")) return "#" + value.substring(3);
        if (value.matches("#[0-9a-fA-F]{6}")) return value;
        if ("white".equalsIgnoreCase(value)) return "#FFFFFF";
        if ("black".equalsIgnoreCase(value)) return "#000000";
        return null;
    }

    private static Integer dimension(Field field, String unit, int min, int max) {
        if (field == null || field.value == null) return null;
        String value = field.value;
        if (value.endsWith(unit)) value = value.substring(0, value.length() - 2);
        if (!value.matches("[0-9]{1,2}")) return null;
        int n = Integer.parseInt(value);
        return n >= min && n <= max ? n : null;
    }

    static final class Row {
        final Tag tag;
        final String kind;
        final Field caption;
        final boolean button, styles;

        Row(Tag tag) {
            this.tag = tag;
            kind = tag.name.substring(tag.name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            button = kind.equals("button") || kind.equals("materialbutton") || kind.equals("appcompatbutton")
                    || kind.equals("colored-button");
            boolean plain = button || kind.equals("text") || kind.equals("textview")
                    || kind.equals("appcompattextview");
            if (!plain && !kind.matches("toolbar|input|input-layout|edittext|appcompatedittext|checkbox|pref-checkbox|radio|radiobutton|switch|switchcompat")) {
                caption = null;
                styles = false;
                return;
            }
            Field field = tag.get("text");
            if (field == null && kind.equals("toolbar")) field = tag.get("title");
            if (field == null && (kind.contains("input") || kind.endsWith("edittext"))) field = tag.get("hint");
            if (field == null) field = tag.get("label");
            if (field != null && tag.body != null) field = new Field(-1, -1, -1, null);
            else if (field == null && plain) field = tag.body;
            caption = field;
            styles = plain && !kind.contains("-") && !tag.attrs.containsKey("label");
        }

        boolean container() {
            return kind.matches("vertical|horizontal|linear|column|row|frame|scroll|card|appbar|drawer|radiogroup|viewpager|.*layout");
        }

        boolean nativeControl() {
            return kind.matches("input|edittext|appcompatedittext|checkbox|switch|switchcompat|fab|floatingactionbutton|slider|seekbar|progressbar");
        }

        Field color() {
            return kind.matches("img|image|imageview|jsimageview") ? tag.get("tint","imageTint") : tag.get("color", "textColor");
        }
        Field size() { return tag.get("size", "textSize"); }

        // A new wrapper would change the parent, layout params and event target.
        // Only map XML attributes exposed by the corresponding native inflater.
        String radiusAttr() {
            switch (tag.name) {
                case "card": case "androidx.cardview.widget.CardView":
                    return "cardCornerRadius";
                case "materialButton": case "com.google.android.material.button.MaterialButton":
                    return "cornerRadius";
                case "img": case "com.stardust.autojs.core.ui.widget.JsImageView":
                    return "radius";
                default: return null;
            }
        }
    }

    /** Resolve numeric attributes and retain the source script separately from editable data. */
    public JSONObject canvas(JSONObject flow) {
        return StudioLegacyTree.supports(this) ? new StudioLegacyTree(this,flow).document : StudioRewrite.canvas(this,flow);
    }

    public String rewrite(JSONObject edited) {
        if (edited.optInt("version") == 2) return StudioRewrite.apply(this, edited);
        StudioDocument.validate(edited);
        JSONObject before = original.optJSONObject("root");
        JSONObject after = edited.optJSONObject("root");
        JSONArray children = after.optJSONArray("children");
        if (children.length() != rows.size() || !same(original.optJSONArray("actions"), edited.optJSONArray("actions")))
            throw blocked("控件数量或按钮动作已改变");
        List<Edit> edits = new ArrayList<>();
        patch(edits, before, after, "padding", root, root.get("padding"), "padding", "");
        patch(edits, before, after, "background", root, root.get("bg", "background", "backgroundColor"), "bg", "");
        for (int i = 0; i < rows.size(); i++) {
            JSONObject old = before.optJSONArray("children").optJSONObject(i);
            JSONObject changed = children.optJSONObject(i);
            if (!old.optString("id").equals(changed.optString("id"))
                    || !old.optString("type").equals(changed.optString("type")))
                throw blocked("控件顺序、ID 或类型已改变");
            Row row = rows.get(i);
            if (!row.styles && row.caption==null && !row.nativeControl()
                    && !old.optString("text").equals(changed.optString("text")))
                throw blocked(row.tag.name+" 不支持文字");
            patch(edits, old, changed, "text", row.tag, row.caption, "text", "");
            if (!row.styles && (changed.has("color") || changed.has("size")))
                throw blocked(row.tag.name + " 仅支持修改文字");
            patch(edits, old, changed, "color", row.tag, row.color(), "textColor", "");
            patch(edits, old, changed, "size", row.tag, row.size(), "textSize", "sp");
        }
        String result = applyEdits(edits);
        StudioLegacy check = reparse(result);
        if (check == null || !same(check.original, edited)) throw blocked("修改后无法完整还原设计");
        return result;
    }

    String applyEdits(List<Edit> edits) {
        if (edits.isEmpty()) return literal.source;
        Collections.sort(edits, (a, b) -> Integer.compare(b.begin, a.begin));
        StringBuilder copy = new StringBuilder(literal.source);
        int boundary = copy.length();
        for (Edit edit : edits) {
            if (edit.end > boundary) throw blocked("属性范围重叠");
            copy.replace(edit.begin, edit.end, edit.value);
            boundary = edit.begin;
        }
        return copy.toString();
    }

    static boolean same(Object a, Object b) {
        JsonParser parser = new JsonParser();
        return parser.parse(a.toString()).equals(parser.parse(b.toString()));
    }

    void patch(List<Edit> edits, JSONObject before, JSONObject after, String key,
                       Tag tag, Field field, String attr, String suffix) {
        Object old = before.opt(key), next = after.opt(key);
        if (old == null ? next == null : old.equals(next)) return;
        if (field != null && (field.value == null || old == null
                || ("padding".equals(key) && dimension(field, "dp", 0, 48) == null)))
            throw blocked(attr + " 含绑定、资源或非标准样式");
        if (next == null) {
            if (field == null || field.key < 0) throw blocked(attr + " 不能直接移除");
            edits.add(literal.edit(field.key, field.end + 1, ""));
            return;
        }
        String value = next + suffix;
        if ("text".equals(key) || "value".equals(key)) {
            if (StudioLegacyXml.dynamic(value) || value.matches("(?s).*[\\p{Cc}\\u2028\\u2029].*"))
                throw blocked("文字含表达式、资源引用或换行");
            value = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("\"", "&quot;").replace("'", "&apos;")
                    .replace("\\", "&#92;").replace(String.valueOf((char) 96), "&#96;");
        }
        if (field == null) edits.add(literal.edit(tag.insert, tag.insert, " " + attr + "=\"" + value + "\""));
        else edits.add(literal.edit(field.begin, field.end, value));
    }

    static IllegalArgumentException blocked(String reason) {
        return new IllegalArgumentException(reason + "，请改用独立设计");
    }
}
