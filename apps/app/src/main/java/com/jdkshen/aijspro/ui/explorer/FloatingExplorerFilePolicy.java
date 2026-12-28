package com.jdkshen.aijspro.ui.explorer;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/** Floating browser counterpart of flutter-ui/lib/workspace_models.dart. No disk access. */
final class FloatingExplorerFilePolicy {
    private static final Pattern EDITABLE = Pattern.compile(
            ".*\\.(c|h|cpp|hpp|cc|css|html|htm|vue|java|js|mjs|json|kt|lua|md|markdown|py|sh|ts|xml|txt|ignore|gitignore|tsx|jsx|yaml|yml|gradle|properties|toml|ini|cfg|log|csv)$",
            Pattern.CASE_INSENSITIVE);

    enum Icon { FOLDER, PROJECT, CODE, JSON, WEB, TERMINAL, TOUCH, IMAGE, AUDIO, VIDEO, ARCHIVE, APK, BINARY, DOCUMENT }

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean editable(String name) { return EDITABLE.matcher(name).matches(); }

    static boolean runnable(String name) { return oneOf(extension(name), "js", "mjs", "auto", "xml"); }

    /** A project resolves its own entry point. Other directories and recordings have no UI engine. */
    static boolean hostable(String name, boolean directory, boolean project) {
        return directory ? project : oneOf(extension(name), "js", "mjs");
    }

    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024d);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1024d / 1024d);
    }

    static String description(boolean directory, boolean project, long bytes) {
        if (directory) return project ? "项目" : "文件夹";
        return size(bytes);
    }

    static DateFormat modifiedDateFormat(Locale locale) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", locale);
    }

    static String modifiedDate(long timeMillis, DateFormat formatter) {
        return timeMillis > 0 ? formatter.format(new Date(timeMillis)) : "";
    }

    static Icon icon(String name, boolean directory, boolean project) {
        if (directory) return project ? Icon.PROJECT : Icon.FOLDER;
        String ext = extension(name);
        if (oneOf(ext, "js", "mjs", "ts", "tsx", "jsx", "java", "kt", "py", "lua", "vue")) return Icon.CODE;
        if (ext.equals("json")) return Icon.JSON;
        if (oneOf(ext, "xml", "html", "css")) return Icon.WEB;
        if (oneOf(ext, "c", "cc", "cpp", "h", "hpp", "sh")) return Icon.TERMINAL;
        if (ext.equals("auto")) return Icon.TOUCH;
        if (oneOf(ext, "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp")) return Icon.IMAGE;
        if (oneOf(ext, "mp3", "flac", "wav", "ogg", "aac", "m4a")) return Icon.AUDIO;
        if (oneOf(ext, "mp4", "mkv", "webm", "avi", "mov")) return Icon.VIDEO;
        if (oneOf(ext, "zip", "7z", "rar", "gz", "tar")) return Icon.ARCHIVE;
        if (ext.equals("apk")) return Icon.APK;
        if (oneOf(ext, "so", "dex", "jar", "class", "bin")) return Icon.BINARY;
        return Icon.DOCUMENT;
    }

    private static boolean oneOf(String value, String... candidates) {
        for (String candidate : candidates) if (candidate.equals(value)) return true;
        return false;
    }

    private FloatingExplorerFilePolicy() { }
}
