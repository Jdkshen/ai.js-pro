package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A data-only subset of https://github.com/google-labs-code/design.md/blob/main/docs/spec.md.
 * Reads scalar tokens from indented maps, never evaluates YAML tags, aliases or external refs. */
final class StudioStitchTheme {
    private static final Pattern FIELD = Pattern.compile(
            "^( *)['\"]?([A-Za-z0-9_.$-]{1,80})['\"]?\\s*:\\s*(.*)$");
    private static final Pattern HEADING = Pattern.compile(
            "^#{1,6}\\s+(?:\\d+[.)]?\\s+)?(colors?|color palette|typography|spacing)\\s*:?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKDOWN = Pattern.compile(
            "^([A-Za-z0-9_. -]{1,64}?)\\s*(?:[:：|(=]|\\s+[-–—])\\s*(.+)$");
    private static final Pattern MD_COLOR = Pattern.compile(
            "(?i)#[0-9a-f]{3}(?:[0-9a-f]{3})?\\b|\\brgb\\([^)]{1,32}\\)|\\b(?:white|black)\\b");
    private static final Pattern MD_SIZE = Pattern.compile(
            "(?i)(?<![\\w.])(?:\\d{1,4}(?:\\.\\d{1,4})?|\\.\\d{1,4})(?:px|dp|sp|rem|em)\\b");
    private static final String EXPECTED = "建议用 colors.primary / colors.surface / colors.on-surface（#RRGGBB）、"
            + "typography.body.fontSize / typography.button.fontSize（如 16px）、spacing.md（如 12dp）";
    private static final Pattern DIMENSION = Pattern.compile(
            "(\\d{1,4}(?:\\.\\d{1,4})?|\\.\\d{1,4})(px|sp|dp|rem|em)?");
    private static final Pattern RGB = Pattern.compile(
            "rgb\\(\\s*(\\d{1,3})[ ,]+(\\d{1,3})[ ,]+(\\d{1,3})\\s*\\)");
    private static final Pattern LEGACY = Pattern.compile(
            "^[-*+]\\s+\\*{0,2}(Primary|Background|Surface|On Surface|On Background|Text|Neutral)"
            + "(?=[^a-z])[^#]{0,64}(#[a-f0-9]{6})\\b", Pattern.CASE_INSENSITIVE);

    final String mode;
    final String background, ink, accent;
    final Integer padding, bodySize, buttonSize;
    private final LinkedHashSet<String> skipped = new LinkedHashSet<>();

    private StudioStitchTheme(Map<String, String> values, String group) {
        mode = group.isEmpty() ? "" : group.equals("dark") ? "深色" : "浅色";
        for (String key : values.keySet()) {
            if (group.equals("light") && key.startsWith("colors.dark.")) continue;
            if (group.equals("dark") && key.startsWith("colors.light.")) continue;
            skipped.add(key);
        }
        background = color(token(values, "colors", group, "background", "surface", "canvas", "neutral", "bg", "backgroundcolor"));
        ink = color(token(values, "colors", group, "onbackground", "onsurface", "text", "ink", "foreground", "textprimary", "textcolor"));
        accent = color(token(values, "colors", group, "primary", "accent", "secondary", "brand", "primarycolor"));
        padding = dimension(token(values, "spacing", "", "padding", "gutter", "md", "base", "medium", "regular",
                "page", "default", "unit"), false);
        bodySize = dimension(token(values, "typography", "", "bodymd.fontsize", "body.fontsize",
                "bodylarge.fontsize", "bodymedium.fontsize", "bodylg.fontsize", "normal.fontsize",
                "body.size", "body", "bodymd", "bodysize", "bodyfontsize", "basefontsize", "base", "fontsize"), true);
        buttonSize = dimension(token(values, "typography", "", "button.fontsize", "labelmd.fontsize",
                "labellarge.fontsize", "label.fontsize", "labelcaps.fontsize", "button.size", "button",
                "buttonsize", "buttonfontsize", "label"), true);
    }

    private boolean useful() {
        return background != null || ink != null || accent != null
                || padding != null || bodySize != null || buttonSize != null;
    }

    static List<StudioStitchTheme> parse(String source) {
        Map<String, String> values = new LinkedHashMap<>();
        String[] stack = new String[24];
        int[] indents = new int[stack.length];
        int depth = 0;
        boolean header = false, yaml = false, fenced = false, first = true;
        String section = "";
        for (String line : source.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String plain = line.trim();
            if (plain.isEmpty()) continue;
            boolean start = first;
            first = false;
            if (start && plain.equals("---")) {
                header = true;
                continue;
            }
            if (header && plain.equals("---")) {
                header = false;
                depth = 0;
                continue;
            }
            if (!header && plain.startsWith("```")) {
                fenced = !fenced;
                yaml = fenced && plain.matches("(?i)```\\s*ya?ml");
                depth = 0;
                section = "";
                continue;
            }
            if (fenced && !yaml) continue;
            if (!header && !fenced) {
                if (plain.startsWith("#") && line.startsWith("#")) {
                    Matcher h = HEADING.matcher(plain.replace("**", ""));
                    section = h.matches() ? normal(h.group(1)) : "";
                    if (section.startsWith("color")) section = "colors";
                    depth = 0;
                    continue;
                }
                if (markdown(values, section, plain)) continue;
            }
            Matcher field = FIELD.matcher(line);
            if (!field.matches()) continue;
            int indent = field.group(1).length();
            while (depth > 0 && indent <= indents[depth - 1]) depth--;
            if (depth >= stack.length) throw new IllegalArgumentException("DESIGN.md 令牌嵌套过深");
            String key = normal(field.group(2));
            if (depth != 0) key = stack[depth - 1] + "." + key;
            else if (!section.isEmpty() && !family(key)) key = section + "." + key;
            String value = field.group(3).trim();
            if (value.isEmpty() || value.startsWith("# ")) {
                stack[depth] = key;
                indents[depth++] = indent;
            } else if (family(key)) {
                scalar(values, key, value);
            }
        }
        if (header || yaml) throw new IllegalArgumentException("DESIGN.md 的 YAML 区块未闭合");
        boolean light = false, dark = false;
        for (String key : values.keySet()) {
            light |= key.startsWith("colors.light.");
            dark |= key.startsWith("colors.dark.");
        }
        List<StudioStitchTheme> result = new ArrayList<>();
        for (String group : light && dark ? new String[]{"light", "dark"}
                : new String[]{dark ? "dark" : light ? "light" : ""}) {
            StudioStitchTheme theme = new StudioStitchTheme(values, group);
            if (theme.useful()) result.add(theme);
        }
        if (result.isEmpty()) throw new IllegalArgumentException("未找到支持的 DESIGN.md 样式，识别到的键名为 "
                + keys(values.keySet()) + "。" + EXPECTED);
        return result;
    }

    private static boolean family(String key) {
        int dot = key.indexOf('.');
        String family = dot < 0 ? key : key.substring(0, dot);
        return family.equals("colors") || family.equals("typography") || family.equals("spacing");
    }

    private static boolean markdown(Map<String, String> values, String section, String plain) {
        boolean bullet = plain.startsWith("- ") || plain.startsWith("* ") || plain.startsWith("+ ");
        boolean table = plain.startsWith("|");
        if (plain.length() > 2048 || (!bullet && !table && (section.isEmpty() || FIELD.matcher(plain).matches())))
            return false;
        if (bullet && (section.isEmpty() || section.equals("colors"))) {
            Matcher legacy = LEGACY.matcher(plain);
            if (legacy.find()) {
                String key = "colors." + normal(legacy.group(1));
                if (!values.containsKey(key)) scalar(values, key, legacy.group(2));
                return true;
            }
        }
        if (section.isEmpty()) return false;
        String row = plain.substring(bullet ? 2 : table ? 1 : 0).replace("**", "").replace("`", "").trim();
        Matcher entry = MARKDOWN.matcher(row);
        if (!entry.matches()) return false;
        String role = normal(entry.group(1));
        String value = entry.group(2);
        // Explicit YAML has priority over illustrative Markdown, even if a prose
        // example repeats its key with a different value.
        Matcher data = (section.equals("colors") ? MD_COLOR : MD_SIZE).matcher(value);
        if (!data.find()) return false;
        String key = section + "." + role;
        if (!values.containsKey(key)) scalar(values, key, data.group());
        return true;
    }

    private static void scalar(Map<String, String> values, String key, String value) {
        if (values.size() >= 2048) throw new IllegalArgumentException("DESIGN.md 令牌超过 2048 个");
        if (value.startsWith("\"") || value.startsWith("'") || value.startsWith("`")) {
            int end = value.indexOf(value.charAt(0), 1);
            if (end < 1) return;
            value = value.substring(1, end);
        } else {
            int end = value.indexOf(" #", value.lastIndexOf('}') + 1);
            if (end >= 0) value = value.substring(0, end);
        }
        if (value.startsWith("{") && value.endsWith("}") && value.indexOf(':') >= 0) {
            // A single YAML flow map of scalar values. No tags, merges or nested collections.
            String inner = value.substring(1, value.length() - 1);
            if (inner.indexOf('{') < 0 && inner.indexOf('}') < 0) {
                for (String pair : inner.split(",(?=\\s*['\"]?[A-Za-z0-9_.$-]{1,80}['\"]?\\s*:)")) {
                    Matcher entry = FIELD.matcher(pair.trim());
                    if (entry.matches()) scalar(values, key + "." + normal(entry.group(2)), entry.group(3));
                }
                return;
            }
        }
        if (key.endsWith(".value") || key.endsWith(".$value")) key = key.substring(0, key.lastIndexOf('.'));
        if (values.put(key, value.trim()) != null) throw new IllegalArgumentException("DESIGN.md 令牌重复 · " + key);
    }

    private static String keys(Iterable<String> names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (out.length() >= 160) return out.append(" 等").toString();
            if (out.length() != 0) out.append("、");
            out.append(name.length() > 80 ? name.substring(0, 80) + "…" : name);
        }
        return out.length() == 0 ? "（无）" : out.toString();
    }

    private static String normal(String value) {
        return value.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace(" ", "");
    }

    private String token(Map<String, String> data, String family, String group, String... roles) {
        roleLoop: for (String role : roles) {
            String key = family + "." + group + "." + role;
            if (group.isEmpty() || !data.containsKey(key)) key = family + "." + role;
            if (!data.containsKey(key) && !"fontsize".equals(role)) {
                for (String path : data.keySet()) {
                    if (path.startsWith(family + ".") && path.endsWith("." + role)
                            && !path.startsWith("colors.light.") && !path.startsWith("colors.dark.")) {
                        key = path;
                        break;
                    }
                }
            }
            if (!data.containsKey(key)) continue;
            for (int hop = 0; hop < 16; hop++) {
                String value = data.get(key);
                if (value == null) throw new IllegalArgumentException("找不到 DESIGN.md 令牌 · " + key);
                if (!value.startsWith("{") || !value.endsWith("}") || value.contains(":")) {
                    boolean valid = family.equals("colors") ? color(value) != null
                            : dimension(value, family.equals("typography")) != null;
                    if (!valid) continue roleLoop;
                    skipped.remove(key);
                    return value;
                }
                skipped.remove(key);
                key = normal(value.substring(1, value.length() - 1));
            }
            throw new IllegalArgumentException("DESIGN.md 令牌循环引用或层数过多");
        }
        return null;
    }

    static String color(String value) {
        if (value == null) return null;
        String css = value.toLowerCase(Locale.ROOT).trim();
        if (css.equals("white")) return "#FFFFFF";
        if (css.equals("black")) return "#000000";
        if (css.matches("#[a-f0-9]{6}")) return css.toUpperCase(Locale.ROOT);
        if (css.matches("#[a-f0-9]{3}")) {
            StringBuilder out = new StringBuilder("#");
            for (int i = 1; i < 4; i++) out.append(css.charAt(i)).append(css.charAt(i));
            return out.toString().toUpperCase(Locale.ROOT);
        }
        Matcher rgb = RGB.matcher(css);
        if (!rgb.matches()) return null;
        int r = Integer.parseInt(rgb.group(1)), g = Integer.parseInt(rgb.group(2)), b = Integer.parseInt(rgb.group(3));
        return r > 255 || g > 255 || b > 255 ? null : String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b);
    }

    static Integer dimension(String value, boolean font) {
        if (value == null) return null;
        Matcher m = DIMENSION.matcher(value.trim().toLowerCase(Locale.ROOT));
        if (!m.matches()) return null;
        float n = Float.parseFloat(m.group(1));
        if ("rem".equals(m.group(2)) || "em".equals(m.group(2))) n *= 16;
        return Math.max(font ? 12 : 0, Math.min(font ? 32 : 48, Math.round(n)));
    }

    void apply(JSONObject doc, boolean overwrite) throws JSONException {
        if (doc.optInt("version")==2) {
            JSONArray pages=doc.getJSONArray("pages");
            for (int i=0;i<pages.length();i++) {
                JSONObject page=pages.getJSONObject(i);
                set(page,"background",background,overwrite);
                applyLayers(page.getJSONArray("children"),overwrite);
            }
            JSONObject symbols=doc.optJSONObject("symbols");
            if (symbols!=null) for (java.util.Iterator<String> it=symbols.keys();it.hasNext();)
                applyLayers(new JSONArray().put(symbols.getJSONObject(it.next())),overwrite);
            return;
        }
        JSONObject root = doc.getJSONObject("root");
        set(root, "padding", padding, overwrite);
        set(root, "background", background, overwrite);
        JSONArray children = root.getJSONArray("children");
        for (int i = 0; i < children.length(); i++) {
            JSONObject item = children.getJSONObject(i);
            boolean button = "button".equals(item.getString("type"));
            set(item, "color", button ? accent : ink, overwrite);
            set(item, "size", button ? buttonSize : bodySize, overwrite);
        }
    }

    private void applyLayers(JSONArray layers,boolean overwrite) throws JSONException {
        for (int i=0;i<layers.length();i++) {
            JSONObject node=layers.getJSONObject(i);
            if (node.has("symbol")) continue;
            switch (node.getString("type")) {
                case "button": case "materialButton": case "fab":
                    set(node,"background",accent,overwrite);
                    if (accent!=null) set(node,"color",StudioExporter.foreground(accent),overwrite);
                    set(node,"size",buttonSize,overwrite);
                    break;
                case "text": case "input": case "switch": case "checkbox":
                    set(node,"color",ink,overwrite);
                    set(node,"size",bodySize,overwrite);
                    break;
                case "slider": case "progress": set(node,"color",accent,overwrite); break;
                case "card": case "group": applyLayers(node.getJSONArray("children"),overwrite); break;
            }
        }
    }

    private static void set(JSONObject obj, String key, Object value, boolean overwrite) throws JSONException {
        if (value != null && (overwrite || !obj.has(key))) obj.put(key, value);
    }

    String description(boolean v2) {
        StringBuilder out = new StringBuilder();
        if (background != null) out.append("背景 ").append(background).append("  ");
        if (ink != null) out.append("正文 ").append(ink).append("  ");
        if (accent != null) out.append(v2 ? "强调色 " : "按钮文字 ").append(accent).append("  ");
        if (bodySize != null) out.append("正文 ").append(bodySize).append(" sp  ");
        if (buttonSize != null) out.append("按钮 ").append(buttonSize).append(" sp  ");
        if (padding != null) {
            if (v2) out.append("v2 保留原布局，未应用 spacing。");
            else out.append("内边距 ").append(padding).append(" dp");
        }
        if (!skipped.isEmpty()) out.append(" 未应用的键名为 ").append(keys(skipped)).append("。");
        return out.toString().trim();
    }
}
