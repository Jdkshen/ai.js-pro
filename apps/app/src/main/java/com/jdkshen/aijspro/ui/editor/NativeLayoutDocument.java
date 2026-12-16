package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Android resource XML with source ranges. SAX handles namespaces, Unicode and XML entities.
 * Edits splice the original string; no layout inflation, resource execution or serialization.
 */
public final class NativeLayoutDocument {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_NODES = 1024;
    private static final int MAX_DEPTH = 64;
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";
    private static final String TOOLS = "http://schemas.android.com/tools";
    private static final Pattern ID = Pattern.compile("@\\+?(?:[A-Za-z0-9_.]+:)?id/[A-Za-z_][A-Za-z_0-9.]*");

    public final String source;
    public final Node root;
    public final List<Node> nodes;
    private final Map<String, Node> index = new HashMap<>();

    public static final class Node {
        public final String key, tag, text;
        public final Map<String, String> attrs;
        public final List<Node> children;
        public final Node parent;
        private final Element xml;

        private Node(Element xml, Node parent, String path, NativeLayoutDocument doc, Set<String> duplicate,
                     List<Node> flattened) {
            this.xml = xml;
            this.parent = parent;
            String id = xml.id();
            this.key = id == null || duplicate.contains(id) ? path : id;
            this.tag = xml.tag;
            this.text = xml.text.toString();
            this.attrs = Collections.unmodifiableMap(xml.attrs);
            doc.index.put(key, this);
            flattened.add(this);
            List<Node> items = new ArrayList<>(xml.children.size());
            for (int i = 0; i < xml.children.size(); i++)
                items.add(new Node(xml.children.get(i), this, path + "." + i, doc, duplicate, flattened));
            this.children = Collections.unmodifiableList(items);
        }
    }

    private NativeLayoutDocument(String source, List<Element> elements) {
        this.source = source;
        Set<String> seen = new HashSet<>(), duplicate = new HashSet<>();
        for (Element element : elements) {
            String id = element.id();
            if (id != null && !seen.add(id)) duplicate.add(id);
        }
        List<Node> flattened = new ArrayList<>(elements.size());
        root = new Node(elements.get(0), null, "0", this, duplicate, flattened);
        nodes = Collections.unmodifiableList(flattened);
    }

    public Node find(String key) {
        return index.get(key != null && ID.matcher(key).matches() ? key.substring(key.indexOf('/') + 1) : key);
    }

    public static NativeLayoutDocument parse(String source) {
        require(source != null && !source.isEmpty(), "XML 不能为空");
        require(source.length() <= MAX_BYTES && source.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES,
                "XML 不能超过 1 MiB");
        // Complete this pass before creating any parser. DTD and entity declarations never reach SAX,
        // including on Android releases without support for JAXP's disallow-doctype-decl feature.
        List<Element> elements = new Scanner(source).scan();
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(false);
            Reader reader = new Reader(elements);
            String content = source.charAt(0) == '\ufeff' ? source.substring(1) : source;
            factory.newSAXParser().parse(new InputSource(new StringReader(content)), reader);
            require(reader.next == elements.size() && reader.parent == null, "XML 标签不完整");
        } catch (SAXParseException e) {
            throw new IllegalArgumentException("XML 第 " + e.getLineNumber() + " 行，第 " +
                    e.getColumnNumber() + " 列，" + e.getMessage(), e);
        } catch (SAXException | ParserConfigurationException | java.io.IOException e) {
            throw new IllegalArgumentException("XML 解析失败，" + e.getMessage(), e);
        }
        return new NativeLayoutDocument(source, elements);
    }

    private static final class Field {
        final int space, begin, end;
        Field(int space, int begin, int end) {
            this.space = space; // first whitespace before the field
            this.begin = begin; // first char after opening quote
            this.end = end;     // closing quote
        }
    }

    private static final class Element {
        final String tag;
        int insert;
        Element parent;
        final List<Element> children = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        final Map<String, String> attrs = new LinkedHashMap<>();
        final Map<String, Field> fields = new LinkedHashMap<>();
        Map<String, String> namespaces;

        Element(String tag, int insert) { this.tag = tag; this.insert = insert; }
        String id() {
            String id = attrs.get("android:id");
            return id != null && ID.matcher(id).matches() ? id.substring(id.indexOf('/') + 1) : null;
        }
        String qualify(String name) {
            int colon = name.indexOf(':');
            if (colon < 0) return name;
            String uri = namespaces.get(name.substring(0, colon));
            String local = name.substring(colon);
            if (ANDROID.equals(uri)) return "android" + local;
            if (APP.equals(uri)) return "app" + local;
            if (TOOLS.equals(uri)) return "tools" + local;
            return name;
        }
    }

    private static final class Reader extends DefaultHandler {
        private final List<Element> elements;
        private Map<String,String> declarations = new LinkedHashMap<>();
        private Element parent;
        private int next;
        Reader(List<Element> elements) { this.elements = elements; }

        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("布局不允许外部实体");
        }
        @Override public void startPrefixMapping(String prefix, String uri) {
            String expected = namespace(prefix);
            require(expected == null || expected.equals(uri), "保留命名空间 " + prefix + " 绑定错误");
            declarations.put(prefix, uri);
        }
        @Override public void startElement(String uri, String localName, String qName, Attributes attrs) {
            require(next < elements.size(), "XML 标签数量不一致");
            Element el = elements.get(next++);
            el.parent = parent;
            if (parent != null) parent.children.add(el);
            Map<String,String> inherited = parent == null ? Collections.emptyMap() : parent.namespaces;
            if (declarations.isEmpty()) el.namespaces = inherited;
            else {
                el.namespaces = new LinkedHashMap<>(inherited);
                el.namespaces.putAll(declarations);
                require(el.namespaces.size() <= 128, "XML 命名空间过多");
                declarations = new LinkedHashMap<>();
            }
            // Name lookup also works when Android's SAX implementation omits qualified names.
            for (String raw : new ArrayList<>(el.fields.keySet())) {
                int colon = raw.indexOf(':');
                String prefix = colon < 0 ? "" : raw.substring(0, colon);
                String ns = colon < 0 ? "" : "xml".equals(prefix)
                        ? "http://www.w3.org/XML/1998/namespace" : el.namespaces.get(prefix);
                require(ns != null, "未声明命名空间 " + prefix);
                String value = attrs.getValue(ns, raw.substring(colon + 1));
                require(value != null, "无法定位属性 " + raw);
                String name = el.qualify(raw);
                require(!el.attrs.containsKey(name), "重复属性 " + name);
                el.attrs.put(name, value);
                if (!name.equals(raw)) el.fields.put(name, el.fields.remove(raw));
            }
            parent = el;
        }
        @Override public void characters(char[] ch, int start, int length) {
            if (parent != null) parent.text.append(ch, start, length);
        }
        @Override public void endElement(String uri, String localName, String qName) {
            parent = parent.parent;
        }
    }

    /** Retain exact attribute spans without depending on implementation-specific SAX line offsets. */
    private static final class Scanner {
        final String s;
        int pos;
        Scanner(String source) { s = source; }

        List<Element> scan() {
            List<Element> result = new ArrayList<>();
            int depth = 0;
            while ((pos = s.indexOf('<', pos)) >= 0) {
                if (s.startsWith("<!--", pos)) { skip(4, "-->"); continue; }
                if (s.startsWith("<![CDATA[", pos)) { skip(9, "]]>"); continue; }
                if (s.startsWith("<?", pos)) { skip(2, "?>"); continue; }
                require(!s.startsWith("<!", pos), "布局 XML 不支持 DTD 或自定义实体");
                pos++;
                if (take('/')) {
                    name(); spaces();
                    require(take('>') && --depth >= 0, "结束标签错误");
                    continue;
                }
                require(++depth <= MAX_DEPTH && result.size() < MAX_NODES,
                        "XML 最多 64 层、1024 个元素");
                Element e = new Element(name(), pos);
                result.add(e);
                int count = 0;
                while (true) {
                    int space = pos;
                    spaces();
                    if (take('>')) break;
                    if (take('/')) {
                        require(take('>'), "自闭合标签错误");
                        depth--;
                        break;
                    }
                    require(pos > space && ++count <= 128, "属性格式错误或单标签属性超过 128 个");
                    String key = name();
                    spaces(); require(take('='), "属性缺少等号");
                    spaces();
                    require(pos < s.length(), "属性缺少值");
                    char quote = s.charAt(pos++);
                    require(quote == '\'' || quote == '"', "属性值需要引号");
                    int end = s.indexOf(quote, pos);
                    require(end >= 0, "属性引号未闭合");
                    if (!key.equals("xmlns") && !key.startsWith("xmlns:")) {
                        require(e.fields.put(key, new Field(space, pos, end)) == null, "重复属性 " + key);
                    }
                    pos = end + 1;
                    e.insert = pos;
                }
            }
            require(!result.isEmpty() && depth == 0, "XML 标签不完整");
            return result;
        }
        private void skip(int start, String delimiter) {
            int index = s.indexOf(delimiter, pos + start);
            require(index >= 0, "XML 注释或声明未闭合");
            pos = index + delimiter.length();
        }
        private boolean take(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) return false;
            pos++;
            return true;
        }
        private void spaces() {
            while (pos < s.length() && " \t\n\r".indexOf(s.charAt(pos)) >= 0) pos++;
        }
        private String name() {
            int start = pos;
            while (pos < s.length() && " \t\n\r/=>\"'<".indexOf(s.charAt(pos)) < 0) pos++;
            require(pos > start && pos - start <= 512, "XML 名称无效");
            return s.substring(start, pos);
        }
    }

    private static String namespace(String name) {
        if ("android".equals(name)) return ANDROID;
        if ("app".equals(name)) return APP;
        if ("tools".equals(name)) return TOOLS;
        return null;
    }

    private static final Set<String> DESIGN = new HashSet<>();
    static {
        allow("android:", "layout_width layout_height layout_weight layout_gravity gravity orientation weightSum "
                + "width height minWidth maxWidth minHeight maxHeight background backgroundTint foreground "
                + "text textColor textSize textStyle textAppearance textAlignment textDirection textAllCaps "
                + "hint textColorHint fontFamily typeface letterSpacing lineSpacingExtra lineSpacingMultiplier "
                + "maxLines minLines lines singleLine ellipsize includeFontPadding breakStrategy "
                + "visibility alpha elevation rotation translationX translationY scaleX scaleY "
                + "src tint scaleType adjustViewBounds drawableLeft drawableTop drawableRight drawableBottom "
                + "drawableStart drawableEnd drawablePadding drawableTint contentDescription "
                + "divider dividerHeight showDividers dividerPadding clipChildren clipToPadding "
                + "layoutDirection baselineAligned columnCount rowCount layout_column layout_row "
                + "layout_columnSpan layout_rowSpan layout_columnWeight layout_rowWeight "
                + "layout_centerInParent layout_centerHorizontal layout_centerVertical layout_above "
                + "layout_below layout_alignBaseline layout_toLeftOf layout_toRightOf layout_toStartOf layout_toEndOf");
        for (String side : new String[]{"Start","End","Top","Bottom","Left","Right","","Horizontal","Vertical"}) {
            DESIGN.add("android:layout_margin" + side);
            DESIGN.add("android:padding" + side);
            if (!side.isEmpty() && !"Horizontal".equals(side) && !"Vertical".equals(side)) {
                DESIGN.add("android:layout_alignParent" + side);
                DESIGN.add("android:layout_align" + side);
                DESIGN.add("app:layout_goneMargin" + side);
                String axis = "Top".equals(side) || "Bottom".equals(side) ? "Top Bottom" :
                        "Start".equals(side) || "End".equals(side) ? "Start End" : "Left Right";
                for (String to : axis.split(" "))
                    DESIGN.add("app:layout_constraint" + side + "_to" + to + "Of");
            }
        }
        allow("app:", "cornerRadius cardCornerRadius cardElevation cardMaxElevation cardBackgroundColor "
                + "cardUseCompatPadding cardPreventCornerOverlap contentPadding contentPaddingLeft "
                + "contentPaddingRight contentPaddingTop contentPaddingBottom shapeAppearance shapeAppearanceOverlay "
                + "backgroundTint strokeColor strokeWidth rippleColor icon iconGravity iconTint iconPadding "
                + "iconSize srcCompat tint title titleTextColor subtitle subtitleTextColor "
                + "boxBackgroundColor boxStrokeColor boxCornerRadiusTopStart boxCornerRadiusTopEnd "
                + "boxCornerRadiusBottomStart boxCornerRadiusBottomEnd hintTextColor spanCount "
                + "layout_constraintBaseline_toBaselineOf layout_constraintBaseline_toTopOf "
                + "layout_constraintBaseline_toBottomOf layout_constraintHorizontal_bias "
                + "layout_constraintVertical_bias layout_constraintHorizontal_chainStyle "
                + "layout_constraintVertical_chainStyle layout_constraintHorizontal_weight "
                + "layout_constraintVertical_weight layout_constraintDimensionRatio layout_constraintWidth_percent "
                + "layout_constraintHeight_percent layout_constraintWidth_min layout_constraintWidth_max "
                + "layout_constraintHeight_min layout_constraintWidth_default layout_constraintHeight_default "
                + "layout_constraintCircle layout_constraintCircleRadius layout_constraintCircleAngle "
                + "layout_constrainedWidth layout_constrainedHeight layout_constraintGuide_begin "
                + "layout_constraintGuide_end layout_constraintGuide_percent");
        allow("tools:", "text hint visibility src srcCompat listitem itemCount layout_editor_absoluteX layout_editor_absoluteY");
        DESIGN.add("style");
    }

    private static void allow(String prefix, String names) {
        for (String name : names.split(" ")) DESIGN.add(prefix + name);
    }

    private static final class Change {
        final int from, to;
        final String text;
        Change(int from, int to, String text) { this.from = from; this.to = to; this.text = text; }
    }

    /** Validate the entire batch against this exact snapshot before returning the edited text. */
    public String edit(JSONArray edits) {
        require(edits != null && edits.length() > 0 && edits.length() <= 128, "edits 需要 1 至 128 项");
        Map<Node, Map<String, String>> batch = new LinkedHashMap<>();
        int count = 0, length = 0;
        for (int i = 0; i < edits.length(); i++) {
            JSONObject edit = edits.optJSONObject(i);
            String path = "edits[" + i + "]";
            require(edit != null && edit.length() == 2 && edit.opt("id") instanceof String,
                    path + " 仅接受 id 和 attrs");
            Node node = find(edit.optString("id"));
            require(node != null, path + ".id 未找到唯一节点 " + edit.optString("id"));
            JSONObject attrs = edit.optJSONObject("attrs");
            require(attrs != null && attrs.length() > 0, path + ".attrs 需要属性对象");
            Map<String,String> values = batch.get(node);
            if (values == null) batch.put(node, values = new LinkedHashMap<>());
            for (Iterator<String> keys = attrs.keys(); keys.hasNext();) {
                require(++count <= 512, "每批最多修改 512 个属性");
                String key = keys.next();
                require(key.length() <= 128, path + " 属性名过长");
                String field = path + ".attrs." + key;
                require(DESIGN.contains(key), field + " 不支持直接修改，保留 ID、监听器和业务属性");
                require(!values.containsKey(key), field + " 同一属性不能重复修改");
                Object v = attrs.opt(key);
                require(v instanceof String || v == JSONObject.NULL, field + " 需要字符串，删除请传 null");
                String value = v == JSONObject.NULL ? null : (String)v;
                require(!bound(node.attrs.get(key)) && !bound(value), field + " 不可改写或插入数据绑定");
                if (value != null) {
                    length += value.length();
                    require(value.length() <= 16384 && length <= MAX_BYTES, field + " 属性值过长");
                }
                values.put(key, value);
            }
        }
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<Node,Map<String,String>> entry : batch.entrySet())
            collect(entry.getKey().xml, entry.getValue(), changes);
        if (changes.isEmpty()) return source;
        Collections.sort(changes, (a,b) -> Integer.compare(a.from, b.from));
        StringBuilder result = new StringBuilder();
        int p = 0;
        for (Change change : changes) {
            result.append(source, p, change.from).append(change.text);
            p = change.to;
        }
        String after = result.append(source, p, source.length()).toString();
        parse(after);
        return after;
    }

    private static boolean bound(String value) {
        return value != null && (value.contains("@{") || value.contains("@={") || value.contains("${"));
    }

    private void collect(Element e, Map<String,String> values, List<Change> out) {
        StringBuilder insert = new StringBuilder();
        Set<String> added = new HashSet<>();
        for (Map.Entry<String,String> entry : values.entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            Field field = e.fields.get(key);
            if (value == null) {
                if (field != null) out.add(new Change(field.space, field.end + 1, ""));
            } else if (field != null) {
                if (!value.equals(e.attrs.get(key)))
                    out.add(new Change(field.begin, field.end, encode(value, source.charAt(field.end))));
            } else {
                int colon = key.indexOf(':');
                if (colon > 0) {
                    String prefix = key.substring(0, colon), uri = namespace(prefix);
                    if (!uri.equals(e.namespaces.get(prefix))) {
                        String alias = null;
                        for (Map.Entry<String,String> ns : e.namespaces.entrySet())
                            if (!ns.getKey().isEmpty() && uri.equals(ns.getValue())) { alias = ns.getKey(); break; }
                        if (alias != null) key = alias + key.substring(colon);
                        else if (added.add(prefix))
                            insert.append(" xmlns:").append(prefix).append("=\"").append(uri).append('"');
                    }
                }
                insert.append(' ').append(key).append("=\"").append(encode(value, '"')).append('"');
            }
        }
        if (insert.length() != 0) out.add(new Change(e.insert, e.insert, insert.toString()));
    }

    private static String encode(String value, char quote) {
        String escaped = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\t", "&#9;").replace("\r", "&#13;").replace("\n", "&#10;");
        return quote == '"' ? escaped.replace("\"", "&quot;") : escaped.replace("'", "&apos;");
    }

    /** Attribute edits preserve line boundaries. Show only changed lines with bounded context. */
    public static String diff(String before, String after) {
        if (before.equals(after)) return "";
        StringBuilder result = new StringBuilder();
        int left = 0, right = 0, line = 1;
        while (left < before.length() || right < after.length()) {
            int a = before.indexOf('\n', left), b = after.indexOf('\n', right);
            if (a == -1) a = before.length();
            if (b == -1) b = after.length();
            int common = 0;
            while (left + common < a && right + common < b
                    && before.charAt(left + common) == after.charAt(right + common)) common++;
            if (a - left != common || b - right != common || (a < before.length()) != (b < after.length())) {
                int from = Math.max(0, common - 100);
                result.append("@@ ").append(line).append(" @@\n- ");
                snippet(result, before, left + from, a, from > 0);
                result.append("\n+ ");
                snippet(result, after, right + from, b, from > 0);
                result.append('\n');
                if (result.length() >= 7000) { result.append("… 其余差异已省略\n"); break; }
            }
            left = a + 1;
            right = b + 1;
            line++;
        }
        return result.toString();
    }

    private static void snippet(StringBuilder out, String text, int begin, int end, boolean skipped) {
        if (skipped) out.append('…');
        if (begin < end) {
            if (Character.isLowSurrogate(text.charAt(begin))) begin--;
            int to = Math.min(end, begin + 480);
            if (Character.isHighSurrogate(text.charAt(to - 1))) to--;
            out.append(text, begin, to);
            if (to < end) out.append('…');
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}
