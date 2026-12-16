package com.stardust.autojs.engine.module;

import androidx.annotation.Keep;
import java.io.File;
import java.io.IOException;

/**
 * Recover the spelling of relative project imports on case-sensitive storage.
 * Never rewrite files, manufacture aliases, or search above the entry directory.
 */
@Keep
public final class ProjectModulePath {
    private ProjectModulePath() {}

    static String match(String name, String[] names) {
        if (names == null) return null;
        String found = null;
        boolean ambiguous = false;
        for (String item : names) {
            if (item.equals(name)) return item;
            if (item.equalsIgnoreCase(name)) {
                if (found != null) ambiguous = true;
                found = item;
            }
        }
        if (ambiguous) throw new IllegalArgumentException(
                "模块路径大小写不明确，存在多个同名项，请使用实际名称：" + name);
        return found;
    }

    // Windows canonical paths retain junctions/symlinks. Use the physical
    // path there. Android canonical files already resolve symbolic links.
    @android.annotation.SuppressLint("NewApi")
    private static File real(File file) throws IOException {
        if (File.separatorChar == '\\') return file.toPath().toRealPath().toFile();
        return file.getCanonicalFile();
    }

    private static boolean inside(File root, File path) {
        return path.equals(root) || path.getPath().startsWith(root.getPath() + File.separator);
    }

    // Called by jvm-npm.js after its standard file and directory lookups miss.
    public static String resolve(String projectRoot, String parentDir, String id) {
        return resolve(projectRoot, parentDir, id, false);
    }

    static String resolve(String projectRoot, String parentDir, String id, boolean nativeJs) {
        if (projectRoot == null || parentDir == null || id == null ||
                !(id.startsWith("./") || id.startsWith("../")) || id.indexOf('\0') >= 0 ||
                id.indexOf('?') >= 0 || id.indexOf('#') >= 0 || id.indexOf('%') >= 0) return null;
        try {
            File root = real(new File(projectRoot));
            File parent = real(new File(parentDir));
            if (root.getParent() == null || !inside(root, parent)) return null;
            File target = new File(parent, id).getCanonicalFile();
            if (!inside(root, target) || root.equals(target)) return null;
            String name = target.getName();
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            boolean explicitJs = lower.endsWith(".js");
            boolean explicitJson = lower.endsWith(".json");
            if (nativeJs && explicitJson) return null;
            String[] candidates = explicitJs || explicitJson ? new String[]{name}
                    : nativeJs ? new String[]{name + ".js"} : new String[]{name + ".js", name + ".json"};
            // An exact file does not require listing a directory. Keep Rhino's
            // original treatment of extensionless files and unusual suffixes.
            for (String candidate : candidates) {
                String path = regular(root, new File(target.getParentFile(), candidate));
                if (path != null) return path;
            }
            if (target.isFile()) return null;
            String[] parts = target.getPath().substring(root.getPath().length() + 1)
                    .split(File.separatorChar == '/' ? "/" : "\\\\");
            File dir = root;
            for (int i = 0; i < parts.length - 1; i++) {
                File next = new File(dir, parts[i]);
                if (!next.exists()) {
                    String actual = match(parts[i], dir.list());
                    if (actual == null) return null;
                    next = new File(dir, actual);
                }
                dir = real(next);
                if (!inside(root, dir) || !dir.isDirectory()) return null;
            }
            String[] entries = dir.list();
            for (String candidate : candidates) {
                String actual = match(candidate, entries);
                if (actual == null) continue;
                String path = regular(root, new File(dir, actual));
                if (path != null) return path;
            }
            if (explicitJs || explicitJson) return null;
            String sub = match(name, entries);
            if (sub == null) return null;
            File folder = real(new File(dir, sub));
            if (!inside(root, folder) || !folder.isDirectory() || new File(folder,"package.json").exists()) return null;
            String index = match("index.js", folder.list());
            return index == null ? null : regular(root, new File(folder,index));
        } catch (IOException | SecurityException ignored) {
            return null;
        }
    }

    private static String regular(File root, File file) throws IOException {
        if (!file.isFile()) return null;
        File real = real(file);
        return inside(root, real) ? real.getPath() : null;
    }
}
