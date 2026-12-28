package com.jdkshen.aijspro.ui.editor;

/** A small JS lexer for static module references. Never evaluates an expression. */
public final class StudioProjectImports {
    public interface Visitor {
        /** Null denotes a dynamic or incomplete expression. False stops the scan. */
        boolean visit(String path);
        /** Optional observation of real code tokens, excluding comments and whitespace. */
        default void token(String token) { }
    }

    public static void scan(String text, Visitor visitor) {
        StudioProjectImports lexer = new StudioProjectImports(text);
        String last = "";
        for (String token = lexer.next(); token != null; token = lexer.next()) {
            visitor.token(token);
            boolean load = token.equals("require"), esm = token.equals("import");
            if (!last.equals(".") && (load || esm || token.equals("export"))) {
                int saved = lexer.pos;
                String arg = lexer.next();
                if ((esm || load) && "(".equals(arg)) {
                    String path = literal(lexer.next());
                    String end = lexer.next();
                    if (!")".equals(end) && !(esm && ",".equals(end))) path = null;
                    if (!visitor.visit(path)) return;
                } else if (esm && literal(arg) != null) {
                    if (!visitor.visit(literal(arg))) return;
                } else if ((esm && !".".equals(arg)) ||
                        (token.equals("export") && ("*".equals(arg) || "{".equals(arg)))) {
                    // Static declarations may span lines. Do not scan past a statement.
                    for (int i = 0; arg != null && i < 256 && !";".equals(arg); i++) {
                        if ("from".equals(arg)) {
                            String path = literal(lexer.next());
                            if (path != null && !visitor.visit(path)) return;
                            break;
                        }
                        if ("(".equals(arg) || "=".equals(arg) || "import".equals(arg)) break;
                        arg = lexer.next();
                    }
                }
                lexer.pos = saved;
            }
            last = token;
            lexer.canStartRegex = "return".equals(token) || "throw".equals(token)
                    || token.length() == 1 && "(,=:;!&|?{[".indexOf(token.charAt(0)) >= 0;
        }
    }

    private final String text;
    private int pos;
    private boolean canStartRegex = true;

    private StudioProjectImports(String text) { this.text = text; }

    private String next() {
        while (pos < text.length()) {
            int begin = pos;
            char c = text.charAt(pos++);
            if (Character.isWhitespace(c) || c == '\ufeff') continue;
            if (text.startsWith("//", begin) || begin == 0 && text.startsWith("#!")) {
                while (pos < text.length() && "\r\n\u2028\u2029".indexOf(text.charAt(pos)) < 0) pos++;
                continue;
            }
            if (text.startsWith("/*", begin)) {
                int end = text.indexOf("*/", pos + 1);
                pos = end < 0 ? text.length() : end + 2;
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                while (pos < text.length() && Character.isJavaIdentifierPart(text.charAt(pos))) pos++;
            } else if (c == '"' || c == '\'' || c == 96) {
                while (pos < text.length()) {
                    char part = text.charAt(pos++);
                    if (part == c) return text.substring(begin, pos);
                    if (part == '\\' && pos < text.length()) pos++;
                }
                return null;
            } else if (c == '/' && canStartRegex) {
                boolean bracket = false;
                while (pos < text.length()) {
                    char part = text.charAt(pos++);
                    if (part == '\n' || part == '\r' || part == '/' && !bracket) break;
                    if (part == '[') bracket = true;
                    if (part == ']') bracket = false;
                    if (part == '\\' && pos < text.length()) pos++;
                }
            }
            return text.substring(begin, pos);
        }
        return null;
    }

    public static String literal(String token) {
        if (token == null || token.length() < 2 || "'\"\u0060".indexOf(token.charAt(0)) < 0) return null;
        if (token.charAt(0) == '`' && token.contains("${")) return null;
        String path = token.substring(1, token.length() - 1);
        if (!path.contains("\\")) return path;
        StringBuilder decoded = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '\\') {
                if (++i >= path.length()) return null;
                c = path.charAt(i);
                if ("'\"\\/\u0060".indexOf(c) < 0) return null;
            }
            decoded.append(c);
        }
        return decoded.toString();
    }
}
