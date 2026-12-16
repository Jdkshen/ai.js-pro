package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shared dp geometry for the editor, MCP and script exports. Never writes resolved bounds into a draft. */
public final class StudioLayout {
    private static final int MIN_DP = 8;
    private static final int TOUCH_DP = 48;
    private static final int MAX_WARNINGS = 64;

    private final Map<String, StudioPatterns.VerticalItem> vertical;

    private StudioLayout(JSONObject doc) {
        vertical = StudioPatterns.verticalItems(doc);
    }

    // Side overrides are physical dp, matching View.setPadding() and the XML
    // inflater. Keep one source of truth for design, diagnostics and export.
    static final class Insets {
        final int left, top, right, bottom;
        final boolean custom;

        Insets(JSONObject node) {
            int pad = node.optInt("padding", node.optInt("inset"));
            int dx = node.optInt("paddingX", pad), dy = node.optInt("paddingY", pad);
            left = node.optInt("paddingLeft", dx);
            top = node.optInt("paddingTop", dy);
            right = node.optInt("paddingRight", dx);
            bottom = node.optInt("paddingBottom", dy);
            custom = node.has("paddingX") || node.has("paddingY") || node.has("inset")
                    || node.has("paddingLeft") || node.has("paddingTop")
                    || node.has("paddingRight") || node.has("paddingBottom");
        }

        int horizontal() { return left + right; }
        int vertical() { return top + bottom; }
    }

    private static int lineHeight(JSONObject text) {
        return (text.optInt("size", 16) * 14 + 9) / 10;
    }

    /** A fixed-height title may have fewer available rows than its requested cap. */
    static int lineLimit(JSONObject text) {
        if (!"text".equals(text.optString("type"))) return 0;
        int cap = text.optInt("maxLines");
        if (text.optBoolean("autoHeight")) return cap;
        int available = text.optInt("height") - new Insets(text).vertical();
        int rows = Math.max(1, available / lineHeight(text));
        return cap == 0 ? rows : Math.min(cap, rows);
    }

    /** widthDp=0 preserves each page's own width. A nonzero value is the actual host's available width. */
    public static JSONObject resolve(JSONObject doc, int widthDp) {
        doc = StudioPatterns.expand(doc);
        StudioV2Validator.validate(doc);
        StudioV2Validator.check(widthDp >= 0 && widthDp <= 4096, "widthDp", "取值范围 0 至 4096");
        try {
            JSONObject resolved = StudioPatterns.detached(doc);
            StudioLayout layout = new StudioLayout(doc);
            JSONArray pages = resolved.getJSONArray("pages");
            for (int i = 0; i < pages.length(); i++) {
                JSONObject page = pages.getJSONObject(i);
                layout.measurePage(page, resolved.optJSONObject("theme"), widthDp);
            }
            return resolved;
        } catch (JSONException ex) {
            throw new IllegalArgumentException("布局解析失败", ex);
        }
    }

    // Only a validated setText value has changed. Start at design size again,
    // preserving the expanded repeat metadata and all other pages' native state.
    static JSONObject previewPage(JSONObject draft, int index, int widthDp) throws JSONException {
        JSONObject page = new JSONObject(draft.getJSONArray("pages").getJSONObject(index).toString());
        new StudioLayout(draft).measurePage(page, draft.optJSONObject("theme"), widthDp);
        return page;
    }

    private void measurePage(JSONObject page, JSONObject theme, int widthDp) throws JSONException {
        JSONObject design = null;
        if (widthDp != 0 && widthDp != page.getInt("width")) {
            if ("proportional".equals(fitMode(page))) {
                double ratio = (double) widthDp / page.getInt("width");
                measure(page, theme, null);
                scaleResolved(page, ratio, 0, 0);
                return;
            }
            // An absolute box can itself be a weighted row item or fill a
            // column. Its design width is the resolved width at 1:1.
            design = new JSONObject(page.toString());
            measure(design, theme, null);
            page.put("width", widthDp);
        }
        measure(page, theme, design);
    }

    // Prefer reflow for reading layouts. Fixed-position pages should keep their
    // proportions as the host width changes. An explicit page choice always wins.
    static String fitMode(JSONObject page) {
        String mode = page.optString("fitMode", "auto");
        if (!"auto".equals(mode)) return mode;
        return "absolute".equals(page.optString("layout", "absolute")) && !hasAutoHeight(page)
                ? "proportional" : "width";
    }

    private static boolean hasAutoHeight(JSONObject node) {
        if (node.optBoolean("autoHeight")) return true;
        JSONArray children = node.optJSONArray("children");
        if (children != null) for (int i = 0; i < children.length(); i++) {
            if (hasAutoHeight(children.optJSONObject(i))) return true;
        }
        return false;
    }

    // Only scale the resolved copy. Repeated previews always start at design
    // size, and contiguous edges round to the same coordinate on both axes.
    private static void scaleResolved(JSONObject n, double ratio, int parentX, int parentY) throws JSONException {
        // Round the same absolute edge once. Rounding a child in isolation can turn
        // a 24dp full-height label into 19dp inside an 18dp repeated row at 280/360.
        int x = parentX + n.optInt("x"), y = parentY + n.optInt("y");
        int width = n.getInt("width"), height = n.getInt("height");
        int contentBottom = y + n.optInt("contentHeight", height);
        Insets pad = new Insets(n);
        String type = n.optString("type");
        boolean button = "button".equals(type) || "materialButton".equals(type);
        int radius = "fab".equals(type) ? Math.min(n.getInt("width"), n.getInt("height")) / 2
                : button ? 12 : "card".equals(type) ? 16 : 0;
        if (n.has("radius") || radius > 0)
            n.put("radius", Math.round(n.optInt("radius", radius) * ratio));
        if (n.has("size") || button || "text".equals(type) || "input".equals(type)
                || "switch".equals(type) || "checkbox".equals(type) || "fab".equals(type))
            n.put("size", Math.max(1, n.optInt("size", 16) * ratio));
        if (n.has("x")) n.put("x", span(parentX, x, ratio));
        if (n.has("y")) n.put("y", span(parentY, y, ratio));
        n.put("width", Math.max(1, span(x, x + width, ratio)));
        n.put("height", Math.max(1, span(y, y + height, ratio)));
        for (String k : new String[]{"gap", "padding", "paddingLeft", "paddingTop", "paddingRight",
                "paddingBottom", "paddingX", "paddingY", "inset"}) {
            if (n.has(k)) n.put(k, Math.round(n.getInt(k) * ratio));
        }
        JSONArray children = n.optJSONArray("children");
        if (children == null) return;
        Insets scaled = new Insets(n);
        int left = span(x, x + pad.left, ratio);
        int top = span(y, y + pad.top, ratio);
        int right = span(x + width - pad.right, x + width, ratio);
        if (n.has("contentHeight")) n.put("contentHeight", Math.max(1, span(y, contentBottom, ratio)));
        int bottom = span(contentBottom - pad.bottom, contentBottom, ratio);
        if (scaled.left != left) n.put("paddingLeft", left);
        if (scaled.top != top) n.put("paddingTop", top);
        if (scaled.right != right) n.put("paddingRight", right);
        if (scaled.bottom != bottom) n.put("paddingBottom", bottom);
        for (int i = 0; i < children.length(); i++)
            scaleResolved(children.getJSONObject(i), ratio, x + pad.left, y + pad.top);
    }

    private static int span(int start, int end, double ratio) {
        return (int) (Math.round(end * ratio) - Math.round(start * ratio));
    }

    /** Resolve only the current node on a validated copy, without reflowing the legacy layout. */
    static void resolveColors(JSONObject box, JSONObject theme) throws JSONException {
        StudioBackground.resolve(box);
        String bg = StudioGradient.background(box, "");
        if (LinearGradientSpec.matches(bg)) {
            box.put("background", StudioGradient.resolve(bg, theme));
            box.remove("gradient");
        }
        if (theme != null) {
            for (String key : new String[]{"color", "background"}) {
                String color = box.optString(key);
                if (color.startsWith("$")) box.put(key, theme.getString(color.substring(1)));
            }
        }
    }

    private void measure(JSONObject box, JSONObject theme, JSONObject design) throws JSONException {
        resolveColors(box, theme);
        Insets pad = new Insets(box);
        JSONArray children = box.optJSONArray("children");
        if (children == null) {
            if (box.optBoolean("autoHeight")) box.put("height", naturalHeight(box, pad));
            return;
        }
        boolean row = "row".equals(box.optString("layout"));
        boolean flow = row || "column".equals(box.optString("layout"));
        int innerW = box.getInt("width") - pad.horizontal();
        JSONArray basis = design == null ? null : design.getJSONArray("children");
        int original = design == null ? innerW : design.getInt("width") - pad.horizontal();
        int space = row ? innerW : box.getInt("height") - pad.vertical();
        int visible = 0, weights = 0, gap = box.optInt("gap");
        String axis = row ? "width" : "height";
        // Size fixed and content-driven children first. Weights share the space left over.
        for (int i = 0; i < children.length(); i++) {
            JSONObject child = children.getJSONObject(i);
            JSONObject source = basis == null ? null : basis.getJSONObject(i);
            if (!flow && original > 0 && innerW > 0 && original != innerW) {
                // Scale edges, not widths independently. Adjacent boxes must
                // share a boundary even at a fractional scale.
                int x = source.getInt("x");
                int left = (int) Math.round(x * (double) innerW / original);
                int right = (int) Math.round((x + source.getInt("width")) * (double) innerW / original);
                child.put("x", left).put("width", Math.max(1, right - left));
            }
            if (child.optBoolean("fillWidth")) {
                child.put("width", Math.max(MIN_DP, innerW - (flow ? 0 : child.getInt("x"))));
            }
            if (child.optBoolean("hidden")) {
                measure(child, theme, source);
                continue;
            }
            visible++;
            int weight = child.optInt("weight");
            if (weight > 0) weights += weight;
            else {
                measure(child, theme, source);
                space -= child.getInt(axis);
            }
        }
        space = Math.max(0, space - gap * Math.max(0, visible - 1));
        int cursor = 0, bottom = 0, consumed = 0;
        for (int i = 0; i < children.length(); i++) {
            JSONObject child = children.getJSONObject(i);
            if (child.optBoolean("hidden")) continue;
            int weight = child.optInt("weight");
            if (weight > 0) {
                // Split at cumulative boundaries to retain all integer dp, including the last pixel.
                int size = space * (consumed + weight) / weights - space * consumed / weights;
                consumed += weight;
                child.put(axis, Math.max(MIN_DP, size));
                measure(child, theme, basis == null ? null : basis.getJSONObject(i));
            }
            if (flow) {
                child.put("x", row ? cursor : 0).put("y", row ? 0 : cursor);
                cursor += child.getInt(axis) + gap;
            } else {
                // Expansion emits a contiguous run. Only the first item is
                // anchored; subsequent rows follow the preceding measured edge.
                StudioPatterns.VerticalItem item = vertical.get(child.getString("id"));
                if (item != null && item.auto && item.index > 0) {
                    JSONObject previous = children.getJSONObject(i - 1);
                    child.put("y", previous.getInt("y") + previous.getInt("height") + item.gap);
                }
            }
            bottom = Math.max(bottom, child.getInt("y") + child.getInt("height"));
        }
        int content = Math.max(MIN_DP, bottom + pad.vertical());
        boolean scroll = box.optBoolean("scroll");
        if (box.optBoolean("autoHeight")) box.put("height", scroll ? Math.min(content, box.getInt("height")) : content);
        if (scroll) box.put("contentHeight", Math.max(content, box.getInt("height")));
    }

    // Deterministic draft metrics also work without Android (CLI/JVM). Images retain their aspect box.
    private static int naturalHeight(JSONObject n, Insets padding) throws JSONException {
        String type = n.getString("type");
        if (!isInteractive(type) && !"text".equals(type)) return n.getInt("height");
        int font = n.optInt("size", 16);
        int lines = 1;
        if (!"input".equals(type) && !"slider".equals(type)) {
            int width = Math.max(1, n.getInt("width") - padding.horizontal()
                    - (("checkbox".equals(type) || "switch".equals(type)) ? TOUCH_DP : 0));
            String text = n.optString("text");
            int used = 0;
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\n') { lines++; used = 0; continue; }
                int advance = cp < 128 ? (font * 3 + 4) / 5 : font;
                if (used > 0 && used + advance > width) { lines++; used = 0; }
                used += advance;
            }
        }
        if (n.has("maxLines")) lines = Math.min(lines, n.optInt("maxLines"));
        int content = lines * lineHeight(n) + padding.vertical();
        return Math.max(isInteractive(type) ? TOUCH_DP : MIN_DP, content);
    }

    private static boolean isInteractive(String type) {
        switch (type) {
            case "button": case "materialButton": case "fab": case "input":
            case "switch": case "checkbox": case "slider": return true;
            default: return false;
        }
    }

    /** Report geometry separately from structural errors, so intentional designs can still be edited. */
    public static JSONArray warnings(JSONObject resolvedDoc) {
        JSONArray result = new JSONArray();
        try {
            StudioLayout layout = new StudioLayout(resolvedDoc);
            JSONArray pages = resolvedDoc.getJSONArray("pages");
            for (int i = 0; i < pages.length(); i++) {
                layout.collectPage(pages.getJSONObject(i), result);
            }
            return result;
        } catch (JSONException ex) {
            throw new IllegalArgumentException("布局检查失败", ex);
        }
    }

    // Select the page before applying MAX_WARNINGS. Other pages must not consume its budget.
    static JSONArray pageWarnings(JSONObject resolvedDoc, JSONObject resolvedPage) throws JSONException {
        JSONArray result = new JSONArray();
        new StudioLayout(resolvedDoc).collectPage(resolvedPage, result);
        return result;
    }

    private void collectPage(JSONObject page, JSONArray out) throws JSONException {
        String pageId = page.getString("id");
        List<Bounds> controls = new ArrayList<>();
        collect(pageId, page, 0, 0, false, controls, out);
        overlaps(pageId, controls, out);
    }

    private static final class Bounds {
        final String id;
        final int left, top, right, bottom;
        Bounds(String id, int x, int y, int w, int h) {
            this.id = id;
            left = x;
            top = y;
            right = x + w;
            bottom = y + h;
        }
    }

    private static void overlaps(String pageId, List<Bounds> controls, JSONArray out) throws JSONException {
        for (int k = 0; k < controls.size(); k++) {
            Bounds a = controls.get(k);
            for (int j = 0; j < k; j++) {
                Bounds b = controls.get(j);
                if (a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) {
                    warn(out, pageId, a.id, "OVERLAP", "与 " + b.id + " 重叠").put("otherId", b.id);
                    if (out.length() >= MAX_WARNINGS && out.getJSONObject(MAX_WARNINGS - 1).optBoolean("truncated"))
                        return;
                }
            }
        }
    }

    private void collect(String pageId, JSONObject parent, int x, int y, boolean overlay,
                                List<Bounds> controls, JSONArray out) throws JSONException {
        Insets padding = new Insets(parent);
        int width = parent.getInt("width") - padding.horizontal();
        int height = parent.optInt("contentHeight", parent.getInt("height")) - padding.vertical();
        JSONArray children = parent.getJSONArray("children");
        JSONObject runWarning = null;
        for (int i = 0; i < children.length(); i++) {
            JSONObject node = children.getJSONObject(i);
            if (node.optBoolean("hidden")) continue;
            String id = node.getString("id");
            int left = node.getInt("x"), top = node.getInt("y");
            int w = node.getInt("width"), h = node.getInt("height");
            int right = left + w, bottom = top + h;
            if (left < 0 || top < 0 || right > width || bottom > height) {
                String parentId = parent.getString("id");
                StudioPatterns.VerticalItem item = vertical.get(id);
                if (item != null && !item.auto && bottom > height) {
                    if (runWarning == null || !item.group.equals(runWarning.optString("repeatId"))) {
                        runWarning = warn(out, pageId, id, "OUT_OF_BOUNDS", "超出 " + parentId + " 的内容区域")
                                .put("parentId", parentId).put("repeatId", item.group)
                                .put("firstIndex", item.index).put("fixedRowHeight", h)
                                .put("right", right).put("availableWidth", width).put("availableHeight", height);
                    }
                    runWarning.put("lastIndex", item.index).put("lastId", id).put("bottom", bottom)
                            .put("overflowBottom", bottom - height)
                            .put("message", item.group + " 固定行高 " + h + "dp，超出 " + parentId
                                    + " 底部 " + (bottom - height) + "dp。请调整行高或给重复项设置 autoHeight");
                } else {
                    warn(out, pageId, id, "OUT_OF_BOUNDS", "超出 " + parentId + " 的内容区域")
                            .put("parentId", parentId).put("right", right).put("bottom", bottom)
                            .put("availableWidth", width).put("availableHeight", height);
                }
            }
            if ((node.has("action") || isInteractive(node.getString("type"))) && (w < TOUCH_DP || h < TOUCH_DP)) {
                warn(out, pageId, id, "SMALL_TOUCH_TARGET", "建议点击区至少为 48 × 48 dp")
                        .put("width", w).put("height", h);
            }
            boolean allow = overlay || node.optBoolean("allowOverlap");
            int ax = x + padding.left + left, ay = y + padding.top + top;
            if (node.optBoolean("scroll")) {
                // Offscreen rows occupy the scroller's own coordinate space, not the next sibling's.
                List<Bounds> content = new ArrayList<>();
                collect(pageId, node, 0, 0, false, content, out);
                overlaps(pageId, content, out);
                if (!allow) controls.add(new Bounds(id, ax, ay, w, h));
            } else if (node.has("children")) collect(pageId, node, ax, ay, allow, controls, out);
            else if (!allow) controls.add(new Bounds(id, ax, ay, w, h));
        }
    }

    private static JSONObject warn(JSONArray out, String pageId, String id, String code, String message)
            throws JSONException {
        if (out.length() >= MAX_WARNINGS) {
            out.getJSONObject(MAX_WARNINGS - 1).put("truncated", true);
            return new JSONObject();
        }
        JSONObject result = new JSONObject().put("pageId", pageId).put("id", id)
                .put("code", code).put("message", message);
        out.put(result);
        return result;
    }
}
