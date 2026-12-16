package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Locale;

/** In-memory v1 editor. Only validated revisions reach preview, autosave or export. */
final class StudioSession {
    interface Edit { void apply(JSONObject doc) throws JSONException; }

    private static final class Revision {
        final JSONObject doc;
        final int index;
        Revision(JSONObject doc, int index) {
            this.doc = doc;
            this.index = index;
        }
    }

    private final ArrayDeque<Revision> history = new ArrayDeque<>();
    private JSONObject document;
    private int selected;

    StudioSession(JSONObject initial) {
        StudioDocument.validate(initial);
        document = initial;
        select(Math.min(1, children().length() - 1));
    }

    JSONObject document() { return document; }
    JSONArray children() { return children(document); }
    int selected() { return selected; }
    JSONObject item() { return children().optJSONObject(selected); }
    boolean canUndo() { return !history.isEmpty(); }
    void select(int index) { selected = Math.max(0, Math.min(index, children().length() - 1)); }

    static JSONArray children(JSONObject doc) {
        return doc.optJSONObject("root").optJSONArray("children");
    }

    static JSONObject action(JSONObject doc, String source) {
        JSONArray actions = doc.optJSONArray("actions");
        for (int i = 0; i < actions.length(); i++) {
            JSONObject wire = actions.optJSONObject(i);
            if (source.equals(wire.optString("source"))) return wire;
        }
        return null;
    }

    /** One undo step per field-editing gesture, not per keystroke. */
    void edit(Edit edit, boolean grouped) {
        try {
            JSONObject next = new JSONObject(document.toString());
            edit.apply(next);
            StudioDocument.validate(next);
            if (!grouped) remember();
            document = next;
        } catch (JSONException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    void replace(JSONObject next) {
        StudioDocument.validate(next);
        remember();
        document = next;
        select(0);
    }

    private void remember() {
        if (history.size() == 20) history.removeFirst();
        history.addLast(new Revision(document, selected));
    }

    void undo() {
        if (!canUndo()) return;
        Revision last = history.removeLast();
        document = last.doc;
        selected = last.index;
    }

    void add(boolean button) {
        int count = children().length();
        if (count >= StudioDocument.MAX_CHILDREN) throw new IllegalArgumentException("最多 24 个控件");
        String type = button ? "button" : "text";
        int suffix = 1;
        String target = null;
        java.util.Set<String> used = new java.util.HashSet<>();
        for (int i = 0; i < count; i++) {
            JSONObject item = children().optJSONObject(i);
            String id = item.optString("id");
            used.add(id);
            if (target == null && "text".equals(item.optString("type"))) target = id;
        }
        while (used.contains(type + suffix)) suffix++;
        String id = type + suffix;
        String dest = target;
        edit(doc -> {
            children(doc).put(new JSONObject().put("id", id).put("type", type)
                    .put("text", button ? (dest == null ? "关闭" : "新按钮") : "新文本"));
            if (button) {
                JSONObject wire = new JSONObject().put("source", id).put("event", "click");
                if (dest == null) wire.put("type", "close");
                else wire.put("type", "setText").put("target", dest).put("value", "已点击按钮");
                doc.getJSONArray("actions").put(wire);
            }
        }, false);
        select(count);
    }

    void move(int delta) {
        int to = selected + delta;
        if (to < 0 || to >= children().length()) return;
        edit(doc -> {
            JSONArray list = children(doc);
            Object old = list.get(selected);
            list.put(selected, list.get(to));
            list.put(to, old);
        }, false);
        select(to);
    }

    void remove() {
        if (children().length() <= 1) throw new IllegalArgumentException("至少保留一个控件");
        String id = item().optString("id");
        edit(doc -> {
            JSONArray actions = doc.getJSONArray("actions");
            for (int i = actions.length() - 1; i >= 0; i--) {
                JSONObject a = actions.getJSONObject(i);
                if (id.equals(a.optString("target"))) {
                    throw new IllegalArgumentException("请先修改按钮 #" + a.optString("source") + " 的目标");
                }
                if (id.equals(a.optString("source"))) actions.remove(i);
            }
            children(doc).remove(selected);
        }, false);
        select(selected);
    }

    static String inferEngine(String name, String source) {
        String first = source.substring(0, Math.min(source.length(), 160)).split("\n", 2)[0]
                .replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
        if (first.startsWith("\"") || first.startsWith("'")) {
            String directive = first.substring(1).split("[\"']", 2)[0];
            if (directive.contains("quickjs")) return "quickjs";
            if (directive.contains("nodejs")) return "node";
            if (directive.contains("rhino")) return "rhino";
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".quickjs.js") || lower.endsWith(".qjs")) return "quickjs";
        if (lower.endsWith(".node.js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) return "node";
        return "rhino";
    }
}
