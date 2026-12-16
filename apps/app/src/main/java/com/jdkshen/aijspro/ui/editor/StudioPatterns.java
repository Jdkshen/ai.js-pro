package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lower v2 list rows and symbol instances to ordinary nodes before layout, binding or export.
 * Never evaluates bindings. Only literal labels, initial input strings and setText values
 * accept substitutions. The resulting tree is subject to the normal v2 validator.
 */
final class StudioPatterns {
    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    // Both braces must be escaped for Android's ICU regular expression parser.
    private static final Pattern TOKEN = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]{0,31})\\s*\\}\\}");

    static Matcher bindings(String value) { return TOKEN.matcher(value); }
    private final JSONObject symbols;
    private final Map<String,String> owners;
    private final Map<String, VerticalItem> vertical = new HashMap<>();
    private final Set<String> ids = new HashSet<>();
    private final List<Link> links = new ArrayList<>();
    private int count;
    private int bytes;

    /** Only absolute vertical runs need a second positioning pass. No ID suffix guessing. */
    static final class VerticalItem {
        final String group;
        final int index, length, gap;
        final boolean auto;

        VerticalItem(String group, int index, int length, int gap, boolean auto) {
            this.group = group;
            this.index = index;
            this.length = length;
            this.gap = gap;
            this.auto = auto;
        }
    }

    // Keep layout provenance across preview-data and layout copies without
    // adding schema fields, consuming the document budget or touching drafts.
    private static final class Expanded extends JSONObject {
        final Map<String, VerticalItem> vertical;

        Expanded(JSONObject doc, Map<String, VerticalItem> items) throws JSONException {
            super(doc.toString());
            vertical = items;
        }
    }

    static Map<String, VerticalItem> verticalItems(JSONObject doc) {
        return doc instanceof Expanded ? ((Expanded) doc).vertical : Collections.emptyMap();
    }

    static JSONObject detached(JSONObject doc) throws JSONException {
        return doc instanceof Expanded ? new Expanded(doc, verticalItems(doc)) : new JSONObject(doc.toString());
    }

    // Editable canvas guesses and explicitly fixed detaches need resolved Y.
    // A normal detach preserves the flow instead of baking in design-width offsets.
    static void positionEditableRows(JSONObject expanded, JSONObject resolved) {
        for (Map.Entry<String, VerticalItem> entry : verticalItems(expanded).entrySet()) {
            VerticalItem row = entry.getValue();
            if (!row.auto || row.index == 0) continue;
            String id = entry.getKey();
            if (resolved == null) resolved = StudioLayout.resolve(expanded, 0);
            try {
                StudioV2.find(expanded, id).put("y", StudioV2.find(resolved, id).getInt("y"));
            } catch (JSONException e) {
                throw new IllegalArgumentException("列表坐标解析失败：" + id, e);
            }
        }
    }

    private StudioPatterns(JSONObject symbols, Map<String,String> owners) {
        this.symbols = symbols;
        this.owners = owners;
    }

    static boolean uses(JSONObject doc) {
        return doc != null && (doc.has("symbols") || uses(doc.optJSONArray("pages"), 0));
    }

    private static boolean uses(JSONArray nodes, int depth) {
        if (nodes == null || depth > StudioV2.MAX_DEPTH) return false;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n != null && (n.has("repeat") || n.has("symbol") || uses(n.optJSONArray("children"), depth + 1)))
                return true;
        }
        return false;
    }

    static JSONObject expand(JSONObject doc) {
        return expand(doc, null);
    }

    /** Map each concrete ID back to its outermost editable placement in the source. */
    static JSONObject expand(JSONObject doc, Map<String,String> owners) {
        if (!uses(doc)) return doc;
        try {
            checkSize(doc, "$");
            JSONObject definitions = doc.has("symbols") ? doc.optJSONObject("symbols") : new JSONObject();
            if (definitions == null || definitions.length() > StudioV2.MAX_NODES)
                throw error("symbols", "需要组件定义对象，最多 128 项");
            Map<String,String> placements = owners == null ? null : new HashMap<>();
            JSONObject expanded = new StudioPatterns(definitions, placements).build(doc);
            if (owners != null) owners.putAll(placements);
            return expanded;
        } catch (JSONException e) {
            throw error("$", "无法展开列表与组件，检查字段类型");
        }
    }

    private JSONObject build(JSONObject doc) throws JSONException {
        Set<String> finished = new HashSet<>();
        for (Iterator<String> it = symbols.keys(); it.hasNext();) {
            String key = it.next();
            id(key, "symbols." + key);
            checkDefinition(key, new HashSet<>(), finished);
        }
        JSONObject out = copy(doc, "symbols", "pages");
        JSONArray pages = doc.optJSONArray("pages");
        if (pages == null || pages.length() == 0 || pages.length() > StudioV2.MAX_PAGES)
            throw error("pages", "需要 1 至 8 个页面");
        JSONArray list = new JSONArray();
        out.put("pages", list);
        for (int i = 0; i < pages.length(); i++) {
            String path = "pages[" + i + "]";
            JSONObject page = pages.optJSONObject(i);
            if (page == null) throw error(path, "需要页面对象");
            JSONObject target = copy(page, "children");
            claim(id(page.opt("id"), path + ".id"), path);
            children(page, target, path, 1, null);
            list.put(target);
        }
        for (Link link : links) link.bind();
        checkSize(out, "$");
        // Even untouched theme, gradient and action objects must not alias the saved source.
        return vertical.isEmpty() ? new JSONObject(out.toString())
                : new Expanded(out, Collections.unmodifiableMap(vertical));
    }

    // Catch cycles and misspellings even in definitions that have not been placed yet.
    private void checkDefinition(String key, Set<String> active, Set<String> finished) {
        if (finished.contains(key)) return;
        String path = "symbols." + key;
        if (!active.add(key)) throw error(path, "组件循环引用 " + key);
        if (active.size() > StudioV2.MAX_DEPTH) throw error(path, "组件引用最多 6 层");
        JSONObject root = symbols.optJSONObject(key);
        if (root == null || root.has("repeat") || root.has("symbol") || root.has("props"))
            throw error(path, "组件根需要普通控件对象，重复和引用请写在实例或子节点上");
        if (root.has("id")) id(root.opt("id"), path + ".id");
        checkReferences(root, path, active, finished, new HashSet<>(), 1);
        active.remove(key);
        finished.add(key);
    }

    private void checkReferences(JSONObject node, String path, Set<String> active, Set<String> finished,
                                 Set<String> localIds, int depth) {
        if (depth > StudioV2.MAX_DEPTH) throw error(path, "控件最多嵌套 6 层");
        if (depth > 1 || node.has("id")) {
            String key = id(node.opt("id"), path + ".id");
            if (!localIds.add(key)) throw error(path + ".id", "组件内重复 ID " + key);
        }
        boolean instance = node.has("symbol");
        String type = node.optString("type");
        if (instance) {
            String name = symbolName(node, path);
            checkDefinition(name, active, finished);
            type = symbols.optJSONObject(name).optString("type");
            if (node.has("type") && !type.equals(node.opt("type")) || node.has("children"))
                throw error(path, "组件实例不能替换控件类型或子树");
        }
        if (!StudioV2Validator.acceptsType(type)) throw error(path + ".type", "不支持此控件类型");
        for (Iterator<String> it = node.keys(); it.hasNext();) {
            String key = it.next();
            if (depth > 1 && ("repeat".equals(key) || instance && ("props".equals(key) || "symbol".equals(key))))
                continue;
            if (!StudioV2Validator.acceptsKey(type, key)) throw error(path + "." + key, "不支持这个字段");
        }
        for (String key : new String[]{"width","height"})
            if (!instance || node.has(key)) number(node, key, 8, 2400, path);
        for (String key : new String[]{"x","y"})
            if (depth > 1 && !instance || node.has(key)) number(node, key, 0, 2400, path);
        if (!instance && ("card".equals(type) || "group".equals(type)) && !node.has("children"))
            throw error(path + ".children", "需要控件数组");
        if (node.has("repeat"))
            new Repeat(node.optJSONObject("repeat"), path + ".repeat", null, 0);
        if (node.has("props")) new Scope(null,"","").add(node.optJSONObject("props"), path + ".props");
        if (node.has("backgroundImage") || StudioBackground.inline(node)) {
            try { StudioBackground.validate(node); }
            catch (IllegalArgumentException e) { throw error(path + "." + StudioBackground.field(node), e.getMessage()); }
        }
        if ("image".equals(type) && node.has("text")) {
            String image = TOKEN.matcher(literal(node.opt("text"), path + ".text")).replaceAll("item");
            if (!image.isEmpty() && !image.matches("[a-zA-Z_][a-zA-Z_0-9]*")
                    && !(image.startsWith("/") && !image.startsWith("//") && !image.contains("/../")
                    && !image.matches("(?s).*\\p{Cntrl}.*")))
                throw error(path + ".text", "图片只接受本地资源名或绝对路径");
        }
        if (node.has("action")) {
            JSONObject a = node.optJSONObject("action");
            String op = a == null ? "" : a.optString("type");
            boolean text = "setText".equals(op);
            int fields = text ? 3 : "page".equals(op) ? 2 : "close".equals(op) ? 1 : 0;
            if (fields == 0 || a.length() != fields) throw error(path + ".action", "需要 setText、page 或 close 动作");
            if (fields > 1) id(a.opt("target"), path + ".action.target");
            if (text) literal(a.opt("value"), path + ".action.value");
        }
        if (!node.has("children")) return;
        JSONArray rows = node.optJSONArray("children");
        if (rows == null || rows.length() > StudioV2.MAX_NODES)
            throw error(path + ".children", "需要控件数组，最多 128 项");
        for (int i = 0; i < rows.length(); i++) {
            String child = path + ".children[" + i + "]";
            JSONObject item = rows.optJSONObject(i);
            if (item == null) throw error(child, "需要控件对象");
            checkReferences(item, child, active, finished, localIds, depth + 1);
        }
    }

    private String symbolName(JSONObject node, String path) {
        String key = id(node.opt("symbol"), path + ".symbol");
        if (!symbols.has(key)) throw error(path + ".symbol", "找不到组件 " + key);
        return key;
    }

    private void children(JSONObject from, JSONObject into, String path, int depth, Scope scope) throws JSONException {
        if (!from.has("children")) return;
        JSONArray source = from.optJSONArray("children");
        if (source == null) throw error(path + ".children", "需要控件数组");
        if (source.length() > 0 && depth > StudioV2.MAX_DEPTH)
            throw error(path + ".children", "展开后控件最多嵌套 6 层");
        JSONArray result = new JSONArray();
        into.put("children", result);
        for (int i = 0; i < source.length(); i++) {
            String at = path + ".children[" + i + "]";
            JSONObject raw = source.optJSONObject(i);
            if (raw == null) throw error(at, "需要控件对象");
            String local = id(raw.opt("id"), at + ".id");
            String prefix = (scope == null ? "" : scope.prefix) + local;
            JSONObject template = raw;
            if (raw.has("symbol")) {
                template = symbols.getJSONObject(symbolName(raw, at));
                if (raw.has("children") || raw.has("type") && !template.getString("type").equals(raw.opt("type")))
                    throw error(at, "组件实例不能替换控件类型或子树，请编辑组件定义");
            } else if (raw.has("props")) throw error(at + ".props", "props 仅用于组件实例");
            Repeat repeat = raw.has("repeat") ? new Repeat(raw.optJSONObject("repeat"), at + ".repeat", into, source.length()) : null;
            // A repeated placement remains addressable by its source ID for edits.
            // Do not allow an unrelated control to claim that otherwise invisible ID.
            if (repeat != null && scope == null) claim(local, at);
            int length = repeat == null ? 1 : repeat.length;
            for (int row = 0; row < length; row++) {
                if (++count > StudioV2.MAX_NODES) throw error(at, "展开后整稿最多 128 个控件");
                String name = repeat == null ? prefix : prefix + "_" + row;
                claim(name, at);
                JSONObject n = copy(template, "children", "repeat");
                if (template != raw) {
                    for (Iterator<String> keys = raw.keys(); keys.hasNext();) {
                        String key = keys.next();
                        if (!key.equals("symbol") && !key.equals("props") && !key.equals("repeat"))
                            n.put(key, raw.get(key));
                    }
                    if (!n.has("x")) n.put("x", 0);
                    if (!n.has("y")) n.put("y", 0);
                }
                n.put("id", name);
                Scope current = scope;
                if (template != raw || repeat != null) {
                    current = new Scope(scope, name, local);
                    if (raw.has("props")) current.add(raw.optJSONObject("props"), at + ".props");
                    if (repeat != null) {
                        if (repeat.absolute && !repeat.horizontal && length > 1)
                            vertical.put(name, new VerticalItem(prefix, row, length, repeat.gap, n.optBoolean("autoHeight")));
                        repeat.apply(n, row, current, at);
                    }
                    // Instance IDs live one scope above. A child with the same name
                    // belongs to this scope and must not point back to the instance.
                    if (!template.has("children")) current.names.put(local, name);
                    if (raw != template && template.has("id")) current.names.put(template.getString("id"), name);
                }
                if (scope != null && repeat == null) scope.names.put(local, name);
                if (current != null) {
                    bind(n, current, at);
                    if (owners != null) owners.put(name, current.owner);
                }
                // Limit total serialized node data during expansion, not after materializing
                // 128 copies of a large malformed template.
                bytes += checkSize(n, at);
                if (bytes > StudioV2.MAX_BYTES) throw error(at, "展开后整稿不能超过 128 KiB");
                children(template, n, at, depth + 1, current);
                result.put(n);
            }
        }
    }

    private static final class Repeat {
        final JSONArray rows;
        final int length, gap;
        final boolean horizontal, absolute;

        Repeat(JSONObject spec, String at, JSONObject parent, int siblings) {
            if (spec == null) throw error(at, "repeat 需要对象");
            for (Iterator<String> it = spec.keys(); it.hasNext();) {
                String key = it.next();
                if (!Arrays.asList("count", "data", "gap", "direction").contains(key))
                    throw error(at + "." + key, "不支持这个重复字段");
            }
            rows = spec.optJSONArray("data");
            if (spec.has("data") && rows == null) throw error(at + ".data", "需要数组");
            if (rows == null && !spec.has("count")) throw error(at, "需要 count 或 data");
            length = spec.has("count") ? number(spec, "count", 1, StudioV2.MAX_NODES, at) : rows.length();
            if (rows != null && (length != rows.length() || length < 1 || length > StudioV2.MAX_NODES))
                throw error(at + ".data", "需要 1 至 128 行，行数须与 count 一致");
            gap = spec.has("gap") ? number(spec, "gap", 0, 96, at) : 0;
            String layout = parent == null ? "absolute" : parent.optString("layout", "absolute");
            absolute = "absolute".equals(layout);
            Object direction = spec.has("direction") ? spec.opt("direction") : absolute ? "column" : layout;
            if (!"column".equals(direction) && !"row".equals(direction))
                throw error(at + ".direction", "仅支持 row 或 column");
            horizontal = "row".equals(direction);
            if (!absolute && !layout.equals(direction))
                throw error(at + ".direction", "流式容器请沿父容器方向重复");
            if (!absolute && spec.has("gap") && gap != parent.optInt("gap")) {
                if (siblings != 1 || parent.has("gap")) throw error(at + ".gap", "流式容器请在父容器设置统一 gap");
                try { parent.put("gap", gap); }
                catch (JSONException e) { throw new IllegalStateException(e); }
            }
        }

        void apply(JSONObject node, int row, Scope scope, String path) throws JSONException {
            if (rows != null) {
                Object item = rows.get(row);
                String at = path + ".repeat.data[" + row + "]";
                if (item instanceof String) scope.values.put("item", literal(item, at));
                else scope.add(rows.optJSONObject(row), at);
            }
            scope.values.put("index", String.valueOf(row));
            // The design height is only a placeholder until the item has its
            // bound text and final width. Do not even range-check a fake Y.
            if (!absolute || row == 0 || !horizontal && node.optBoolean("autoHeight")) return;
            String axis = horizontal ? "x" : "y";
            int start = number(node, axis, 0, 2400, path);
            int size = number(node, horizontal ? "width" : "height", 8, 2400, path);
            int offset = start + row * (size + gap);
            if (offset > 2400) throw error(path + ".repeat", "第 " + (row + 1) + " 项的 " + axis + " 超过 2400dp");
            node.put(axis, offset);
        }
    }

    private void bind(JSONObject n, Scope scope, String at) throws JSONException {
        if (n.opt("text") instanceof String) n.put("text", scope.text(n.getString("text"), at + ".text"));
        if ("input".equals(n.opt("type")) && n.opt("value") instanceof String)
            n.put("value", scope.text(n.getString("value"), at + ".value"));
        JSONObject a = n.optJSONObject("action");
        if (a != null && "setText".equals(a.opt("type"))) {
            JSONObject action = copy(a);
            n.put("action", action);
            if (a.opt("value") instanceof String)
                action.put("value", scope.text(a.getString("value"), at + ".action.value"));
            if (a.opt("target") instanceof String) links.add(new Link(scope, action));
        }
    }

    private static final class Scope {
        final Scope parent;
        final String prefix, owner;
        final Map<String,String> values = new HashMap<>(), names = new HashMap<>();

        Scope(Scope parent, String id, String local) {
            this.parent = parent;
            prefix = id + "_";
            owner = parent == null ? local : parent.owner;
        }

        void add(JSONObject data, String path) {
            if (data == null) throw error(path, "需要键值对象或字符串行");
            for (Iterator<String> it = data.keys(); it.hasNext();) {
                String key = it.next();
                Object value = data.opt(key);
                if (value instanceof Boolean || value instanceof Number) value = value.toString();
                values.put(id(key, path + "." + key), literal(value, path + "." + key));
            }
        }

        String text(String value, String path) {
            Matcher matcher = TOKEN.matcher(value);
            int start = 0;
            StringBuilder b = new StringBuilder();
            while (matcher.find()) {
                String key = matcher.group(1), replacement = null;
                for (Scope scope = this; scope != null && replacement == null; scope = scope.parent)
                    replacement = scope.values.get(key);
                if (replacement == null) throw error(path, "缺少模板参数 " + key);
                b.append(value, start, matcher.start()).append(replacement);
                if (b.length() > StudioDocument.MAX_TEXT) throw error(path, "替换后文本不能超过 512 个字符");
                start = matcher.end();
            }
            return literal(b.append(value, start, value.length()).toString(), path);
        }
    }

    private static final class Link {
        final Scope scope;
        final JSONObject action;
        Link(Scope scope, JSONObject action) { this.scope = scope; this.action = action; }

        void bind() throws JSONException {
            String target = action.getString("target");
            for (Scope s = scope; s != null; s = s.parent) {
                if (s.names.containsKey(target)) {
                    action.put("target", s.names.get(target));
                    return;
                }
            }
            // A target outside the template keeps its original page-level ID.
        }
    }

    private void claim(String name, String path) {
        id(name, path + ".id");
        if (!ids.add(name)) throw error(path + ".id", "展开后重复 ID " + name);
    }

    private static String id(Object key, String path) {
        if (!(key instanceof String) || !ID.matcher((String) key).matches())
            throw error(path, "ID 必须以字母开头，展开后最多 32 位字母、数字或下划线");
        return (String) key;
    }

    private static int checkSize(JSONObject value, String path) {
        String json = value.toString();
        if (json == null || json.length() > StudioV2.MAX_BYTES) throw error(path, "源稿不能超过 128 KiB");
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > StudioV2.MAX_BYTES) throw error(path, "源稿不能超过 128 KiB");
        return bytes;
    }

    private static int number(JSONObject obj, String key, int min, int max, String path) {
        String at = path + "." + key;
        try {
            int value = StudioDocument.number(obj.opt(key), at);
            if (value >= min && value <= max) return value;
        } catch (IllegalArgumentException ignored) { }
        throw error(at, "需要 " + min + " 至 " + max + " 的整数");
    }

    private static String literal(Object value, String path) {
        try { return StudioDocument.literal(value, path); }
        catch (IllegalArgumentException e) { throw error(path, "需要最多 512 个字符的文本、整数或布尔值"); }
    }

    private static JSONObject copy(JSONObject from, String... omit) throws JSONException {
        JSONObject copy = new JSONObject();
        for (Iterator<String> it = from.keys(); it.hasNext();) {
            String key = it.next();
            if (!Arrays.asList(omit).contains(key)) copy.put(key, from.get(key));
        }
        return copy;
    }

    private static StudioV2.ValidationException error(String path, String reason) {
        try {
            JSONObject detail = new JSONObject().put("path", path.length() > 256 ? path.substring(0, 256) : path)
                    .put("message", reason);
            return new StudioV2.ValidationException(new JSONArray().put(detail));
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }
}
