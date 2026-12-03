package com.stardust.autojs.components;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 文件形态组件的<b>落盘</b>：把下载到的 zip 安全解压到 App 私有目录。
 *
 * <p>task-148（PoC）：只用 {@code java.util.zip} + {@code java.io}（不碰 Android API），因此
 * 「解压 / 防穿越 / 限额」这段逻辑可以在 JVM 上离线跑用例（见 tools/fixtures/file-component/README.md）。
 *
 * <p>为什么不用 {@code PackageManager} / {@code pm install}：组件装在 App 私有目录里，
 * 不进系统「应用列表」，不需要包名、签名、安装广播；代价是拿不到任何系统托管能力
 * （Activity/Provider/权限申请都不行 —— 那三条硬约束写在 docs/plans 的方案里）。
 *
 * <p>安全：所有 entry 名先做 {@code ..} / 绝对路径 / 子目录逃逸检查，再按 <b>canonical path</b>
 * 复核必须落在目标目录内（双保险）；同时对条目数/单条目/总量设上限，避免恶意 zip 打满磁盘。
 */
public final class ComponentArchive {

    public static final int MAX_ENTRIES = 4096;
    public static final long MAX_ENTRY_BYTES = 128L * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 512L * 1024 * 1024;

    /** 解压失败：{@link #entry} 点名是哪个条目出的问题。 */
    public static final class ArchiveException extends IllegalStateException {
        public final String code;
        public final String entry;

        public ArchiveException(String code, String entry, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.entry = entry;
        }

        public ArchiveException(String code, String entry, String message) {
            this(code, entry, message, null);
        }
    }

    private ComponentArchive() { }

    /** 只读取出 zip 里的某个条目（用于「先验清单、再落盘」：清单不合法就一个字节都不写）。 */
    public static byte[] readZipEntry(File zipFile, String entryName, int maxBytes) {
        if (zipFile == null || !zipFile.isFile()) {
            throw new ArchiveException("ARCHIVE_NOT_FOUND", entryName,
                    "组件包不存在：" + (zipFile == null ? "null" : zipFile.getAbsolutePath()));
        }
        ZipFile zip = null;
        try {
            zip = new ZipFile(zipFile);
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                throw new ArchiveException("ARCHIVE_ENTRY_MISSING", entryName,
                        "组件包里没有 " + entryName + "：" + zipFile.getAbsolutePath());
            }
            InputStream in = zip.getInputStream(entry);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int total = 0;
                int read;
                while ((read = in.read(buffer)) > 0) {
                    ComponentCancellation.check();
                    total += read;
                    if (total > maxBytes) {
                        throw new ArchiveException("ARCHIVE_ENTRY_TOO_LARGE", entryName,
                                "组件包条目过大：" + entryName + " > " + maxBytes + " bytes");
                    }
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            } finally {
                closeQuietly(in);
            }
        } catch (IOException error) {
            throw new ArchiveException("ARCHIVE_READ_FAILED", entryName,
                    "读组件包失败：" + zipFile.getAbsolutePath() + " : " + error, error);
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (IOException ignored) { }
            }
        }
    }

    /** 解压到 targetDir（会先建目录；targetDir 必须为空目录或不存在，由调用方保证「不覆盖运行中版本」）。 */
    public static int extract(File zipFile, File targetDir) {
        if (zipFile == null || !zipFile.isFile()) {
            throw new ArchiveException("ARCHIVE_NOT_FOUND", "",
                    "组件包不存在：" + (zipFile == null ? "null" : zipFile.getAbsolutePath()));
        }
        if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
            throw new ArchiveException("ARCHIVE_TARGET_FAILED", "",
                    "创建组件目录失败：" + targetDir.getAbsolutePath());
        }
        String basePath;
        try {
            basePath = targetDir.getCanonicalPath() + File.separator;
        } catch (IOException error) {
            throw new ArchiveException("ARCHIVE_TARGET_FAILED", "",
                    "解析组件目录 canonical path 失败：" + targetDir.getAbsolutePath(), error);
        }
        int files = 0;
        long total = 0;
        ZipFile zip = null;
        try {
            zip = new ZipFile(zipFile);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ComponentCancellation.check();
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                if (files >= MAX_ENTRIES) {
                    throw new ArchiveException("ARCHIVE_TOO_MANY_ENTRIES", name,
                            "组件包条目数超过上限 " + MAX_ENTRIES);
                }
                if (entry.getSize() > MAX_ENTRY_BYTES) {
                    throw new ArchiveException("ARCHIVE_ENTRY_TOO_LARGE", name,
                            "组件包条目过大：" + name + " size=" + entry.getSize());
                }
                if (name.indexOf("..") >= 0 || name.startsWith("/") || name.indexOf('\\') >= 0) {
                    throw new ArchiveException("ARCHIVE_UNSAFE_ENTRY", name,
                            "组件包条目名不安全（含 .. / 绝对路径 / 反斜杠）：" + name);
                }
                File target = new File(targetDir, name);
                String targetPath = target.getCanonicalPath();
                if (!targetPath.startsWith(basePath)) {
                    throw new ArchiveException("ARCHIVE_UNSAFE_ENTRY", name,
                            "组件包条目越出目标目录：" + name + " -> " + targetPath);
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new ArchiveException("ARCHIVE_TARGET_FAILED", name,
                            "创建条目父目录失败：" + parent.getAbsolutePath());
                }
                InputStream in = zip.getInputStream(entry);
                FileOutputStream out = new FileOutputStream(target);
                try {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        ComponentCancellation.check();
                        total += read;
                        if (total > MAX_TOTAL_BYTES) {
                            throw new ArchiveException("ARCHIVE_TOO_LARGE", name,
                                    "组件包解压总量超过上限 " + MAX_TOTAL_BYTES + " bytes");
                        }
                        out.write(buffer, 0, read);
                    }
                } finally {
                    closeQuietly(in);
                    closeQuietly(out);
                }
                files++;
            }
        } catch (IOException error) {
            throw new ArchiveException("ARCHIVE_READ_FAILED", "", "解压组件包失败：" + zipFile.getAbsolutePath() + " : " + error, error);
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (IOException ignored) { }
            }
        }
        return files;
    }

    /** 写一个小文本文件（用于 {@code active} 标记 / READY 摘要）；纯 java.io。 */
    public static void writeText(File file, String text) {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            parent.mkdirs();
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            out.write(text.getBytes(Charset.forName("UTF-8")));
        } catch (IOException error) {
            throw new ArchiveException("ARCHIVE_WRITE_FAILED", file.getName(),
                    "写文件失败：" + file.getAbsolutePath() + " : " + error, error);
        } finally {
            closeQuietly(out);
        }
    }

    public static String readText(File file) throws IOException {
        return new String(readFile(file, 64 * 1024), Charset.forName("UTF-8"));
    }

    public static byte[] readFile(File file, int maxBytes) throws IOException {
        if (!file.isFile()) {
            throw new IOException("文件不存在：" + file.getAbsolutePath());
        }
        if (file.length() > maxBytes) {
            throw new IOException("文件过大（" + file.length() + " > " + maxBytes + "）：" + file.getAbsolutePath());
        }
        FileInputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(64, file.length()));
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } finally {
            closeQuietly(in);
        }
    }

    static boolean deleteRecursively(File file) {
        if (file == null) {
            return true;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        return file.delete() || !file.exists();
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try { closeable.close(); } catch (IOException ignored) { }
        }
    }
}
