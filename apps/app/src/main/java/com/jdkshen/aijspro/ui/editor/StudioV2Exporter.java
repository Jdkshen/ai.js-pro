package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/** Static, allowlisted XML; user labels, images and action values are bound separately. */
final class StudioV2Exporter {
    private final StringBuilder xml = new StringBuilder("<frame w=\"*\" h=\"*\">");
    private final JSONArray items = new JSONArray();
    private final JSONArray pages = new JSONArray();

    private final boolean nativeMaterial;
    private final boolean legacyContrast;
    // Non-null only when exporting a page module. Preserve the names of palette
    // entries even when two theme variables currently have the same value.
    private final JSONObject componentSource;
    private final boolean includeActions;
    private final boolean legacyHidden;
    private final boolean legacyTap;
    private final boolean fixedColumns;
    private final JSONArray colors = new JSONArray();
    private final Map<String, StudioPatterns.VerticalItem> vertical;

    private StudioV2Exporter(boolean nativeMaterial, boolean legacyContrast, boolean legacyHidden, boolean legacyTap,
                             JSONObject resolved, boolean fixedColumns) {
        this.fixedColumns = fixedColumns;
        this.nativeMaterial = nativeMaterial;
        this.legacyContrast = legacyContrast;
        this.legacyHidden = legacyHidden;
        this.legacyTap = legacyTap;
        this.componentSource = null;
        this.includeActions = true;
        this.vertical = StudioPatterns.verticalItems(resolved);
    }

    private StudioV2Exporter(boolean nativeMaterial, JSONObject componentSource, boolean includeActions) {
        this.nativeMaterial = nativeMaterial;
        this.legacyContrast = this.legacyHidden = this.legacyTap = false;
        this.componentSource = componentSource;
        this.fixedColumns = false;
        this.includeActions = includeActions;
        this.vertical = StudioPatterns.verticalItems(componentSource);
    }

    static String panelSource(JSONObject document, boolean nativeMaterial) throws JSONException {
        return panelSource(document, nativeMaterial, false);
    }

    static String panelSource(JSONObject document, boolean nativeMaterial, boolean legacyContrast) throws JSONException {
        return panelSource(document, nativeMaterial, legacyContrast, false);
    }

    static String panelSource(JSONObject document, boolean nativeMaterial, boolean legacyContrast,
                              boolean legacyHidden) throws JSONException {
        return panelSource(document, nativeMaterial, legacyContrast, legacyHidden, false);
    }

    static String panelSource(JSONObject document, boolean nativeMaterial, boolean legacyContrast,
                              boolean legacyHidden, boolean legacyTap) throws JSONException {
        JSONObject resolved = StudioLayout.resolve(document, 0);
        return new StudioV2Exporter(nativeMaterial, legacyContrast, legacyHidden, legacyTap, resolved,
                legacyContrast || legacyHidden || legacyTap)
                .build(resolved.getJSONArray("pages"));
    }

    /** Compare older generated scripts against their original, fixed-height column XML. */
    static String priorColumnPanel(JSONObject document, boolean nativeMaterial) throws JSONException {
        JSONObject resolved = StudioLayout.resolve(document, 0);
        return new StudioV2Exporter(nativeMaterial, false, false, false, resolved, true)
                .build(resolved.getJSONArray("pages"));
    }

    /** Rebuild only the pre-1760 standalone template, for exact comparison during rewrite. */
    static String priorRepeatPanel(JSONObject document, boolean nativeMaterial) throws JSONException {
        if (!StudioPatterns.uses(document)) return null;
        JSONObject expanded = StudioPatterns.expand(document);
        boolean changed = false;
        for (Map.Entry<String, StudioPatterns.VerticalItem> entry : StudioPatterns.verticalItems(expanded).entrySet()) {
            StudioPatterns.VerticalItem item = entry.getValue();
            if (!item.auto || item.index == 0) continue;
            JSONObject n = StudioV2.find(expanded, entry.getKey());
            int y = n.getInt("y") + item.index * (n.getInt("height") + item.gap);
            if (y > 2400) return null; // The old exporter rejected this draft.
            n.put("y", y);
            changed = true;
        }
        // Drop only the in-memory placement metadata. The old serializer laid
        // out ordinary absolute children after computing the fixed offsets.
        return changed ? priorColumnPanel(new JSONObject(expanded.toString()), nativeMaterial) : null;
    }

    static JSONObject componentPayload(JSONObject document, boolean nativeMaterial, String pageId, int widthDp)
            throws JSONException {
        return componentPayload(document, nativeMaterial, pageId, widthDp, false);
    }

    static JSONObject componentPayload(JSONObject document, boolean nativeMaterial, String pageId,
                                       int widthDp, boolean includeActions) throws JSONException {
        document = StudioPatterns.expand(document);
        StudioV2Validator.check(widthDp >= 0 && widthDp <= 4096, "widthDp", "取值范围 0 至 4096");
        // Keep the 1:1 local geometry for every box. widthDp is the initial
        // available width, never a replacement for the design coordinate space.
        JSONArray all = StudioLayout.resolve(document, 0).getJSONArray("pages");
        for (int i = 0; i < all.length(); i++) {
            JSONObject page = all.getJSONObject(i);
            if (!page.getString("id").equals(pageId)) continue;
            StudioV2Exporter renderer = new StudioV2Exporter(nativeMaterial, document, includeActions);
            renderer.xml.setLength(0);
            renderer.pageContent(page, page.optBoolean("scroll"), false);
            int designWidth = page.getInt("width");
            return new JSONObject().put("pageId", pageId).put("designWidth", designWidth)
                    .put("width", widthDp == 0 ? designWidth : widthDp)
                    .put("fitMode", StudioLayout.fitMode(page))
                    .put("items", renderer.items).put("xml", renderer.xml.toString())
                    .put("colors", renderer.colors);
        }
        throw new IllegalArgumentException("找不到指定 pageId");
    }

    private String build(JSONArray source) throws JSONException {
        for (int i = 0; i < source.length(); i++) {
            JSONObject page = source.getJSONObject(i);
            pages.put(page.getString("id"));
            pageContent(page, page.optBoolean("scroll"), i > 0);
        }
        xml.append("</frame>");
        JSONObject payload = new JSONObject().put("pages", pages).put("items", items);
        String data = payload.toString(2).replace("<", "\\u003c")
                .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        return "var panel = " + data + ";\npanel.xml = " + JSONObject.quote(xml.toString()) + ";";
    }

    private void pageContent(JSONObject page, boolean scroll, boolean hidden) throws JSONException {
        String bg = color(page, "background", page.getString("background"));
        String outer = scroll ? "scroll" : "frame";
        xml.append('<').append(outer).append(" w=\"*\" h=\"*\"");
        attr("id", "studio_" + page.getString("id"));
        attr("bg", StudioBackground.drawable(page,bg));
        if (hidden) attr("visibility", "gone");
        boolean legacy = componentSource == null && !page.has("layout") && !page.has("scroll");
        if (legacy) xml.append("><frame w=\"*\" h=\"auto\"><android.widget.HorizontalScrollView w=\"auto\"")
                .append(" h=\"auto\" layout_gravity=\"center_horizontal\"");
        String tag = layout(page);
        xml.append("><").append(tag);
        attr("w", legacy ? page.getInt("width") : "*");
        if (componentSource != null && (page.optBoolean("autoHeight") || scroll && wrapsContent(page)))
            attr("h", "auto");
        else attr("h", page.optInt("contentHeight", page.getInt("height")));
        padding(page, false);
        xml.append('>');
        // A non-active page can become visible. Only explicit hidden flags on
        // design controls suppress callbacks for the lifetime of this render.
        children(page, bg, false, false);
        xml.append("</").append(tag).append('>');
        if (legacy) xml.append("</android.widget.HorizontalScrollView></frame>");
        xml.append("</").append(outer).append('>');
    }

    private static boolean wrapsContent(JSONObject parent) throws JSONException {
        JSONArray children = parent.getJSONArray("children");
        for (int i = 0; i < children.length(); i++) {
            if (children.getJSONObject(i).optBoolean("autoHeight")) return true;
        }
        return false;
    }

    private void padding(JSONObject box, boolean reset) {
        StudioLayout.Insets pad = new StudioLayout.Insets(box);
        if (pad.custom) {
            // Do not combine padding with its overrides. The Rhino and Node
            // inflaters need not visit Android attributes in the same order.
            attr("paddingLeft", pad.left);
            attr("paddingTop", pad.top);
            attr("paddingRight", pad.right);
            attr("paddingBottom", pad.bottom);
        } else if (reset || box.has("padding")) attr("padding", pad.left);
    }

    private static String layout(JSONObject parent) {
        switch (parent.optString("layout")) {
            case "row": return "horizontal";
            case "column": return "vertical";
            default: return "frame";
        }
    }

    private String color(JSONObject owner, String field, String resolved) throws JSONException {
        if (componentSource == null || resolved.isEmpty()) return resolved;
        JSONObject source = StudioV2.find(componentSource, owner.getString("id"));
        String key = "background".equals(field) && StudioBackground.inline(source)
                ? resolved : source.optString(field, resolved);
        int index = colors.length();
        colors.put(LinearGradientSpec.matches(resolved)
                ? StudioGradient.palette(source, resolved)
                : new JSONObject().put("key", key).put("value", resolved));
        return "~c" + index + "~";
    }

    private void children(JSONObject parent, String surface, boolean parentHidden, boolean insideRepeat) throws JSONException {
        JSONArray nodes = parent.getJSONArray("children");
        boolean first = true;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            StudioPatterns.VerticalItem item = vertical.get(n.getString("id"));
            boolean stack = item != null && item.auto;
            // Detached lists are ordinary columns. Keep wrap_content all the way
            // down so Android can also reflow their labels after setText().
            boolean autoColumn = !fixedColumns && "column".equals(n.optString("layout"))
                    && n.optBoolean("autoHeight") && !n.optBoolean("scroll");
            // Keep the group's absolute anchor while allowing Android to move
            // the next item on a width/text change. No extra IDs or callbacks.
            if (stack && item.index == 0) {
                xml.append("<vertical w=\"*\" h=\"auto\"");
                attr("marginTop", n.getInt("y"));
                xml.append('>');
            }
            int margin = stack ? (item.index == 0 ? 0 : item.gap) : n.getInt("y");
            node(n, surface, parent, first ? 0 : parent.optInt("gap"), parentHidden || n.optBoolean("hidden"),
                    margin, insideRepeat || stack || autoColumn);
            if (stack && item.index + 1 == item.length) xml.append("</vertical>");
            if (!n.optBoolean("hidden")) first = false;
        }
    }

    private static String tag(String type) {
        switch (type) {
            case "text": case "button": case "input": case "switch": case "checkbox": return type;
            case "card": case "group": case "divider": return "frame";
            case "image": return "img";
            case "slider": return "seekbar";
            case "progress": return "progressbar";
            case "materialButton": return "com.google.android.material.button.MaterialButton";
            case "fab": return "com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton";
            default: throw new IllegalArgumentException("无法导出控件：" + type);
        }
    }

    private void node(JSONObject n, String surface, JSONObject parent, int gap, boolean hidden,
                      int marginTop, boolean insideRepeat) throws JSONException {
        String type = n.getString("type"), id = n.getString("id"), tag = tag(type);
        int w = n.getInt("width"), h = n.getInt("height");
        boolean material = type.equals("materialButton") || type.equals("fab");
        boolean button = material || type.equals("button");
        boolean layered = LinearGradientSpec.matches(n.optString("background")) || n.has("backgroundImage");
        // ScriptExecuteActivity lacks the MaterialComponents theme required by these
        // constructors. Keep the real button and its listener in a rounded CardView.
        // A Material backgroundTint would flatten the gradient into a solid
        // color. Use the same un-tinted button fallback on all three engines.
        if (material && (!nativeMaterial || layered)) {
            material = false;
            tag = "button";
        }
        boolean toggle = type.equals("switch") || type.equals("checkbox");
        boolean label = button || toggle || type.equals("input") || type.equals("text");
        boolean container = type.equals("group") || type.equals("card");
        boolean scroll = container && n.optBoolean("scroll");
        if (container) tag = scroll ? "scroll" : layout(n);
        String defaultBg = button ? "#2962FF" : type.equals("card") ? "#FFFFFF"
                : type.equals("divider") ? "#D4D9E2" : "";
        String bg = color(n, "background", n.optString("background", defaultBg));
        String localSurface = bg.isEmpty() ? surface : bg;
        int radius = n.optInt("radius", type.equals("fab") ? Math.min(w, h) / 2
                : button ? 12 : type.equals("card") ? 16 : 0);
        boolean rounded = radius > 0 && !material && (!type.equals("image") || layered);
        String drawable = StudioBackground.drawable(n,bg);
        xml.append('<').append(rounded ? "card" : tag);
        boolean row = "row".equals(parent.optString("layout"));
        boolean column = "column".equals(parent.optString("layout"));
        int weight = row || column ? n.optInt("weight") : 0;
        if (weight > 0) attr("layout_weight", weight);
        boolean scale = componentSource != null && !row && !column;
        if (weight > 0 && row) attr("w", 0);
        else if (n.optBoolean("fillWidth") && !row) attr("w", "*");
        else attr("w", scale ? "~x" + w + "~" : w);
        // The draft's measured height is only an estimate for the sample label.
        // Let Android remeasure text and advance flow siblings on setText().
        boolean wrap = (componentSource != null || insideRepeat) && n.optBoolean("autoHeight")
                && (label || container && !scroll) && !(weight > 0 && column);
        if (wrap) attr("h", "auto");
        else attr("h", weight > 0 && column ? 0 : h);
        if (row || column) {
            if (gap > 0) attr(row ? "marginLeft" : "marginTop", gap);
        } else {
            attr("marginLeft", scale ? "~x" + n.getInt("x") + "~" : n.getInt("x"));
            attr("marginTop", marginTop);
        }
        if (n.optBoolean("hidden")) attr("visibility", "gone");
        if (n.has("alpha")) attr("alpha", n.getInt("alpha") / 100f);
        if (rounded) {
            // CardView expects a solid ColorStateList and owns the rounded
            // outline. The child paints images and gradients inside that clip.
            attr("cardBackgroundColor", layered || bg.isEmpty() ? "#00000000" : bg);
            attr("cardCornerRadius", radius + "dp");
            xml.append(" cardElevation=\"0dp\" cardPreventCornerOverlap=\"false\"><")
                    .append(tag).append(" w=\"*\" h=\"").append(wrap ? "auto" : "*").append('"');
            if (layered) attr("bg", drawable);
            else if (button) attr("bg", "#00000000");
        } else if (material) {
            attr("backgroundTint", bg);
            attr("cornerRadius", radius + "dp");
        } else if (!drawable.isEmpty()) attr("bg", drawable);
        attr("id", "studio_" + id);
        if (!scroll) padding(n, button);
        if (label) {
            String align = n.optString("align", button ? "center" : "start");
            attr("gravity", align.equals("center") ? "center" : align + "|center_vertical");
            String ink;
            if (n.has("color")) ink = color(n, "color", n.getString("color"));
            else if (componentSource != null) ink = localSurface.replace("~c", button ? "~b" : "~t");
            else if (button) ink = legacyContrast ? "#FFFFFF" : StudioExporter.buttonForeground(localSurface);
            else ink = StudioExporter.foreground(localSurface);
            attr("textColor", ink);
            attr("textSize", n.optInt("size", 16) + "sp");
            // Preserve the byte-identical legacy standalone template when the
            // draft predates wrapping policies. Component widths change at run time.
            if (componentSource != null || n.has("maxLines") || n.has("ellipsize")) {
                int limit = StudioLayout.lineLimit(n);
                if (limit > 0) {
                    attr("maxLines", limit);
                    if (!"none".equals(n.optString("ellipsize"))) attr("ellipsize", "end");
                }
            }
            if (n.optBoolean("bold")) attr("textStyle", "bold");
            if (toggle) attr("checked", n.optBoolean("checked"));
            if (button) attr("textAllCaps", "false");
            if (type.equals("input")) {
                attr("singleLine", "true");
                if (n.optBoolean("password")) attr("inputType", "textPassword");
                attr("textColorHint", ink);
            }
        } else if (type.equals("slider") || type.equals("progress")) {
            if (type.equals("progress")) attr("style", "@style/Base.Widget.AppCompat.ProgressBar.Horizontal");
            attr("max", 100);
            attr("progress", n.optInt("value", 0));
            attr("progressTint", color(n, "color", n.optString("color", "#2962FF")));
        } else if (type.equals("image")) {
            attr("scaleType", "centerCrop");
            if (n.has("color")) attr("tint",color(n, "color", n.getString("color")));
            if (radius > 0 && !rounded) attr("radius", radius + "dp");
        }
        // ScrollView consumes unclaimed touches itself. Bind the content, too,
        // so Android can cancel the click when a drag takes over. A leading
        // underscore cannot collide with a design ID (must start with a letter).
        String tapId = scroll && !legacyTap && (componentSource != null || n.has("action"))
                ? "_tap_" + id : null;
        if (label || type.equals("image") || componentSource != null || n.has("action")) {
            JSONObject item = new JSONObject().put("id", id).put("type", type).put("text", n.optString("text", ""));
            if (tapId != null) item.put("tapId", tapId);
            if ("input".equals(type) && n.has("value")) item.put("value", n.getString("value"));
            if (scale) {
                item.put("fit", new JSONObject()
                        .put("base", Math.max(1, parent.getInt("width") - new StudioLayout.Insets(parent).horizontal()))
                        .put("x", n.getInt("x")).put("w", n.optBoolean("fillWidth") ? -1 : w)
                        .put("wrapped", rounded));
            }
            if (includeActions && n.has("action")) item.put("action", n.getJSONObject("action"));
            if (hidden && !legacyHidden && (componentSource != null || item.has("action"))) item.put("hidden", true);
            items.put(item);
        }
        if (container) {
            if (scroll) {
                xml.append("><").append(layout(n)).append(" w=\"*\"");
                if (tapId != null) attr("id", "studio_" + tapId);
                if (componentSource != null && wrapsContent(n)) attr("h", "auto");
                else attr("h", n.optInt("contentHeight", h));
                padding(n, false);
            }
            xml.append('>');
            children(n, localSurface, hidden, insideRepeat);
            if (scroll) xml.append("</").append(layout(n)).append('>');
            xml.append("</").append(tag).append('>');
        } else xml.append("/>");
        if (rounded) xml.append("</card>");
    }

    private void attr(String key, Object value) {
        xml.append(' ').append(key).append("=\"").append(value).append('"');
    }
}
