package com.stardust.autojs.runtime.api;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Private to one runtime: relative requires must see an entire, immutable script generation. */
final class PluginScriptCache implements AutoCloseable {
    interface Assets {
        String[] list(String path) throws IOException;
        InputStream open(String path) throws IOException;
    }

    private final File base;
    private File owner;
    private boolean closed;

    PluginScriptCache(File base) { this.base = base; }

    synchronized File publish(String packageName, String revision, String dir, Assets assets) throws IOException {
        if (closed) throw new IOException("插件运行时已关闭");
        checkSegment(packageName);
        if (dir == null || dir.startsWith("/")) throw new IOException("插件脚本目录无效");
        while (dir.endsWith("/")) dir = dir.substring(0, dir.length() - 1);
        if (!dir.isEmpty()) for (String part : dir.split("/", -1)) checkSegment(part);
        // Canonicalize the Android cache root once so aliases such as /data/data do not
        // look like symbolic links when removing our own child directories.
        if (owner == null) owner = new File(base.getCanonicalFile(), UUID.randomUUID().toString());
        File parent = new File(owner, packageName);
        if (!parent.mkdirs() && !parent.isDirectory()) throw new IOException("无法创建插件脚本缓存：" + parent);
        String key = UUID.nameUUIDFromBytes((revision + "\n" + dir).getBytes(StandardCharsets.UTF_8)).toString();
        File dest = new File(parent, key);
        File main = new File(dest, "index.js");
        if (dest.exists()) {
            requireEntry(main);
            return main;
        }
        File staging = new File(parent, ".stage-" + UUID.randomUUID());
        if (!staging.mkdir()) throw new IOException("无法创建插件临时目录");
        try {
            copy(assets, dir, assets.list(dir), staging, new byte[16384]);
            requireEntry(new File(staging, "index.js"));
            if (!staging.renameTo(dest)) throw new IOException("无法发布插件资源：" + packageName);
            return main;
        } finally {
            if (staging.exists()) deleteTree(staging);
        }
    }

    private static void checkSegment(String name) throws IOException {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(0) >= 0)
            throw new IOException("插件资源路径无效：" + name);
    }

    private static void requireEntry(File file) throws IOException {
        if (!file.isFile() || file.length() == 0) throw new IOException("插件缺少有效的 index.js：" + file);
    }

    private static void copy(Assets assets, String dir, String[] names, File dest, byte[] buffer) throws IOException {
        if (names == null) throw new IOException("无法读取插件资源目录：" + dir);
        for (String name : names) {
            checkSegment(name);
            String path = dir.isEmpty() ? name : dir + "/" + name;
            File output = new File(dest, name);
            String[] nested = assets.list(path);
            if (nested != null && nested.length > 0) {
                if (!output.mkdir()) throw new IOException("无法创建插件子目录：" + output);
                copy(assets, path, nested, output, buffer);
            } else {
                try (InputStream input = assets.open(path); FileOutputStream out = new FileOutputStream(output)) {
                    int count;
                    while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
                }
            }
        }
    }

    private static void deleteTree(File file) {
        try {
            if (file.isDirectory() && file.getCanonicalFile().equals(file.getAbsoluteFile())) {
                File[] children = file.listFiles();
                if (children != null) for (File child : children) deleteTree(child);
            }
        } catch (IOException ignored) { /* Never traverse an unresolved directory. */ }
        file.delete();
    }

    synchronized void clear() {
        if (owner != null) deleteTree(owner);
        owner = null;
    }

    @Override public synchronized void close() {
        closed = true;
        clear();
    }
}
