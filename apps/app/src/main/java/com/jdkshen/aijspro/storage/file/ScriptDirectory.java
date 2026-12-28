package com.jdkshen.aijspro.storage.file;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Shared path rules for settings and legacy relative script-directory preferences. */
public final class ScriptDirectory {
    private ScriptDirectory() { }

    public static File resolve(String value, File externalRoot) throws IOException {
        if (value == null || value.trim().isEmpty()) throw new IOException("脚本目录不能为空");
        String path = value.trim();
        if (path.indexOf('\0') >= 0 || path.contains("://"))
            throw new IOException("请填写本机目录路径，不能使用文件链接");
        File directory = new File(path);
        return (directory.isAbsolute() ? directory : new File(externalRoot, path)).getCanonicalFile();
    }

    public static File prepare(String value, File externalRoot, File samples) throws IOException {
        File directory = resolve(value, externalRoot);
        if (samples != null && within(directory, samples.getCanonicalFile()))
            throw new IOException("内置示例目录不能作为我的脚本目录");
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建脚本目录，请检查存储权限和路径");
        if (!directory.isDirectory()) throw new IOException("选择的路径是文件，请填写目录");
        if (!directory.canRead() || !directory.canWrite()) throw new IOException("脚本目录没有读写权限");
        return directory;
    }

    /** Dedicated working directory only. Never follow a link into another private folder. */
    public static File privateRootPath(File filesDir) throws IOException {
        return new File(filesDir.getCanonicalFile(), "scripts");
    }

    public static File privateRoot(File filesDir) throws IOException {
        File root = privateRootPath(filesDir);
        if (!root.equals(root.getCanonicalFile()))
            throw new IOException("应用专属目录不能是链接");
        return root;
    }

    /** Use the saved absolute path only. A disconnected volume must not be replaced by an empty folder. */
    public static File restoreRoot(String saved, File privateRoot, File samples) throws IOException {
        if (saved == null || !new File(saved).isAbsolute())
            throw new IOException("没有可恢复的原目录");
        File root = new File(saved).getCanonicalFile();
        if (!root.getPath().equals(saved) || within(root, privateRoot) || within(root, samples)
                || !root.isDirectory() || !root.canRead() || !root.canWrite())
            throw new IOException("原目录无法读写，请先授权或在「更改目录」中重新选择");
        return root;
    }

    /** Only the scripts root can be created by listing. Samples must work without shared storage. */
    public static void ensureListDirectory(File directory, File scripts) throws IOException {
        if (directory.equals(scripts) && !directory.exists()
                && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建脚本目录，请检查存储权限或换用应用专属目录");
        if (!directory.isDirectory())
            throw new IOException("目录已经不存在，请返回上一级");
    }

    private static boolean within(File directory, File root) {
        String base = root.getPath();
        return directory.equals(root) || directory.getPath().startsWith(
                base.endsWith(File.separator) ? base : base + File.separator);
    }

    /** Directory picker only. Browsing never changes the configured scripts root. */
    public static final class Listing {
        public final File directory, base;
        public final List<String> folders = new ArrayList<>();
        public boolean truncated;

        private Listing(File directory, File base) {
            this.directory = directory;
            this.base = base;
        }
    }

    public static Listing browse(String value, File externalRoot, File scripts, File samples,
                                 boolean showHidden, String newFolder, int limit) throws IOException {
        File storage = externalRoot.getCanonicalFile();
        File directory = value.isEmpty() ? storage : resolve(value, storage);
        File base = within(directory, storage) ? storage : scripts.getCanonicalFile();
        File excluded = samples.getCanonicalFile();
        if (!within(directory, base) || within(directory, excluded))
            throw new IOException("请选择内部存储或脚本目录中的文件夹");
        if (!directory.isDirectory()) throw new IOException("文件夹不存在或无法访问");
        if (newFolder != null) {
            if (newFolder.trim().isEmpty() || newFolder.equals(".") || newFolder.equals("..")
                    || newFolder.indexOf('/') >= 0 || newFolder.indexOf('\\') >= 0
                    || newFolder.indexOf('\0') >= 0)
                throw new IOException("文件夹名无效");
            File child = new File(directory, newFolder);
            if (child.equals(excluded) || !child.mkdir())
                throw new IOException("无法新建文件夹，请检查同名文件和写入权限");
            directory = child;
        }
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("无法读取文件夹，请检查存储权限");
        Listing result = new Listing(directory, base);
        for (File child : children) {
            if ((!showHidden && child.getName().startsWith(".")) || !child.isDirectory() || child.equals(excluded))
                continue;
            if (result.folders.size() >= limit) {
                result.truncated = true;
                break;
            }
            result.folders.add(child.getName());
        }
        result.folders.sort(String.CASE_INSENSITIVE_ORDER);
        return result;
    }

    /** Old preferences used /脚本/ as an external-storage-relative suffix. */
    public static File resolvePreference(String value, File externalRoot, boolean absolute) throws IOException {
        File resolved = resolve(value, externalRoot);
        if (absolute) return resolved;
        String external = externalRoot.getCanonicalPath();
        if (resolved.getPath().equals(external) || resolved.getPath().startsWith(external + File.separator))
            return resolved;
        String legacy = value.trim();
        while (legacy.startsWith("/") || legacy.startsWith("\\")) legacy = legacy.substring(1);
        return resolve(legacy.isEmpty() ? "." : legacy, externalRoot);
    }
}
