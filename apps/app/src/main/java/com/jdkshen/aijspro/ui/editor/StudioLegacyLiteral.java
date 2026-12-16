package com.jdkshen.aijspro.ui.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Narrow, non-executing reader for inline layout literals. Each decoded XML segment retains
 * its original source range, including escapes. Never evaluate expressions to recover XML.
 */
final class StudioLegacyLiteral {
    private static final Pattern CALL = Pattern.compile(
            "(?:\\$?ui\\s*\\.\\s*(?:layout|inflate|setContentView)\\s*\\()"
            + "|(?:\\$?floaty\\s*\\.\\s*(?:window|rawWindow)\\s*\\()"
            + "|(?:module\\s*\\.\\s*exports\\s*=)|(?:export\\s+default\\b)"
            + "|(?:(?:module\\s*\\.\\s*)?exports\\s*\\.\\s*[a-zA-Z_$][a-zA-Z0-9_$]*\\s*=)"
            + "|(?:get\\s+layoutXml\\s*\\(\\s*\\)\\s*\\{\\s*return\\b)"
            + "|(?:layoutXml\\s*[:=])");
    private static final Pattern DECLARE = Pattern.compile(
            "(?:var|let|const)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*=\\s*");
    private static final int LIMIT = 512 * 1024;

    final String source;
    final String xml;
    private final List<Part> parts;
    final int start;
    private final int after;
    String call;
    int line;

    private StudioLegacyLiteral(String source, int start, int after, List<Part> parts, String xml) {
        this.source = source;
        this.start = start;
        this.after = after;
        this.parts = parts;
        this.xml = xml;
    }

    interface Visitor {
        boolean accept(StudioLegacyLiteral literal, List<StudioLegacyXml.Tag> tags);
    }

    // Advance past the complete XML span, including strings, so a text/attribute can never
    // masquerade as a second JS call. Keep the source-relative offsets for safe later edits.
    static void scan(String source, Visitor visitor) {
        if (source == null || source.length() > LIMIT) return;
        Matcher matcher = CALL.matcher(source);
        int count = 0, line = 1, lineCursor = 0;
        for (int i = 0; i < source.length();) {
            int next = skip(source, i);
            if (next != i) { i = next; continue; }
            char c = source.charAt(i);
            if (c == 96) {
                i = skipTemplate(source, i, 0);
            } else if (quote(c) || (c == '/' && regexStart(source,i))) {
                i = skipQuoted(source, i, c);
            } else if (Character.isJavaIdentifierStart(c)) {
                try {
                    boolean call = (i == 0 || source.charAt(i - 1) != '.')
                            && matcher.region(i, source.length()).lookingAt();
                    Matcher declaration = null;
                    if (!call && (c == 'v' || c == 'l' || c == 'c')) {
                        Matcher m = DECLARE.matcher(source).region(i,source.length());
                        // layoutXml is itself an established Node.js entry point.
                        if (m.lookingAt() && !"layoutXml".equals(m.group(1))) declaration = m;
                    }
                    if (call || declaration != null) {
                        int begin = skip(source, call ? matcher.end() : declaration.end());
                        if (begin >= source.length()) return;
                        char opener = source.charAt(begin);
                        if (opener == '<' || quote(opener) || opener == '[') {
                            StudioLegacyLiteral layout = opener == '<'
                                    ? new StudioLegacyLiteral(source,begin,-1,null,source.substring(begin))
                                    : strings(source,begin);
                            if (!layout.xml.trim().startsWith("<")) {
                                i = layout.after;
                                continue;
                            }
                            List<StudioLegacyXml.Tag> tags = new StudioLegacyXml(layout.xml).read(layout);
                            int length = tags.get(0).end;
                            // Do not retain a copy of the entire rest of the module for each raw layout.
                            if (opener == '<') layout = new StudioLegacyLiteral(
                                    source,begin,-1,null,layout.xml.substring(0,length));
                            i = opener == '<' ? begin + length : layout.after;
                            if (declaration != null && !consumes(source,i,declaration.group(1),matcher)) continue;
                            int pos = matcher.start();
                            while (lineCursor < pos) {
                                char ch = source.charAt(lineCursor++);
                                if (ch == '\n' || (ch == '\r' && !at(source,lineCursor,'\n'))) line++;
                            }
                            layout.line = line;
                            String op = matcher.group();
                            if (op.startsWith("module") || op.startsWith("exports"))
                                layout.call = op.replaceAll("[\\s=]", "");
                            else if (op.startsWith("export")) layout.call = "export default";
                            else layout.call = op.endsWith("(") ? op.replaceAll("[\\s(]", "") : "layoutXml";
                            if (!visitor.accept(layout,tags) || ++count >= 64) return;
                            continue;
                        }
                    }
                } catch (IllegalArgumentException unsupported) {
                    // Incomplete or computed UI calls must not hide later independent layouts.
                }
                do { i++; } while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i)));
            } else i++;
        }
    }

    // A named literal immediately followed by its consumer is safe to edit. Do not trace
    // assignments across JS statements, scope changes, substitutions or function calls.
    private static boolean consumes(String source,int end,String name,Matcher call) {
        int pos=skip(source,end);
        if (at(source,pos,';')) pos=skip(source,pos+1);
        else if (source.indexOf('\n',end)<0 || source.indexOf('\n',end)>=pos) return false;
        if (!call.region(pos,source.length()).lookingAt() || !call.group().endsWith("(")) return false;
        pos=skip(source,call.end());
        if (!source.startsWith(name,pos)) return false;
        pos=skip(source,pos+name.length());
        return at(source,pos,')')||at(source,pos,',');
    }

    boolean complete(int end) {
        if (parts != null && !xml.substring(end).trim().isEmpty()) return false;
        int pos = parts == null ? start + end : after;
        int next = skip(source, pos);
        return next == source.length() || "),;}".indexOf(source.charAt(next)) >= 0
                || (source.substring(pos,next).contains("\n") && CALL.matcher(source).region(next,source.length()).lookingAt());
    }

    static final class Edit {
        final int begin, end;
        final String value;
        Edit(int begin, int end, String value) {
            this.begin = begin;
            this.end = end;
            this.value = value;
        }
    }

    Edit edit(int begin, int end, String escapedXml) {
        if (parts == null) return new Edit(start + begin, start + end, escapedXml);
        for (Part part : parts) {
            if (begin < part.base || end > part.base + part.value.length()) continue;
            String delimiter = String.valueOf(part.quote);
            String encoded = escapedXml.replace("\\", "\\\\").replace(delimiter, "\\" + delimiter);
            return new Edit(part.offsets[begin - part.base], part.offsets[end - part.base], encoded);
        }
        throw new IllegalArgumentException("属性跨越多个字符串，请改用独立设计");
    }

    private static StudioLegacyLiteral strings(String source, int begin) {
        List<Part> parts = new ArrayList<>();
        boolean array = source.charAt(begin) == '[';
        int p = array ? skip(source, begin + 1) : begin;
        while (parts.size() < 512) {
            Part part = new Part(source, p);
            parts.add(part);
            p = skip(source, part.after);
            if (!at(source, p, array ? ',' : '+')) break;
            p = skip(source, p + 1);
            if (array && at(source, p, ']')) break;
        }
        String separator = "";
        if (array) {
            require(at(source, p, ']'));
            p = skip(source, p + 1);
            require(source.startsWith(".join", p));
            p = skip(source, p + 5);
            require(at(source, p, '('));
            Part delimiter = new Part(source, skip(source, p + 1));
            separator = delimiter.value;
            require(separator.length() <= 8 && separator.trim().isEmpty());
            p = skip(source, delimiter.after);
            require(at(source, p, ')'));
            p++;
        }
        StringBuilder xml = new StringBuilder();
        for (Part part : parts) {
            if (xml.length() > 0) xml.append(separator);
            part.base = xml.length();
            xml.append(part.value);
        }
        return new StudioLegacyLiteral(source, begin, array ? p : parts.get(parts.size()-1).after, parts, xml.toString());
    }

    private static final class Part {
        final char quote;
        final String value;
        final int[] offsets;
        final int after;
        int base;

        Part(String source, int start) {
            require(start < source.length() && quote(source.charAt(start)));
            quote = source.charAt(start);
            int end = skipQuoted(source, start, quote);
            require(end > start + 1 && source.charAt(end - 1) == quote);
            offsets = new int[end - start];
            StringBuilder text = new StringBuilder();
            for (int i = start + 1; i < end - 1;) {
                offsets[text.length()] = i;
                char c = source.charAt(i++);
                if (c == '\\') {
                    require(i < end - 1);
                    c = source.charAt(i++);
                    if (c == 'n') c = '\n';
                    else if (c == 'r') c = '\r';
                    else if (c == 't') c = '\t';
                    else if (c == 'x' || c == 'u') {
                        int n = c == 'x' ? 2 : 4;
                        require(i + n <= end - 1);
                        c = (char) Integer.parseInt(source.substring(i, i + n), 16);
                        i += n;
                    } else require(quote(c) || c == '\\' || c == '/');
                }
                text.append(c);
            }
            offsets[text.length()] = end - 1;
            after = end;
            value = text.toString();
        }
    }

    private static boolean at(String s, int p, char c) {
        return p < s.length() && s.charAt(p) == c;
    }

    static boolean quote(char c) {
        return c == '\'' || c == '"' || c == 96;
    }

    private static boolean regexStart(String source, int slash) {
        int p=slash-1;
        while (p>=0 && Character.isWhitespace(source.charAt(p))) p--;
        if (p<0) return true;
        char prev=source.charAt(p);
        if (quote(prev) || prev==')' || prev==']') return false;
        if (!Character.isJavaIdentifierPart(prev)) return true;
        int end=p+1;
        while (p>=0 && Character.isJavaIdentifierPart(source.charAt(p))) p--;
        return source.substring(p+1,end).matches("return|throw|case|await|yield|void|typeof|delete|in|of");
    }

    // Skip an unrelated template as JS, never evaluate substitutions (including nested ones).
    private static int skipTemplate(String source,int start,int depth) {
        if (depth>24) return source.length();
        int braces=0;
        for (int i=start+1;i<source.length();) {
            char c=source.charAt(i);
            if (braces==0) {
                if (c==96) return i+1;
                if (c=='\\') { i+=2; continue; }
                if (c=='$' && at(source,i+1,'{')) { braces++; i+=2; continue; }
            } else {
                int next=skip(source,i);
                if (next!=i) { i=next; continue; }
                if (c==96) { i=skipTemplate(source,i,depth+1); continue; }
                if (quote(c)) { i=skipQuoted(source,i,c); continue; }
                if (c=='{') braces++;
                if (c=='}') braces--;
            }
            i++;
        }
        return source.length();
    }

    static int skipQuoted(String s, int p, char delimiter) {
        boolean regexClass = false;
        for (int i = p + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') { i++; continue; }
            if (delimiter == '/') {
                if (c == '[') regexClass = true;
                if (c == ']') regexClass = false;
                if (c == '\n' || c == '\r') return i;
            }
            if (delimiter == 96 && c == '$' && at(s, i + 1, '{')) {
                throw new IllegalArgumentException("动态模板");
            }
            if (c == delimiter && !regexClass) return i + 1;
        }
        return s.length();
    }

    private static int skip(String s, int p) {
        while (p < s.length()) {
            if (Character.isWhitespace(s.charAt(p)) || s.charAt(p) == '\ufeff') p++;
            else if (s.startsWith("//", p)) {
                int nl = s.indexOf('\n', p + 2);
                p = nl < 0 ? s.length() : nl + 1;
            } else if (s.startsWith("/*", p)) {
                int close = s.indexOf("*/", p + 2);
                p = close < 0 ? s.length() : close + 2;
            } else break;
        }
        return p;
    }

    static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("无法静态解析该布局");
    }
}
