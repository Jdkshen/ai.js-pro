package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import static com.jdkshen.aijspro.ui.editor.StudioV2Validator.check;
import static com.jdkshen.aijspro.ui.editor.StudioV2Validator.exact;

/** Work only on a scratch revision. Validation after the operation enforces global invariants. */
final class StudioV2Edit {
    private StudioV2Edit() {}

    private static final class Location {
        final JSONObject parent;
        final JSONArray siblings;
        final int index;
        final JSONObject item;

        Location(JSONObject parent, JSONArray siblings, int index) {
            this.parent = parent;
            this.siblings = siblings;
            this.index = index;
            this.item = siblings.optJSONObject(index);
        }
    }

    static void apply(JSONObject doc, JSONObject operation) throws JSONException {
        check(operation != null && operation.opt("op") instanceof String, "operation.op", "需要操作名称");
        String op = operation.getString("op");
        JSONArray pages = doc.getJSONArray("pages");
        if ("setSymbol".equals(op) || "deleteSymbol".equals(op)) {
            boolean delete = "deleteSymbol".equals(op);
            if (delete) exact(operation, "operation", "op", "id");
            else exact(operation, "operation", "op", "id", "node");
            String key = operation.getString("id");
            check(operation.opt("id") instanceof String && key.matches("[A-Za-z][A-Za-z0-9_]{0,31}"),
                    "id", "组件名使用字母开头的 1..32 位标识符");
            JSONObject symbols = doc.optJSONObject("symbols");
            if (symbols == null) doc.put("symbols", symbols = new JSONObject());
            if (delete) {
                check(symbols.has(key), "id", "找不到该组件定义");
                symbols.remove(key);
                if (symbols.length()==0) doc.remove("symbols");
            } else {
                check(operation.optJSONObject("node") != null,"node","需要组件定义对象");
                symbols.put(key, operation.getJSONObject("node"));
            }
            return;
        }
        if (op.equals("setTheme")) {
            exact(operation, "operation", "op", "props");
            JSONObject props = operation.optJSONObject("props");
            check(props != null && props.length() > 0, "props", "需要待修改的颜色变量");
            JSONObject theme = doc.optJSONObject("theme");
            if (theme == null) doc.put("theme", theme = new JSONObject());
            for (Iterator<String> it = props.keys(); it.hasNext();) {
                String name = it.next();
                if (props.isNull(name)) {
                    check(theme.has(name), "props." + name, "未定义主题颜色变量");
                    theme.remove(name);
                } else theme.put(name, props.get(name));
            }
            return;
        }
        if (op.equals("addPage")) {
            exact(operation, "operation", "op", "page");
            pages.put(operation.get("page"));
            return;
        }
        if (op.equals("add")) {
            exact(operation, "operation", "op", "parent", "node");
            destination(pages, operation).put(operation.get("node"));
            return;
        }

        Location found = lookup(pages, operation, "id");
        if (op.equals("update")) {
            exact(operation, "operation", "op", "id", "props");
            update(found.item, operation.optJSONObject("props"));
            return;
        }
        check(!found.item.optBoolean("locked"), "id", "请先解锁该控件");
        switch (op) {
            case "makeSymbol": {
                exact(operation,"operation","op","id","symbol");
                String name=operation.getString("symbol");
                check(operation.opt("symbol") instanceof String && name.matches("[A-Za-z][A-Za-z0-9_]{0,31}"),
                        "symbol", "请填写字母开头的组件名，最多 32 位");
                check(found.parent!=null && !found.item.has("symbol") && !hasLockedChild(found.item),
                        "id", "请选择未锁定的普通控件");
                JSONObject definitions=doc.optJSONObject("symbols");
                if (definitions==null) doc.put("symbols", definitions=new JSONObject());
                check(!definitions.has(name), "symbol", "此组件名已存在");
                JSONObject instance=new JSONObject().put("symbol", name);
                for (String key:new String[]{"id","x","y","repeat"}) {
                    if (found.item.has(key)) instance.put(key,found.item.remove(key));
                }
                definitions.put(name,found.item);
                found.siblings.put(found.index,instance);
                return;
            }
            case "detach": {
                if (operation.has("fixed")) {
                    exact(operation,"operation","op","id","fixed");
                    check(operation.opt("fixed") instanceof Boolean, "operation.fixed", "需要布尔值");
                } else exact(operation,"operation","op","id");
                check(found.parent!=null && (found.item.has("symbol") || found.item.has("repeat")),
                        "id", "请选择列表或复用实例的原始 ID");
                Map<String,String> owners=new HashMap<>();
                JSONObject expanded=StudioPatterns.expand(doc,owners);
                boolean fixed = operation.optBoolean("fixed");
                if (fixed) StudioPatterns.positionEditableRows(expanded, null);
                JSONObject container=StudioV2.find(expanded,found.parent.getString("id"));
                check(container!=null,"id","请先拆分外层模板");
                if (!found.parent.has("gap") && container.has("gap")) found.parent.put("gap",container.getInt("gap"));
                String sourceId = found.item.getString("id");
                JSONArray children = container.getJSONArray("children");
                JSONArray rows = new JSONArray();
                for (int j = 0; j < children.length(); j++) {
                    JSONObject child = children.getJSONObject(j);
                    if (sourceId.equals(owners.get(child.getString("id")))) rows.put(child);
                }
                check(rows.length() > 0, "id", "请先拆分外层模板");
                if (!fixed) {
                    Set<String> taken = new HashSet<>(owners.keySet());
                    rows = detachStacks(rows, StudioPatterns.verticalItems(expanded), doc, sourceId, taken);
                }
                JSONArray result = new JSONArray();
                for (int i = 0; i < found.siblings.length(); i++) {
                    if (i != found.index) result.put(found.siblings.get(i));
                    else for (int j = 0; j < rows.length(); j++) result.put(rows.get(j));
                }
                found.parent.put("children", result);
                return;
            }
            case "move":
                exact(operation, "operation", "op", "id", "parent", "index");
                check(found.siblings != pages, "id", "页面不能移动到控件内");
                found.siblings.remove(found.index);
                // Looking up after removal makes self-parenting and descendant cycles impossible.
                JSONArray destination = destination(pages, operation);
                int to = StudioDocument.number(operation.opt("index"), "index");
                check(to >= 0 && to <= destination.length(), "index", "超出目标容器的可用位置");
                for (int i = destination.length(); i > to; i--) destination.put(i, destination.get(i - 1));
                destination.put(to, found.item);
                break;
            case "movePage":
                exact(operation, "operation", "op", "id", "index");
                check(found.siblings == pages, "id", "movePage 需要页面 ID");
                int index = StudioDocument.number(operation.opt("index"), "index");
                check(index >= 0 && index < pages.length(), "index", "超出可用的页面位置");
                pages.remove(found.index);
                for (int i = pages.length(); i > index; i--) pages.put(i, pages.get(i - 1));
                pages.put(index, found.item);
                break;
            case "deletePage":
            case "delete":
                check(op.equals("delete") || found.siblings == pages, "id", "deletePage 需要页面 ID");
                check(found.siblings != pages || pages.length() > 1, "id", "请至少保留一个页面");
                exact(operation, "operation", "op", "id");
                check(!hasLockedChild(found.item), "id", "请先解锁内部控件");
                found.siblings.remove(found.index);
                break;
            case "duplicate":
                exact(operation, "operation", "op", "id");
                JSONObject copy = new JSONObject(found.item.toString());
                if (found.parent != null && "absolute".equals(found.parent.optString("layout", "absolute"))) {
                    placeCopy(StudioLayout.resolve(doc, 0), found, copy);
                }
                Map<String, String> refs = new HashMap<>();
                rename(doc, copy, refs, new HashSet<>());
                redirect(copy, refs);
                if (found.siblings == pages && copy.getString("name").length() <= 508) {
                    copy.put("name", copy.getString("name") + " 副本");
                }
                found.siblings.put(copy);
                break;
            default:
                throw new IllegalArgumentException("operation.op · 不支持此操作");
        }
    }

    /** Replace only automatic vertical runs with ordinary editable flow containers.
     * Do this recursively since detaching a symbol also materializes its inner lists.
     * The normal post-edit validation rejects a depth/size overflow atomically. */
    private static JSONArray detachStacks(JSONArray rows, Map<String, StudioPatterns.VerticalItem> runs,
                                          JSONObject doc, String sourceId, Set<String> taken) throws JSONException {
        if (runs.isEmpty()) return rows;
        JSONArray result = new JSONArray();
        JSONArray stack = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row.has("children")) {
                row.put("children", detachStacks(row.getJSONArray("children"), runs, doc, sourceId, taken));
            }
            StudioPatterns.VerticalItem item = runs.get(row.getString("id"));
            if (item == null || !item.auto) {
                result.put(row);
                continue;
            }
            if (item.index == 0) {
                // The outer repeat reserves its source ID. Nested repeat prefixes
                // can already name an unrelated, expanded control on another page.
                String id = item.group;
                for (int suffix = 1; !sourceId.equals(id) &&
                        (taken.contains(id) || StudioV2.find(doc, id) != null); suffix++) {
                    String tail = "_stack" + suffix;
                    id = item.group.substring(0, Math.min(item.group.length(), 32 - tail.length())) + tail;
                }
                taken.add(id);
                stack = new JSONArray();
                JSONObject group = new JSONObject().put("id", id).put("type", "group")
                        .put("layout", "column").put("autoHeight", true).put("gap", item.gap)
                        .put("children", stack);
                for (String key : new String[]{"x", "y", "width", "height", "fillWidth", "allowOverlap"})
                    if (row.has(key)) group.put(key, row.get(key));
                result.put(group);
            }
            check(stack != null && stack.length() == item.index, "id", "列表行顺序不完整");
            stack.put(row.put("x", 0).put("y", 0).put("fillWidth", true));
            if (item.index == item.length - 1) stack = null;
        }
        return result;
    }

    private static Location lookup(JSONArray pages, JSONObject op, String key) {
        check(op.opt(key) instanceof String, key, "需要 ID");
        String id = op.optString(key);
        Location found = find(null, pages, id, false);
        check(found != null, key, "找不到目标，或目标位于待移动的控件中");
        return found;
    }

    private static Location find(JSONObject parent, JSONArray list, String id, boolean locked) {
        if (list == null) return null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (id.equals(item.optString("id"))) {
                check(!locked, "id", "请先解锁父容器");
                return new Location(parent, list, i);
            }
            // Children inside a row have template-local IDs. They are not editable by global ID.
            if (item.has("repeat")) continue;
            Location found = find(item, item.optJSONArray("children"), id, locked || item.optBoolean("locked"));
            if (found != null) return found;
        }
        return null;
    }

    /** Prefer a free slot next to an existing control. On a crowded canvas, offset within bounds. */
    private static void placeCopy(JSONObject resolved, Location found, JSONObject copy) throws JSONException {
        JSONObject parent = StudioV2.find(resolved, found.parent.getString("id"));
        check(parent!=null,"parent","请先拆分外层模板再复制内部控件");
        JSONArray rows = parent.getJSONArray("children");
        String renderedId=found.item.getString("id")+(found.item.has("repeat")?"_0":"");
        JSONObject original=StudioV2.find(resolved,renderedId);
        check(original!=null,"id","请先拆分外层模板再单独复制子项");
        StudioLayout.Insets pad = new StudioLayout.Insets(parent);
        int x = original.getInt("x"), y = original.getInt("y");
        int w = original.getInt("width"), h = original.getInt("height");
        int maxX = Math.max(0, Math.min(2400, parent.getInt("width") - pad.horizontal() - w));
        int maxY = Math.max(0, Math.min(2400, parent.getInt("height") - pad.vertical() - h));
        int dx = x < maxX ? Math.min(maxX, x + 16) : Math.max(0, Math.min(maxX, x - 16));
        int dy = y < maxY ? Math.min(maxY, y + 16) : Math.max(0, Math.min(maxY, y - 16));
        long nearest = Long.MAX_VALUE;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject edge = rows.getJSONObject(i);
            int ex = edge.getInt("x"), ey = edge.getInt("y");
            int[][] slots = {{x, ey + edge.getInt("height") + 8}, {ex + edge.getInt("width") + 8, y},
                    {x, ey - h - 8}, {ex - w - 8, y}};
            for (int[] slot : slots) {
                int u = slot[0], v = slot[1];
                if (u < 0 || v < 0 || u > maxX || v > maxY || (u == x && v == y)) continue;
                long distance = (long) (u - x) * (u - x) + (long) (v - y) * (v - y);
                if (distance < nearest && free(rows, u, v, w, h)) {
                    dx = u;
                    dy = v;
                    nearest = distance;
                }
            }
        }
        copy.put("x", dx).put("y", dy);
    }

    private static boolean free(JSONArray rows, int x, int y, int w, int h) throws JSONException {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject n = rows.getJSONObject(i);
            if (n.optBoolean("hidden")) continue;
            int u = n.getInt("x"), v = n.getInt("y");
            if (u < x + w && x < u + n.getInt("width") && v < y + h && y < v + n.getInt("height")) return false;
        }
        return true;
    }

    private static JSONArray destination(JSONArray pages, JSONObject op) {
        JSONObject parent = lookup(pages, op, "parent").item;
        check(!parent.optBoolean("locked"), "parent", "请先解锁父容器");
        check(parent.has("children"), "parent", "目标必须是页面、卡片或分组");
        return parent.optJSONArray("children");
    }

    private static void update(JSONObject item, JSONObject props) throws JSONException {
        check(props != null && props.length() != 0, "props", "需要待修改的属性");
        if (item.optBoolean("locked")) {
            check(props.length() == 1 && Boolean.FALSE.equals(props.opt("locked")), "props", "被锁定的控件只能解锁");
        }
        for (Iterator<String> it = props.keys(); it.hasNext();) {
            String key = it.next();
            check(!key.equals("id") && !key.equals("type") && !key.equals("children"),
                    "props." + key, "不能直接更改 ID、类型或子控件数组");
            if (props.isNull(key)) {
                check(item.has(key), "props." + key, "该属性尚未设置");
                item.remove(key);
            } else item.put(key, props.get(key));
        }
    }

    private static boolean hasLockedChild(JSONObject item) {
        JSONArray children = item.optJSONArray("children");
        if (children == null) return false;
        for (int i = 0; i < children.length(); i++) {
            JSONObject child = children.optJSONObject(i);
            if (child.optBoolean("locked") || hasLockedChild(child)) return true;
        }
        return false;
    }

    private static void rename(JSONObject doc, JSONObject node, Map<String, String> refs, Set<String> reserved)
            throws JSONException {
        String old = node.getString("id"), id;
        int index = 1;
        do {
            String suffix = "_copy" + (index == 1 ? "" : index);
            id = old.substring(0, Math.min(old.length(), 32 - suffix.length())) + suffix;
            index++;
        } while (StudioV2.find(doc, id) != null || !reserved.add(id));
        refs.put(old, id);
        node.put("id", id);
        JSONArray children = node.optJSONArray("children");
        if (children != null) for (int i = 0; i < children.length(); i++) {
            rename(doc, children.getJSONObject(i), refs, reserved);
        }
    }

    private static void redirect(JSONObject node, Map<String, String> refs) throws JSONException {
        JSONObject action = node.optJSONObject("action");
        if (action != null && action.has("target")) {
            String updated = refs.get(action.getString("target"));
            if (updated != null) action.put("target", updated);
        }
        JSONArray children = node.optJSONArray("children");
        if (children != null) for (int i = 0; i < children.length(); i++) redirect(children.getJSONObject(i), refs);
    }
}
