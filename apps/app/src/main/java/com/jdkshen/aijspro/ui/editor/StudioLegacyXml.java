package com.jdkshen.aijspro.ui.editor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.jdkshen.aijspro.ui.editor.StudioLegacyLiteral.require;

/** Reads tag positions without resolving external entities, loading views or running bindings. */
final class StudioLegacyXml {
    static final class Field {
        final int key, begin, end;
        final String value;
        Field(int key, int begin, int end, String value) {
            this.key = key;
            this.begin = begin;
            this.end = end;
            this.value = value;
        }
    }

    static final class Tag {
        final String name;
        final int insert;
        final Map<String, Field> attrs = new HashMap<>();
        int content, end, start;
        Tag parent;
        Field body;

        Tag(String name, int insert) { this.name = name; this.insert = insert; }

        Field get(String... names) {
            Field found = null;
            for (String name : names) {
                Field field = attrs.get(name);
                if (field == null) continue;
                if (found != null) return new Field(-1, -1, -1, null); // Ambiguous aliases.
                found = field;
            }
            return found;
        }
    }

    private final String xml;
    private int p;

    StudioLegacyXml(String xml) { this.xml = xml; }

    List<Tag> read(StudioLegacyLiteral literal) {
        List<Tag> tags = new ArrayList<>();
        ArrayDeque<Tag> stack = new ArrayDeque<>();
        spaces();
        do {
            require(p < xml.length() && xml.charAt(p) == '<');
            if (xml.startsWith("<!--", p)) {
                int end = xml.indexOf("-->", p + 4);
                require(end >= 0);
                p = end + 3;
            } else if (xml.startsWith("</", p)) {
                require(!stack.isEmpty());
                Tag tag = stack.pop();
                String body = xml.substring(tag.content, p);
                if (!body.trim().isEmpty() && body.indexOf('<') < 0) {
                    tag.body = new Field(-1, tag.content, p, literal(body));
                }
                p += 2;
                require(name().equals(tag.name));
                spaces();
                require(take('>'));
                tag.end = p;
            } else {
                require(stack.size() < 64 && tags.size() < 1024);
                int start = p++;
                Tag tag = new Tag(name(), p);
                tag.start = start;
                tag.parent = stack.peek();
                tags.add(tag);
                while (true) {
                    spaces();
                    if (take('/')) { require(take('>')); tag.end = p; break; }
                    if (take('>')) {
                        stack.push(tag);
                        tag.content = p;
                        break;
                    }
                    require(tag.attrs.size() < 128);
                    int key = p;
                    String attr = name();
                    if (attr.startsWith("android:")) attr = attr.substring(8);
                    require(!tag.attrs.containsKey(attr));
                    spaces();
                    require(take('='));
                    spaces();
                    require(p < xml.length());
                    char quote = xml.charAt(p++);
                    if (quote == '{') {
                        // e.g. <img src={preview}/> is retained verbatim, never evaluated.
                        int end = xml.indexOf('}', p);
                        require(end >= p && xml.substring(p, end).matches("[A-Za-z0-9_.$ ]+"));
                        tag.attrs.put(attr, new Field(key, p, end, null));
                        p = end + 1;
                    } else {
                        require(quote == '"' || quote == '\'');
                        int end = xml.indexOf(quote, p);
                        require(end >= p);
                        tag.attrs.put(attr, new Field(key, p, end, literal(xml.substring(p, end))));
                        p = end + 1;
                    }
                }
            }
            if (stack.isEmpty() && !tags.isEmpty()) break;
            int next = xml.indexOf('<', p);
            require(next >= 0);
            p = next;
        } while (true);
        require(literal.complete(p));
        return tags;
    }

    private void spaces() {
        while (p < xml.length() && Character.isWhitespace(xml.charAt(p))) p++;
    }

    private boolean take(char c) {
        if (p >= xml.length() || xml.charAt(p) != c) return false;
        p++;
        return true;
    }

    private String name() {
        int start = p;
        while (p < xml.length()) {
            char ch = xml.charAt(p);
            if (!Character.isLetterOrDigit(ch) && "_.$:-".indexOf(ch) < 0) break;
            p++;
        }
        require(p > start);
        return xml.substring(start, p);
    }

    private static final Pattern ENTITY = Pattern.compile("&(amp|lt|gt|apos|quot|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});");

    private static String literal(String raw) {
        if (raw.length() > 8192) return null;
        Matcher m = ENTITY.matcher(raw);
        StringBuilder result = new StringBuilder();
        int tail = 0;
        while (m.find()) {
            if (raw.substring(tail, m.start()).indexOf('&') >= 0) return null;
            result.append(raw, tail, m.start());
            String e = m.group(1);
            switch (e) {
                case "amp": result.append('&'); break;
                case "lt": result.append('<'); break;
                case "gt": result.append('>'); break;
                case "apos": result.append('\''); break;
                case "quot": result.append('"'); break;
                default:
                    int cp = e.startsWith("#x") ? Integer.parseInt(e.substring(2), 16)
                            : Integer.parseInt(e.substring(1));
                    if (!Character.isValidCodePoint(cp)) return null;
                    result.appendCodePoint(cp);
            }
            tail = m.end();
        }
        if (raw.indexOf('&', tail) >= 0) return null;
        String value = result.append(raw.substring(tail)).toString();
        return dynamic(value) ? null : value;
    }

    static boolean dynamic(String s) {
        String trimmed = s.trim();
        return trimmed.startsWith("@string/") || trimmed.startsWith("@android:string/")
                || trimmed.startsWith("?") || s.indexOf('{') >= 0 || s.indexOf('}') >= 0;
    }
}
