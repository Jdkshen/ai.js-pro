package com.jdkshen.aijspro.ui.terminal;

import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only explain completed commands. Never edit, replay or reroute them. */
final class TerminalGrantHint {
    private static final Pattern SECURE_SETTINGS = Pattern.compile(
            "(adb[ \\t]+shell[ \\t]+)?pm[ \\t]+(grant|revoke)[ \\t]+(?:--user[ \\t]+(current|[0-9]+)[ \\t]+)?"
                    + "([\\w.]+|包名)[ \\t]+android\\.permission\\.WRITE_SECURE_SETTINGS");

    private TerminalGrantHint() {}

    static String afterSuccess(String command, String pkg, boolean hasOutput, int appUser,
                               Supplier<Boolean> granted) {
        Matcher match = SECURE_SETTINGS.matcher(command.trim());
        // adb shell may target another device. checkSelfPermission only covers our local profile.
        if (!match.matches() || match.group(1) != null || !pkg.equals(match.group(4))) {
            return hasOutput ? "" : "[命令执行完成，退出码 0，无输出]";
        }
        String user = match.group(3);
        if (user != null && !"current".equals(user) && !Integer.toString(appUser).equals(user)) {
            return "[退出码 0，目标用户 " + user + "，未核验该用户的 WRITE_SECURE_SETTINGS 权限]";
        }
        Boolean allowed = granted.get();
        String state = allowed == null ? "无法核验" : allowed ? "已授权" : "未授权";
        String mismatch = allowed != null && allowed != "grant".equals(match.group(2))
                ? "，与命令预期不符" : "";
        return "[退出码 0，本应用（用户 " + appUser + "）WRITE_SECURE_SETTINGS " + state + mismatch + "]";
    }

    static String afterFailure(String command, String pkg, boolean appUid, Supplier<Boolean> declared) {
        Matcher match = SECURE_SETTINGS.matcher(command.trim());
        if (!match.matches() || !"grant".equals(match.group(2))) return "";
        String target = match.group(4);
        if ("包名".equals(target)) return "请把“包名”换成目标应用的包名。本应用为 " + pkg + "。";
        if (!pkg.equals(target)) return "";
        if (Boolean.FALSE.equals(declared.get())) {
            return "当前安装包未声明 WRITE_SECURE_SETTINGS。请先安装支持手动授权的开发版。";
        }
        if (match.group(1) != null || appUid) {
            String route = appUid ? "请在终端上方选择内置 ADB 或已授权的外部 Shizuku。" : "";
            return match.group(1) == null ? route : route + "手机终端请去掉电脑端的 adb shell 前缀，直接输入 pm grant 命令。";
        }
        return "请用 id -u 确认执行身份，并查看上方系统错误。仅声明权限不会自动获得授权。";
    }
}
