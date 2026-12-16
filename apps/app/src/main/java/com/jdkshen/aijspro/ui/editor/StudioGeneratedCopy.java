package com.jdkshen.aijspro.ui.editor;

import android.content.Context;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Patch exporter-owned regions and fingerprinted legacy binders. Never evaluate JavaScript. */
final class StudioGeneratedCopy {
    private StudioGeneratedCopy() {}

    static boolean customized(Context context, String source, JSONObject document, String engine) {
        try {
            return !pristine(source, reference(context, source, document, engine));
        } catch (Exception unknown) {
            return true; // A future template or damaged panel must not silently lose its code.
        }
    }

    static String rewrite(Context context, String source, JSONObject edited, String engine) throws Exception {
        String data = StudioFiles.sourceData("original.js", source);
        if (data == null) throw new IllegalArgumentException("原脚本没有工作室源稿");
        JSONObject before = StudioDocument.parseAny(data);
        return merge(source, before, edited, reference(context, source, before, engine),
                StudioExporter.generate(context, edited, engine));
    }

    // dev-1744 and earlier emitted white ink on every v2 button. Accept only a
    // fully regenerated old layout, with the same literal checks as a new one.
    private static String reference(Context context, String source, JSONObject doc, String engine)
            throws Exception {
        String current = StudioExporter.generate(context, doc, engine);
        if (doc.optInt("version") != 2) return current;
        Parts script = new Parts(source);
        try {
            script.verify(new Parts(current));
            return current;
        } catch (IllegalArgumentException mismatch) {
            String column = withPriorPanel(source, current,
                    StudioV2Exporter.priorColumnPanel(doc, "node".equals(engine)));
            if (column != null) return column;
            String repeat = priorRepeatReference(source, doc, engine, current);
            if (repeat != null) return repeat;
            Binder previous = script.previousBinder();
            if (previous != null) {
                boolean legacyHidden = previous == Binder.PRE_INPUT;
                String legacy = StudioExporter.generate(context, doc, engine, false, legacyHidden, true);
                try {
                    script.verify(new Parts(legacy));
                    return legacy;
                } catch (IllegalArgumentException oldContrast) {
                    return StudioExporter.generate(context, doc, engine, true, legacyHidden, true);
                }
            }
            return StudioExporter.generate(context, doc, engine, true);
        }
    }

    static String priorRepeatReference(String source, JSONObject doc, String engine, String current) throws Exception {
        return withPriorPanel(source, current, StudioV2Exporter.priorRepeatPanel(doc, "node".equals(engine)));
    }

    private static String withPriorPanel(String source, String current, String panel) throws Exception {
        if (panel == null) return null;
        Parts template = new Parts(current);
        String legacy = current.substring(0, template.begin) + lines(panel, template.eol)
                + current.substring(template.after);
        try {
            new Parts(source).verify(new Parts(legacy));
            return legacy;
        } catch (IllegalArgumentException mismatch) {
            return null;
        }
    }

    // Reference scripts are regenerated from the validated metadata, never from executable source.
    static boolean pristine(String source, String original) throws Exception {
        Parts script = new Parts(source), expected = new Parts(original);
        script.verify(expected);
        return script.upgradeBinder(expected).standard(expected);
    }

    static String merge(String source, JSONObject before, JSONObject edited,
                        String original, String replacement) throws Exception {
        Parts script = new Parts(source), expected = new Parts(original), next = new Parts(replacement);
        script.verify(expected);
        require(script.directive.equals(next.directive));
        script = script.upgradeBinder(next);
        source = script.text;
        if (script.marker.equals(StudioFiles.MARKER_V2) &&
                !lines(script.binder(), "\n").equals(lines(next.binder(), "\n"))) {
            // A customized binder may already support these features. Keep its existing
            // contract, but never silently introduce a new requirement it might ignore.
            Set<String> existing = new HashSet<>(), required = new HashSet<>();
            binderFeatures(before.optJSONArray("pages"), false, existing);
            binderFeatures(edited.optJSONArray("pages"), false, required);
            if (!existing.containsAll(required)) throw incompatible();
        }
        boolean custom = !script.standard(expected);
        if (custom) protectBindings(before, edited);
        String tail = source.substring(script.after);
        if (!expected.marker.equals(next.marker)) {
            if (!expected.marker.equals(StudioFiles.MARKER) || !next.marker.equals(StudioFiles.MARKER_V2))
                throw new IllegalArgumentException("保留业务代码时不支持降级源稿");
            // Upgrading changes the whole renderer. Replace it only if it is still the original
            // one and no appended logic depends on the old renderer's private names.
            String template = lines(original.substring(expected.after), script.eol);
            if (!tail.startsWith(template)) throw incompatible();
            String extension = tail.substring(template.length());
            if (PRIVATE_NAMES.matcher(extension).find() || extension.contains("\\u")) throw incompatible();
            String runtime = lines(replacement.substring(next.after), script.eol);
            if (!extension.isEmpty() && !runtime.endsWith("\n")) runtime += script.eol;
            tail = runtime + extension;
        }
        return source.substring(0, script.markerStart)
                + replacement.substring(next.markerStart, next.markerEnd)
                + source.substring(script.markerEnd, script.begin)
                + lines(replacement.substring(next.begin, next.after), script.eol)
                + tail;
    }

    private static void binderFeatures(JSONArray nodes, boolean hidden, Set<String> result) {
        if (nodes == null) return;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            String type = node.optString("type"), id = node.optString("id");
            boolean invisible = hidden || node.optBoolean("hidden");
            if ("input".equals(type) && node.has("value")) result.add("value:" + id);
            if (node.has("action")) {
                if (invisible) result.add("hidden:" + id);
                if (node.optBoolean("scroll")) result.add("scroll:" + id);
                if (!type.matches("button|materialButton|fab")) result.add("action:" + id);
            }
            binderFeatures(node.optJSONArray("children"), invisible, result);
        }
    }

    private static final Pattern PRIVATE_NAMES = Pattern.compile("\\b(panel|StudioPanel|StudioPages|bindStudio)\\b");

    private static IllegalArgumentException incompatible() {
        return new IllegalArgumentException("旧版运行模板已修改或被业务代码引用。请保留旧版编辑，或另存独立设计");
    }

    private static void protectBindings(JSONObject before, JSONObject edited) {
        Map<String, String> old = bindings(before), now = bindings(edited);
        for (Map.Entry<String, String> entry : old.entrySet()) {
            if (!entry.getValue().equals(now.get(entry.getKey()))) {
                throw new IllegalArgumentException("原脚本含自定义代码，请保留控件 ID 和类型：" + entry.getKey());
            }
        }
    }

    private static Map<String, String> bindings(JSONObject document) {
        Map<String, String> map = new HashMap<>();
        if (document.has("pages")) collect(document.optJSONArray("pages"), map);
        else collect(document.optJSONObject("root").optJSONArray("children"), map);
        return map;
    }

    private static void collect(JSONArray array, Map<String, String> map) {
        if (array == null) return;
        for (int i = 0; i < array.length(); i++) {
            JSONObject node = array.optJSONObject(i);
            map.put(node.optString("id"), node.optString("type", "page"));
            collect(node.optJSONArray("children"), map);
        }
    }

    private static String lines(String text, String eol) {
        return text.replace("\r\n", "\n").replace("\n", eol);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("原脚本的引擎、panel 数据或布局 XML 与工作室源稿不一致，无法安全替换");
    }

    private enum Binder { PRE_INPUT, PRE_SCROLL }

    private static final class Parts {
        final String text, directive, eol, marker, data, xml;
        final int markerStart, markerEnd, begin, after;

        Parts(String text) {
            this.text = text;
            markerStart = text.indexOf('\n') + 1;
            int newline = text.indexOf('\n', markerStart);
            require(markerStart > 0 && newline > markerStart);
            directive = text.substring(0, markerStart).replace("\uFEFF", "").trim();
            eol = text.charAt(newline - 1) == '\r' ? "\r\n" : "\n";
            markerEnd = newline + 1 - eol.length();
            marker = text.startsWith(StudioFiles.MARKER_V2, markerStart)
                    ? StudioFiles.MARKER_V2 : StudioFiles.MARKER;
            require(text.startsWith(marker, markerStart));
            int pos = spaces(newline + 1);
            // Anchor at the header, not at another declaration in a string or a later function.
            while (text.startsWith("//", pos)) {
                int end = text.indexOf('\n', pos);
                require(end != -1);
                pos = spaces(end + 1);
            }
            begin = pos;
            int start = assignment(pos, "var panel");
            int end = semicolon(start);
            data = text.substring(start, end);
            start = assignment(spaces(end + 1), "panel.xml");
            after = semicolon(start) + 1;
            xml = text.substring(start, after - 1);
        }

        private int spaces(int pos) {
            while (pos < text.length() && " \t\r\n".indexOf(text.charAt(pos)) >= 0) pos++;
            return pos;
        }

        private int assignment(int pos, String name) {
            require(text.startsWith(name, pos));
            pos = spaces(pos + name.length());
            require(text.startsWith("=", pos));
            return spaces(pos + 1);
        }

        private int semicolon(int pos) {
            boolean quoted = false;
            for (int i = pos; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted && c == '\\') i++;
                else if (c == '"') quoted = !quoted;
                else if (!quoted && c == ';') return i;
            }
            throw new IllegalArgumentException("工作室布局数据不完整");
        }

        void verify(Parts expected) {
            require(directive.equals(expected.directive) && marker.equals(expected.marker));
            checkLiteral(data, expected.data);
            checkLiteral(xml, expected.xml);
        }

        // Only the byte-for-byte shipped binder can be replaced. Preserve everything after it,
        // including appended business code, blank lines and the original line endings.
        private String binder() {
            int start = after + 2 * eol.length();
            if (!marker.equals(StudioFiles.MARKER_V2) ||
                    !text.startsWith(eol + eol + "// 仅绑定本地数据。", after)) return "";
            int end = text.indexOf(eol + "}" + eol, start);
            return end < 0 ? "" : text.substring(start, end + eol.length() + 1);
        }

        Binder previousBinder() throws Exception {
            String js = lines(binder(), "\n");
            if (js.length() != 1858 && js.length() != 2000) return null;
            String sha = new BigInteger(1, MessageDigest.getInstance("SHA-256")
                    .digest(js.getBytes(StandardCharsets.UTF_8))).toString(16);
            if ("7e8b4c1abe111b162f821b09ac3da0bb31e6dbd781c201804a7ec15963683083".equals(sha))
                return Binder.PRE_INPUT;
            if ("5b85fa89977e65e5abc052bb1fdd993de45e974b03085b414afff81b84325901".equals(sha))
                return Binder.PRE_SCROLL;
            return null;
        }

        Parts upgradeBinder(Parts expected) throws Exception {
            if (previousBinder() == null || expected.binder().isEmpty()) return this;
            int start = after + 2 * eol.length();
            return new Parts(text.substring(0, start) + lines(expected.binder(), eol)
                    + text.substring(start + binder().length()));
        }

        boolean standard(Parts expected) {
            return lines(text.substring(markerEnd, begin), "\n")
                    .equals(lines(expected.text.substring(expected.markerEnd, expected.begin), "\n"))
                    && lines(text.substring(after), "\n").trim()
                    .equals(lines(expected.text.substring(expected.after), "\n").trim());
        }
    }

    // Android and JVM JSONObject serialize keys and slash escapes differently. Compare strictly
    // against the generated shape, rejecting comments, duplicate keys and JavaScript expressions.
    private static void checkLiteral(String input, String generated) {
        if (input.equals(generated)) return;
        try (JsonReader reader = new JsonReader(new StringReader(input))) {
            check(reader, new JSONTokener(generated).nextValue());
            require(reader.peek() == JsonToken.END_DOCUMENT);
        } catch (Exception invalid) {
            throw new IllegalArgumentException("布局数据已手工修改，不能在保留原脚本时覆盖，请核对 panel 与 panel.xml", invalid);
        }
    }

    private static void check(JsonReader reader, Object expected) throws Exception {
        if (expected instanceof JSONObject) {
            JSONObject obj = (JSONObject) expected;
            Set<String> seen = new HashSet<>();
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                require(seen.add(key) && obj.has(key));
                check(reader, obj.get(key));
            }
            reader.endObject();
            require(seen.size() == obj.length());
        } else if (expected instanceof JSONArray) {
            JSONArray list = (JSONArray) expected;
            reader.beginArray();
            for (int i = 0; i < list.length(); i++) check(reader, list.get(i));
            reader.endArray();
        } else {
            require(reader.peek() == JsonToken.STRING && reader.nextString().equals(expected));
        }
    }
}
