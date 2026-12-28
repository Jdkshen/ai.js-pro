package com.stardust.autojs.runtime.api;

import com.stardust.autojs.execution.ScriptDisplayKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Parse a small, literal subset of Android commands. No part of the input is ever sent to a shell. */
final class DisplayShellCommand {
    enum Op { TAP, SWIPE, TEXT, KEY, LAUNCH, COMPONENT, PNG }

    final Op op;
    final String value;
    final int[] numbers;

    private DisplayShellCommand(Op op, String value, int... numbers) {
        this.op = op;
        this.value = value;
        this.numbers = numbers;
    }

    static DisplayShellCommand parse(String command, int displayId) {
        if (displayId <= 0) throw new IllegalArgumentException("VD_INVALID_DISPLAY");
        List<String> args = tokens(command);
        String program = args.remove(0);
        if (program.startsWith("/system/bin/")) program = program.substring("/system/bin/".length());
        switch (program) {
            case "input": return input(args, displayId);
            case "am": return launch(args, displayId);
            case "screencap":
                // screencap -d uses a physical display ID. Never map it to a logical display.
                if (args.size() == 2 && "-p".equals(args.get(0))) {
                    String path = args.get(1);
                    if (!path.startsWith("-") && path.toLowerCase(Locale.ROOT).endsWith(".png")) {
                        return new DisplayShellCommand(Op.PNG, path);
                    }
                }
                break;
        }
        throw unsupported();
    }

    private static DisplayShellCommand input(List<String> args, int id) {
        if (!args.isEmpty() && "touchscreen".equals(args.get(0))) args.remove(0);
        if (args.size() >= 2 && "-d".equals(args.get(0))) {
            args.remove(0);
            sameDisplay(args.remove(0), id);
        }
        if (args.isEmpty()) throw unsupported();
        String action = args.remove(0);
        int n = args.size();
        switch (action) {
            case "tap":
                if (n == 2) return new DisplayShellCommand(Op.TAP, null, number(args.get(0)), number(args.get(1)));
                break;
            case "press":
                // Bare 'input press' simulates a trackball, which cannot be safely routed.
                if (n == 2 || n == 3) {
                    int x = number(args.get(0)), y = number(args.get(1));
                    return new DisplayShellCommand(Op.SWIPE, null, x, y, x, y, n == 3 ? millis(args.get(2)) : 500);
                }
                break;
            case "swipe":
                if (n == 4 || n == 5) return new DisplayShellCommand(Op.SWIPE, null,
                        number(args.get(0)), number(args.get(1)), number(args.get(2)), number(args.get(3)),
                        n == 5 ? millis(args.get(4)) : 300);
                break;
            case "text":
                if (n == 1) return new DisplayShellCommand(Op.TEXT, args.get(0).replace("%s", " "));
                break;
            case "keyevent":
                if (n == 1) {
                    ScriptDisplayKey key = ScriptDisplayKey.fromInput(args.get(0));
                    if (key != null) return new DisplayShellCommand(Op.KEY, key.wireName);
                }
                break;
        }
        throw unsupported();
    }

    private static DisplayShellCommand launch(List<String> args, int id) {
        if (args.isEmpty() || !"start".equals(args.remove(0))) throw unsupported();
        boolean hasDisplay = false;
        String target = null;
        String option = "";
        while (!args.isEmpty()) {
            String arg = args.remove(0);
            if ("--display".equals(arg) && !hasDisplay && !args.isEmpty()) {
                sameDisplay(args.remove(0), id);
                hasDisplay = true;
            } else if ("-a".equals(arg) && !args.isEmpty() && "android.intent.action.MAIN".equals(args.get(0))) {
                args.remove(0);
            } else if ("-c".equals(arg) && !args.isEmpty() && "android.intent.category.LAUNCHER".equals(args.get(0))) {
                args.remove(0);
            } else if (target == null && !args.isEmpty() && ("-n".equals(arg) || "-p".equals(arg))) {
                option = arg;
                target = args.remove(0);
            } else if (target == null && !arg.startsWith("-")) {
                target = arg;
            } else throw unsupported();
        }
        if (target == null || target.length() > 512) throw unsupported();
        int slash = target.indexOf('/');
        String pkg = slash < 0 ? target : target.substring(0, slash);
        if (!pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) throw unsupported();
        if (slash < 0 && !"-n".equals(option)) return new DisplayShellCommand(Op.LAUNCH, pkg);
        if (slash > 0 && !"-p".equals(option) && target.substring(slash + 1).matches("\\.?[A-Za-z_][\\w.]*")) {
            return new DisplayShellCommand(Op.COMPONENT, target);
        }
        throw unsupported();
    }

    private static int number(String value) {
        if (!value.matches("[0-9]{1,10}")) throw unsupported();
        try { return Integer.parseInt(value); } catch (NumberFormatException badNumber) { throw unsupported(); }
    }

    private static int millis(String value) {
        int result = number(value);
        if (result > 60000) throw unsupported();
        return result;
    }

    private static void sameDisplay(String value, int id) {
        if (number(value) != id) throw new IllegalArgumentException("VD_DISPLAY_MISMATCH：禁止跨屏操作");
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("VD_SHELL_UNSUPPORTED：虚拟屏仅支持单条 input、am start 启动入口或 screencap -p 文件.png");
    }

    /** Only whole-token quoting (including Node's quoted numeric arguments). No shell expansions. */
    private static List<String> tokens(String command) {
        if (command == null || command.length() > 8192) throw unsupported();
        List<String> result = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean closed = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote == 0 && (c == ' ' || c == '\t')) {
                if (token.length() > 0) {
                    result.add(token.toString());
                    if (result.size() > 12) throw unsupported();
                    token.setLength(0);
                    closed = false;
                }
                continue;
            }
            if (closed || Character.isISOControl(c) || "\\&;|<>$!#*?~(){}[]`".indexOf(c) >= 0) {
                throw unsupported();
            }
            if (c == '\'' || c == '"') {
                if (quote == 0 && token.length() == 0) quote = c;
                else if (quote == c && token.length() > 0) { quote = 0; closed = true; }
                else throw unsupported();
            } else token.append(c);
        }
        if (quote != 0) throw unsupported();
        if (token.length() > 0) result.add(token.toString());
        if (result.isEmpty()) throw unsupported();
        return result;
    }
}
