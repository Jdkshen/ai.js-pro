package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Extract text and button labels in DOM order. No WebView, URL fetching, CSS or JS evaluation. */
final class StudioStitchHtml {
    private static final int LIMIT = StudioDocument.MAX_CHILDREN;
    private final JSONObject root = new JSONObject();
    private final List<JSONObject> items = new ArrayList<>();
    private int visited, omitted, shortened;
    private boolean needsResult;

    static StudioStitch.Page page(String name, String html, List<StudioStitchTheme> themes) throws JSONException {
        StudioStitchHtml parser = new StudioStitchHtml();
        Element body = Jsoup.parse(html).body();
        if (body.getAllElements().size() > 10000)
            throw new IllegalArgumentException("HTML 超过 10000 个元素");
        body.select("script, style, link, noscript, template, svg, iframe, object, embed, canvas, "
                + "audio, video, [hidden], [aria-hidden=true], .hidden, .sr-only, .material-icons, "
                + ".material-symbols-outlined, .material-symbols-rounded, .material-symbols-sharp").remove();
        for (Element e : body.select("[style]")) {
            String style = e.attr("style").toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            if (style.contains("display:none") || style.contains("visibility:hidden")) e.remove();
        }
        boolean dark = body.hasClass("dark") || body.parent() != null && body.parent().hasClass("dark");
        parser.visit(body, 0);
        return parser.finish(name, themes.isEmpty() ? null : themes.get(dark ? themes.size() - 1 : 0));
    }

    private void visit(Element e, int depth) throws JSONException {
        if (++visited > 10000 || depth > 64) throw new IllegalArgumentException("HTML 嵌套过深或过于复杂");
        String tag = e.normalName();
        if (tag.equals("body") || tag.equals("main")) {
            String bg = StudioStitchTheme.color(css(e, "background-color"));
            if (bg == null) bg = StudioStitchTheme.color(css(e, "background"));
            Integer padding = StudioStitchTheme.dimension(css(e, "padding"), false);
            for (String cls : e.classNames()) {
                if (bg == null && cls.startsWith("bg-[") && cls.endsWith("]"))
                    bg = StudioStitchTheme.color(cls.substring(4, cls.length() - 1));
                if (padding == null && cls.matches("p-\\d{1,2}"))
                    padding = Math.min(48, Integer.parseInt(cls.substring(2)) * 4);
            }
            if (bg != null) root.put("background", bg);
            if (padding != null) root.put("padding", padding);
        }
        boolean input = tag.equals("input");
        if (input && !e.attr("type").matches("(?i)button|submit|reset")) return;
        boolean button = input || tag.equals("button") || "button".equalsIgnoreCase(e.attr("role"));
        if (button) {
            String label = input ? e.attr("value") : e.text();
            if (label.isEmpty()) label = e.attr("aria-label");
            if (label.isEmpty()) label = e.attr("title");
            add(e, label, true);
            return;
        }
        if (tag.equals("textarea") || tag.equals("select")) return;
        if (tag.matches("h[1-6]|p|label|a|li|span|strong|small|em")
                && e.children().select("button, input, [role=button], div, li, p, h1, h2, h3, h4, h5, h6").isEmpty()) {
            add(e, e.text(), false);
            return;
        }
        for (Node n : e.childNodes()) {
            if (n instanceof Element) visit((Element) n, depth + 1);
            else if (n instanceof TextNode) add(e, ((TextNode) n).text(), false);
        }
    }

    private static String css(Element e, String key) {
        for (String property : e.attr("style").split(";")) {
            int colon = property.indexOf(':');
            if (colon > 0 && key.equalsIgnoreCase(property.substring(0, colon).trim()))
                return property.substring(colon + 1).trim();
        }
        return null;
    }

    private void add(Element e, String text, boolean button) throws JSONException {
        text = text.replace('\u00A0', ' ').trim();
        if (text.isEmpty()) return;
        boolean simulate = button && !text.matches("(?i)关闭|close");
        if (items.size() >= LIMIT - (needsResult || simulate ? 1 : 0)) {
            omitted++;
            return;
        }
        needsResult |= simulate;
        if (text.length() > 480) {
            int end = Character.isHighSurrogate(text.charAt(479)) ? 479 : 480;
            text = text.substring(0, end) + "…";
            shortened++;
        }
        String type = button ? "button" : "text";
        JSONObject item = new JSONObject().put("id", type + (items.size() + 1))
                .put("type", type).put("text", text);
        String color = StudioStitchTheme.color(css(e, "color"));
        Integer size = StudioStitchTheme.dimension(css(e, "font-size"), true);
        for (String cls : e.classNames()) {
            if (cls.startsWith("text-[") && cls.endsWith("]")) {
                String value = cls.substring(6, cls.length() - 1);
                if (color == null) color = StudioStitchTheme.color(value);
                if (size == null) size = StudioStitchTheme.dimension(value, true);
            }
            if (size == null) {
                switch (cls) {
                    case "text-xs": size = 12; break;
                    case "text-sm": size = 14; break;
                    case "text-base": size = 16; break;
                    case "text-lg": size = 18; break;
                    case "text-xl": size = 20; break;
                    case "text-2xl": size = 24; break;
                    case "text-3xl": size = 30; break;
                }
            }
        }
        if (size == null && e.normalName().matches("h[1-4]")) size = 28 - 2 * (e.normalName().charAt(1) - '1');
        if (size != null) item.put("size", size);
        if (color != null) item.put("color", color);
        items.add(item);
    }

    private StudioStitch.Page finish(String name, StudioStitchTheme theme) throws JSONException {
        if (items.isEmpty()) throw new IllegalArgumentException("HTML 中未找到可导入的静态文字或按钮");
        JSONArray children = new JSONArray(), actions = new JSONArray();
        for (JSONObject item : items) {
            children.put(item);
            if (!"button".equals(item.getString("type"))) continue;
            String text = item.getString("text");
            JSONObject wire = new JSONObject().put("source", item.getString("id")).put("event", "click");
            if (text.matches("(?i)关闭|close")) wire.put("type", "close");
            else wire.put("type", "setText").put("target", "result").put("value", "模拟点击 · " + text);
            actions.put(wire);
        }
        if (needsResult) children.put(new JSONObject().put("id", "result").put("type", "text")
                .put("text", "点击按钮试用"));
        root.put("type", "vertical").put("children", children);
        JSONObject doc = new JSONObject().put("version", 1).put("root", root).put("actions", actions);
        if (theme != null) theme.apply(doc, false);
        if (!root.has("padding")) root.put("padding", 16);
        String summary = "静态纵向提取 " + items.size() + " 项，含 " + actions.length() + " 个按钮"
                + (needsResult ? "，附模拟点击反馈" : "") + "。不保留网页逻辑、图片或完整排版。"
                + (theme == null ? "" : "已参考 " + theme.mode + " DESIGN.md。")
                + (omitted == 0 ? "" : "超出上限，省略 " + omitted + " 项。")
                + (shortened == 0 ? "" : "已截短 " + shortened + " 段长文。");
        return new StudioStitch.Page(name, summary, doc);
    }
}
