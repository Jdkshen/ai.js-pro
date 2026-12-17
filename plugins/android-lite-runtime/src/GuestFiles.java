// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructPollfd;
import android.system.StructStat;
import android.system.StructStatVfs;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static android.system.OsConstants.*;

/** One authenticated guest session. The client never supplies a host or guest directory. */
final class GuestFiles {
    private static final long MAX_BYTES = 512L << 20;
    private static final long RESERVE = 300L << 20;
    private static final String SHARE = "/storage/emulated/0/Download/AIjsPro";
    private static final int READ = O_RDONLY | O_NOFOLLOW | LiteOs.O_CLOEXEC | O_NONBLOCK;
    private static final Pattern BAD_NAME = Pattern.compile(
            "[/\\\\:*?\"<>|\\p{Cc}\\p{Cs}\\u202a-\\u202e\\u2066-\\u2069\\u200e\\u200f\\u061c]");
    private final File instance;
    private final Helper engine;
    private final String id;
    private final long deadline;

    GuestFiles(File instance, Helper engine, boolean install) {
        this.instance = instance;
        this.id = instance.getName();
        this.engine = engine;
        deadline = SystemClock.elapsedRealtime() + (install ? 90000 : 45000);
    }

    void run(Context context, String action, JSONObject args, Bundle extras, Bundle response) throws Exception {
        boolean install = "install_apk".equals(action);
        String name = "files".equals(action) ? null : args.getString("fileName");
        if (name != null && !safeName(name)) throw new IOException("请使用不含路径的有效文件名（最多 180 字节）");
        if (install && !name.toLowerCase(Locale.ROOT).endsWith(".apk")) throw new IOException("仅支持单个 APK");
        try (ParcelFileDescriptor dir = directory(install)) {
            String root = path(dir);
            JSONObject result;
            switch (action) {
                case "files": result = list(root, args); break;
                case "pull": result = pull(root, name, response); break;
                case "push":
                case "install_apk":
                    ParcelFileDescriptor source = extras == null ? null : extras.getParcelable("fd");
                    if (source == null) throw new IOException("未收到源文件");
                    result = upload(context, dir, name, source, install, Boolean.TRUE.equals(args.opt("overwrite")));
                    break;
                default: throw new IOException("不支持的文件操作");
            }
            if (!install) result.put("directory", SHARE);
            response.putString("result", result.toString());
        }
    }

    static boolean safeName(String name) {
        return !name.isEmpty() && !name.startsWith(".") && name.equals(name.trim())
                && !Character.isSpaceChar(name.charAt(0)) && !Character.isSpaceChar(name.charAt(name.length()-1))
                && name.getBytes(StandardCharsets.UTF_8).length <= 180 && !BAD_NAME.matcher(name).find();
    }

    // Walk one segment at a time from private storage. Pin each directory while opening its child.
    // Neither File.getCanonicalPath() followed by open nor NOFOLLOW on just the final file is sufficient.
    private ParcelFileDescriptor directory(boolean install) throws Exception {
        String[] parts = install ? new String[]{"rootless", "data", "local", "tmp"} :
                new String[]{"rootless", "data", "media", "0", "Download", "AIjsPro"};
        return walk(parts, true);
    }

    private ParcelFileDescriptor fixedDirectory(String... parts) throws Exception {
        return walk(parts, false);
    }

    private ParcelFileDescriptor walk(String[] parts, boolean create) throws Exception {
        ParcelFileDescriptor cursor = open(instance.getAbsolutePath(), true);
        try {
            for (int i = 0; i < parts.length; i++) {
                String next = path(cursor) + "/" + parts[i];
                if (create && i >= 2) {
                    try { Os.mkdir(next, 0775); }
                    catch (ErrnoException e) { if (e.errno != EEXIST) throw e; }
                }
                ParcelFileDescriptor parent = cursor;
                cursor = open(next, true);
                parent.close();
            }
            ParcelFileDescriptor last = cursor;
            cursor = null;
            return last;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private static String path(ParcelFileDescriptor fd) { return "/proc/self/fd/" + fd.getFd(); }

    // Exec has its own mount namespace on v5. The guest's bootstrap linker table
    // resides in its private tmpfs backing, not under exec's /linkerconfig.
    private byte[] linkerTable() throws Exception {
        try (ParcelFileDescriptor mounts = fixedDirectory("rootless", "tawcroot", "mnt")) {
            String[] children = new File(path(mounts)).list();
            if (children != null) for (String id : children) {
                if (!id.matches("[0-9]{1,8}")) continue;
                try (ParcelFileDescriptor dir = open(path(mounts) + "/" + id, true)) {
                    String sub = path(dir) + "/bootstrap";
                    if (lookup(sub) == null) continue;
                    try (ParcelFileDescriptor boot = open(sub, true);
                         ParcelFileDescriptor config = open(path(boot) + "/ld.config.txt", false);
                         java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(config)) {
                        byte[] bytes = readSmall(in, 1024 * 1024);
                        if (new String(bytes, StandardCharsets.UTF_8).contains("namespace.com_android_art.")) return bytes;
                    }
                }
            }
        }
        throw new IOException("客体 Android 运行库配置未就绪");
    }

    private static byte[] readSmall(java.io.InputStream in, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int n; (n = in.read(chunk)) != -1;) {
            if (n > limit - out.size()) throw new IOException("客体配置过大");
            out.write(chunk, 0, n);
        }
        if (out.size() < 112) throw new IOException("客体配置不完整");
        return out.toByteArray();
    }

    // Never overwrite an existing file or remove a replacement made by another process.
    private static final class Staged implements AutoCloseable {
        final String target;
        final FileDescriptor fd;

        Staged(ParcelFileDescriptor dir, String name, byte[] bytes) throws Exception {
            target = path(dir) + "/" + name;
            fd = Os.open(target, O_CREAT | O_EXCL | O_NOFOLLOW | LiteOs.O_CLOEXEC | O_RDWR, 0400);
            boolean ready = false;
            try {
                StructStat stamp = Os.fstat(fd);
                for (int at = 0; at < bytes.length;) {
                    int n = Os.write(fd, bytes, at, bytes.length - at);
                    if (n <= 0) throw new IOException("写入语言助手失败");
                    at += n;
                }
                verify(target, stamp, bytes.length);
                ready = true;
            } finally { if (!ready) close(); }
        }

        @Override public void close() throws Exception {
            try {
                StructStat file = Os.fstat(fd), current = lookup(target);
                if (current != null && regular(current) &&
                        current.st_ino == file.st_ino && current.st_dev == file.st_dev)
                    Os.remove(target);
            } finally { Os.close(fd); }
        }
    }

    String runRegion(Context context, String tags, String zone, String oldTags, String oldZone) throws Exception {
        return runSettings(context, "GuestRegionalSettings", "语言同步", tags, zone, oldTags, oldZone);
    }

    String runNetwork(Context context, String dns) throws Exception {
        return runSettings(context, "GuestNetworkSettings", "网络同步", dns);
    }

    private String runSettings(Context context, String helper, String operation, String... values) throws Exception {
        String name = "settings-" + UUID.randomUUID() + ".dex";
        try (ParcelFileDescriptor tmp = directory(true);
             ParcelFileDescriptor linker = fixedDirectory("rootless", "rootfs", "linkerconfig");
             java.io.InputStream dex = context.getAssets().open("android-lite/region/classes.dex");
             Staged tool = new Staged(tmp, name, readSmall(dex, 128 * 1024));
             Staged config = new Staged(linker, "ld.config.txt", linkerTable())) {
            // Helper names are fixed by the two callers. Input fields remain separate arguments.
            String[] cmd = new String[6 + values.length];
            cmd[0] = "/system/bin/sh";
            cmd[1] = "-c";
            cmd[2] = "while read -r op key val; do case \"$key\" in BOOTCLASSPATH|DEX2OATBOOTCLASSPATH) "
                    + "export \"$key=$val\";; esac; done < /data/system/environ/classpath; "
                    + "export CLASSPATH=\"$1\"; shift; exec /system/bin/app_process64 /system/bin \"$@\"";
            cmd[3] = "settings";
            cmd[4] = "/data/local/tmp/" + name;
            cmd[5] = "com.jdkshen.aijspro.guest." + helper;
            System.arraycopy(values, 0, cmd, 6, values.length);
            return command(9000, operation, cmd);
        }
    }

    private static ParcelFileDescriptor open(String path, boolean dir) throws Exception {
        FileDescriptor fd = Os.open(path, READ, 0);
        try {
            StructStat st = Os.fstat(fd);
            if (dir ? !S_ISDIR(st.st_mode) : !regular(st)) throw new IOException("目录或文件类型不安全");
            return ParcelFileDescriptor.dup(fd);
        } finally { Os.close(fd); }
    }

    private static boolean regular(StructStat st) {
        return S_ISREG(st.st_mode) && st.st_nlink == 1 && st.st_uid == Os.geteuid();
    }

    private static StructStat lookup(String path) throws ErrnoException {
        try { return Os.lstat(path); }
        catch (ErrnoException e) { if (e.errno == ENOENT) return null; throw e; }
    }

    private static JSONObject info(String name, StructStat st) throws Exception {
        return new JSONObject().put("fileName", name).put("bytes", st.st_size)
                .put("modifiedAt", st.st_mtime * 1000L);
    }

    private JSONObject list(String root, JSONObject args) throws Exception {
        int offset = args.optInt("offset", 0), limit = args.optInt("limit", 80);
        if (offset < 0 || offset > 20000 || limit < 1 || limit > 200)
            throw new IOException("offset 范围为 0–20000，limit 范围为 1–200");
        ArrayList<String> names = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(new File(root).toPath())) {
            for (Path file : stream) {
                remaining();
                String name = file.getFileName().toString();
                if (!safeName(name)) continue;
                StructStat st = lookup(root + "/" + name);
                if (st == null || !regular(st)) continue;
                if (names.size() >= 20000) throw new IOException("共享目录文件过多，请整理后再试");
                names.add(name);
            }
        }
        Collections.sort(names);
        JSONArray items = new JSONArray();
        for (int i = offset; i < names.size() && i - offset < limit; i++) {
            String name = names.get(i);
            StructStat st = lookup(root + "/" + name);
            if (st == null || !regular(st)) throw new IOException("共享目录已变化，请刷新后重试");
            items.put(info(name, st));
        }
        return new JSONObject().put("files",items).put("offset",offset).put("limit",limit).put("total",names.size());
    }

    private JSONObject pull(String root, String name, Bundle response) throws Exception {
        ParcelFileDescriptor file = open(root + "/" + name, false);
        try {
            StructStat st = Os.fstat(file.getFileDescriptor());
            checkSize(st.st_size);
            JSONObject result = info(name, st);
            response.putParcelable("fd", file);
            file = null; // Ownership passes to the caller through Binder.
            return result;
        } finally {
            if (file != null) file.close();
        }
    }

    private static void checkSize(long bytes) throws IOException {
        if (bytes < 0 || bytes > MAX_BYTES) throw new IOException("单个文件最大 512 MiB");
    }

    private int remaining() throws IOException {
        long left = deadline - SystemClock.elapsedRealtime();
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new IOException("客体文件操作超时或已中断");
        return (int)left;
    }

    private static void ensureSpace(FileDescriptor dest, long bytes) throws Exception {
        StructStatVfs fs = Os.fstatvfs(dest);
        if (fs.f_bavail * fs.f_frsize < RESERVE + bytes) throw new IOException("存储空间不足，需额外保留 300 MiB");
    }

    private long copy(ParcelFileDescriptor source, FileDescriptor dest, boolean install) throws Exception {
        FileDescriptor src = source.getFileDescriptor();
        StructStat stat = Os.fstat(src);
        boolean plain = S_ISREG(stat.st_mode);
        if (!plain && !S_ISFIFO(stat.st_mode) && !S_ISSOCK(stat.st_mode)) throw new IOException("不支持此文件描述符");
        if (plain) checkSize(stat.st_size);
        ensureSpace(dest, plain ? stat.st_size * (install ? 2 : 1) : 0);
        StructPollfd probe = new StructPollfd();
        probe.fd = src;
        probe.events = (short)POLLIN;
        StructPollfd[] wait = {probe};
        byte[] buffer = new byte[128 * 1024];
        long bytes = 0, nextSpaceCheck = 0;
        for (;;) {
            int time = remaining();
            if (!plain) {
                probe.revents = 0;
                if (Os.poll(wait, time) == 0) throw new IOException("等待源文件超时");
                if ((probe.revents & (POLLERR | POLLNVAL)) != 0) throw new IOException("读取源文件管道失败");
            }
            int count = Os.read(src, buffer, 0, buffer.length);
            if (count <= 0) break;
            bytes += count;
            checkSize(bytes);
            if (bytes >= nextSpaceCheck) {
                ensureSpace(dest, (install ? bytes : 0) + count);
                nextSpaceCheck = bytes + (4L << 20);
            }
            for (int sent = 0; sent < count;) {
                int n = Os.write(dest, buffer, sent, count - sent);
                if (n <= 0) throw new IOException("写入客体文件失败");
                sent += n;
            }
        }
        source.checkError();
        if (plain && bytes != stat.st_size) throw new IOException("源文件内容长度发生变化");
        Os.fsync(dest);
        remaining();
        return bytes;
    }

    private static void verify(String tmp, StructStat original, long bytes) throws Exception {
        StructStat now = Os.lstat(tmp);
        if (!regular(now) || now.st_ino != original.st_ino || now.st_dev != original.st_dev || now.st_size != bytes)
            throw new IOException("传输过程中临时文件已变化");
    }

    private static native int renameNoReplace(int dir, byte[] source, byte[] destination);

    private static boolean publishNew(Context context, ParcelFileDescriptor dir, String temp, String name) throws Exception {
        int error = ENOSYS;
        try {
            LiteGpu.loadBridge(context);
            error = renameNoReplace(dir.getFd(), temp.getBytes(StandardCharsets.UTF_8), name.getBytes(StandardCharsets.UTF_8));
        } catch (UnsatisfiedLinkError ignored) { /* CPU-only builds may omit the JNI bridge. */ }
        if (error == 0) return true;
        if (error == EEXIST) throw new IOException("已有同名文件，请确认覆盖");
        if (error != ENOSYS && error != EOPNOTSUPP && error != EINVAL)
            throw new ErrnoException("renameat2", error);
        // No replacement even on a filesystem without renameat2. Fail closed if links are unavailable too.
        try { Os.link(path(dir) + "/" + temp, path(dir) + "/" + name); }
        catch (ErrnoException e) {
            if (e.errno == EEXIST) throw new IOException("已有同名文件，请确认覆盖", e);
            throw new IOException("此环境不支持安全发布新文件 · " + e.getMessage(), e);
        }
        return false;
    }

    private JSONObject upload(Context context, ParcelFileDescriptor dir, String name, ParcelFileDescriptor source,
                              boolean install, boolean overwrite) throws Exception {
        String root = path(dir);
        String target = root + "/" + name;
        if (!install) {
            StructStat old = lookup(target);
            if (old != null && !regular(old)) throw new IOException("目标是链接或非常规文件");
            if (old != null && !overwrite) throw new IOException("已有同名文件，请确认覆盖");
        }
        String leaf = ".aijs-" + UUID.randomUUID() + (install ? ".apk" : ".part");
        String temp = root + "/" + leaf;
        FileDescriptor dest = Os.open(temp, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | LiteOs.O_CLOEXEC, 0600);
        boolean moved = false;
        try {
            StructStat stamp = Os.fstat(dest);
            long bytes = copy(source, dest, install);
            Os.fchmod(dest, install ? 0644 : 0664);
            verify(temp, stamp, bytes);
            if (install) {
                ensureSpace(dest, bytes);
                // PackageManager on the phone is used strictly to parse metadata. Only the guest installs.
                PackageInfo apk = context.getPackageManager().getPackageArchiveInfo(temp, 0);
                if (apk == null || apk.packageName == null || !apk.packageName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*"))
                    throw new IOException("无效或无法解析的独立 APK");
                verify(temp, stamp, bytes);
                return install(apk, leaf, bytes).put("fileName", name).put("bytes", bytes);
            }
            JSONObject result = info(name, Os.fstat(dest));
            if (overwrite) {
                Os.rename(temp, target);
                moved = true;
            } else {
                // Atomic no-clobber publication even if the guest created the target during the transfer.
                moved = publishNew(context, dir, leaf, name);
            }
            return result;
        } finally {
            try { Os.close(dest); }
            finally { if (!moved) new File(temp).delete(); }
        }
    }

    @SuppressWarnings("deprecation")
    private static long versionCode(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) return info.getLongVersionCode();
        return info.versionCode;
    }

    private JSONObject install(PackageInfo apk, String leaf, long bytes) throws Exception {
        int budget = Math.min(60000, remaining() - 12000);
        if (budget < 1000) throw new IOException("传输超时，未开始安装");
        // Stream bytes to the guest package manager. Its shell callback cannot reopen private host paths.
        // Script is constant. The generated basename and size are positional parameters, never shell source.
        String log = command(budget, "安装", "/system/bin/sh", "-c",
                "exec /system/bin/cmd package install -r --user 0 -S \"$1\" < \"$2\"",
                "install-apk", Long.toString(bytes), "/data/local/tmp/" + leaf);
        if (!Pattern.compile("(?m)^Success\\s*$").matcher(log).find())
            throw new IOException("客体安装未确认成功 · " + detail(log));
        try {
            String out = command(Math.min(8000, remaining() - 2500), "核验", "/system/bin/cmd", "package", "list", "packages",
                    "--show-versioncode", "--user", "0", apk.packageName);
            String expected = "package:" + apk.packageName + " versionCode:" + versionCode(apk);
            for (String line : out.split("\n")) {
                if (line.trim().equals(expected)) return new JSONObject().put("installed",true)
                        .put("packageName",apk.packageName).put("versionCode",versionCode(apk))
                        .put("versionName",apk.versionName == null ? "" : apk.versionName);
            }
            throw new IOException("未找到匹配的包名和版本号 · " + detail(out));
        } catch (IOException e) {
            throw new IOException("客体安装已返回成功，但核验失败 · " + e.getMessage(), e);
        }
    }

    private String command(int timeout, String stage, String... args) throws IOException {
        if (timeout <= 0) throw new IOException("客体" + stage + "超时");
        String[] cmd = new String[3 + args.length];
        cmd[0] = "exec"; cmd[1] = id; cmd[2] = Integer.toString(timeout);
        System.arraycopy(args, 0, cmd, 3, args.length);
        String raw = engine.call(cmd);
        int end = raw.indexOf('\n');
        String exit = end < 0 ? raw : raw.substring(0,end).trim();
        String log = end < 0 ? "" : raw.substring(end+1);
        if ("exit=-1".equals(exit)) throw new IOException("客体" + stage + "超时或被中断，结果待核实");
        if (!"exit=0".equals(exit)) throw new IOException("客体" + stage + "失败 " + exit + " · " + detail(log));
        return log;
    }

    private static String detail(String log) {
        StringBuilder first = new StringBuilder();
        for (String row : log.split("\n")) {
            String line = row.trim();
            String lower = line.toLowerCase(Locale.ROOT);
            if (line.isEmpty() || lower.startsWith("warning: linker:") ||
                    (lower.contains("linkerconfig") && (lower.contains("warn") || lower.contains(" w ")))) continue;
            if (first.length() > 0) first.append('\n');
            first.append(line, 0, Math.min(line.length(), Math.max(0, 900-first.length())));
            if (first.length() >= 900) break;
        }
        return first.length() == 0 ? log.substring(0, Math.min(log.length(), 900)).trim() : first.toString();
    }
}
