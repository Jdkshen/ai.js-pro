// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.Context;
import android.os.Binder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static android.system.OsConstants.*;

/** Private, version-pinned ARM64 runtime. The APK's manifest is the only source of trusted hashes. */
final class LitePayload {
    private static final int VERSION = 5, COUNT = 15, LIMIT = 30 << 20;
    private static final String ASSET = "licenses/android-lite/embedded.json";
    private static Manifest manifest;
    private static List<StructStat> verified;

    private LitePayload() {}

    private static final class Manifest {
        final Map<String,String> files = new LinkedHashMap<>();
        final int size;
        final String sha256;
        Manifest(JSONObject json) throws JSONException, IOException {
            check(json.getInt("version") == VERSION, "运行组件版本与宿主不符");
            JSONObject entries = json.getJSONObject("files");
            size = json.optInt("size", 0);
            sha256 = json.optString("sha256", "");
            check(size >= 0 && size <= LIMIT && (sha256.isEmpty() || sha256.matches("[0-9a-f]{64}")), "运行包清单无效");
            check(entries.length() == COUNT, "运行库清单数量无效");
            for (Iterator<String> keys = entries.keys(); keys.hasNext();) {
                String name = keys.next(), hash = entries.getString(name);
                check(name.matches("lib[A-Za-z0-9_+.-]{1,120}\\.so") && hash.matches("[0-9a-f]{64}"),
                        "运行库清单包含非法条目");
                files.put(name, hash);
            }
        }
    }

    private static void check(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }

    private static File directory(Context c) throws IOException, ErrnoException {
        int uid = android.os.Process.myUid();
        check(uid == Binder.getCallingUid() && uid == c.getApplicationInfo().uid, "仅允许应用自身访问运行组件");
        File root = c.getNoBackupFilesDir();
        StructStat stat = Os.lstat(root.getPath());
        check(root.isAbsolute() && S_ISDIR(stat.st_mode) && stat.st_uid == uid,
                "运行组件必须位于应用私有目录");
        if (manifest == null) {
            try (InputStream in = c.getAssets().open(ASSET)) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] block = new byte[4096];
                for (int n; (n = in.read(block)) >= 0;) {
                    check(buf.size() + n <= 65536, "运行组件清单过大");
                    buf.write(block, 0, n);
                }
                manifest = new Manifest(new JSONObject(buf.toString("UTF-8")));
            } catch (JSONException e) { throw new IOException("运行组件清单解析失败", e); }
        }
        return new File(root, "lv" + VERSION);
    }

    static synchronized boolean installed(Context c) {
        try {
            verify(directory(c), false);
            return true;
        } catch (IOException | ErrnoException | SecurityException e) {
            verified = null;
            return false;
        }
    }

    static synchronized File require(Context c) throws IOException {
        try {
            File dir = directory(c);
            verify(dir, true);
            return dir;
        } catch (ErrnoException | SecurityException e) {
            throw new IOException("运行组件未安装、损坏或无执行权限，请检查组件 · " + e.getMessage(), e);
        }
    }

    private static boolean same(StructStat a, StructStat b) {
        return a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_size == b.st_size &&
                a.st_mode == b.st_mode && a.st_nlink == b.st_nlink && a.st_uid == b.st_uid &&
                (Build.VERSION.SDK_INT >= 27
                        ? a.st_mtim.equals(b.st_mtim) && a.st_ctim.equals(b.st_ctim)
                        : a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime);
    }

    private static boolean same(List<StructStat> a, List<StructStat> b) {
        if (a == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!same(a.get(i), b.get(i))) return false;
        return true;
    }

    private static List<StructStat> snapshot(File dir) throws IOException, ErrnoException {
        int uid = android.os.Process.myUid();
        List<StructStat> stats = new ArrayList<>(COUNT + 1);
        StructStat root = Os.lstat(dir.getPath());
        check(S_ISDIR(root.st_mode) && root.st_uid == uid && (root.st_mode & 07777) == 0500, "运行组件目录权限异常");
        stats.add(root);
        String[] names = dir.list();
        check(names != null && names.length == COUNT, "运行组件缺少文件或含额外条目");
        long total = 0;
        for (String name : manifest.files.keySet()) {
            String path = new File(dir, name).getPath();
            StructStat st = Os.lstat(path);
            check(S_ISREG(st.st_mode) && st.st_nlink == 1 && st.st_uid == uid &&
                    (st.st_mode & 07777) == 0500, "运行库不是私有只读可执行文件 · " + name);
            check(st.st_size > 0 && st.st_size <= LIMIT - total, "运行库为空或超出容量限制");
            total += st.st_size;
            stats.add(st);
        }
        return stats;
    }

    private static void verify(File dir, boolean force) throws IOException, ErrnoException {
        List<StructStat> before = snapshot(dir);
        if (!force && same(verified, before)) return;
        verified = null;
        byte[] block = new byte[128 * 1024];
        int index = 1;
        for (Map.Entry<String,String> entry : manifest.files.entrySet()) {
            String path = new File(dir, entry.getKey()).getPath();
            check(Os.access(path, R_OK | X_OK), "系统不允许运行此组件 · " + entry.getKey());
            FileDescriptor fd = Os.open(path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | LiteOs.O_CLOEXEC, 0);
            try {
                StructStat expected = before.get(index++);
                check(same(expected, Os.fstat(fd)), "运行库已变化");
                MessageDigest hash = digest();
                long remaining = expected.st_size;
                for (int n; (n = Os.read(fd, block, 0, block.length)) > 0;) {
                    check((remaining -= n) >= 0, "运行库长度发生变化");
                    hash.update(block, 0, n);
                }
                check(remaining == 0 && entry.getValue().equals(hex(hash.digest())),
                        "运行库 SHA-256 不匹配 · " + entry.getKey());
            } finally { Os.close(fd); }
        }
        check(same(before, snapshot(dir)), "校验期间运行库已被修改");
        verified = before;
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static String hex(byte[] value) {
        StringBuilder s = new StringBuilder(value.length * 2);
        for (byte b : value) s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    private static byte[] archive(ParcelFileDescriptor source) throws IOException {
        check(source != null, "缺少运行组件文件");
        try (ParcelFileDescriptor copy = source.dup();
             DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(copy))) {
            long length = copy.getStatSize();
            if (length < 0) length = manifest.size;
            check(length >= 22 && length <= LIMIT && (manifest.size == 0 || length == manifest.size),
                    "运行组件包容量或长度异常");
            byte[] bytes = new byte[(int)length];
            in.readFully(bytes);
            check(in.read() == -1, "运行组件包存在多余数据");
            copy.checkError();
            if (!manifest.sha256.isEmpty()) check(manifest.sha256.equals(hex(digest().digest(bytes))),
                    "运行组件包 SHA-256 不匹配，请重新下载");
            return bytes;
        }
    }

    // The build produces an ordinary flat ZIP, no ZIP64, comments or data descriptors.
    // ZipInputStream alone does not expose Unix symlinks or verify the central directory.
    private static void validateZip(byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int end = data.length - 22;
        check(end >= 0 && b.getInt(end) == 0x06054b50 && b.getInt(end+4) == 0 &&
                b.getShort(end+8) == COUNT && b.getShort(end+10) == COUNT && b.getShort(end+20) == 0,
                "运行组件 ZIP 尾部或文件数量无效");
        int pos = b.getInt(end+16), start = pos, local = 0;
        check(pos > 0 && pos <= end && b.getInt(end+12) == end-pos, "运行组件 ZIP 目录无效");
        Set<String> seen = new HashSet<>();
        long total = 0;
        for (int i = 0; i < COUNT; i++) {
            check(pos <= end-46 && b.getInt(pos) == 0x02014b50, "运行组件 ZIP 目录损坏");
            int names = b.getShort(pos+28) & 65535;
            int next = pos + 46 + names + (b.getShort(pos+30) & 65535) + (b.getShort(pos+32) & 65535);
            check(next <= end && names > 0 && names <= 128, "运行库名称无效");
            String name = new String(data, pos+46, names, StandardCharsets.US_ASCII);
            check(manifest.files.containsKey(name) && seen.add(name), "未知或重复的运行库 · " + name);
            int attrs = b.getInt(pos+38), type = (attrs >>> 16) & 0170000;
            check((type == 0 || type == 0100000) && (attrs & 0x10) == 0, "运行组件禁止链接和特殊文件");
            int packed = b.getInt(pos+20), expanded = b.getInt(pos+24);
            check(expanded > 0 && (total += expanded) <= LIMIT && packed > 0 && packed <= LIMIT, "运行库容量异常");
            check(local <= start-30 && b.getInt(pos+42) == local && b.getInt(local) == 0x04034b50 &&
                    (b.getShort(pos+8) & ~0x800) == 0 && b.getShort(local+6) == b.getShort(pos+8) &&
                    b.getShort(local+8) == b.getShort(pos+10) && b.getInt(local+14) == b.getInt(pos+16) &&
                    b.getInt(local+18) == packed && b.getInt(local+22) == expanded &&
                    (b.getShort(local+26) & 65535) == names, "运行库 ZIP 条目不一致");
            int body = local + 30 + names + (b.getShort(local+28) & 65535);
            check(body <= start-packed && name.equals(new String(data, local+30, names, StandardCharsets.US_ASCII)),
                    "运行库 ZIP 路径不一致");
            local = body + packed;
            pos = next;
        }
        check(pos == end && local == start, "运行组件包中存在未登记数据");
    }

    private static void extract(byte[] bytes, File stage) throws IOException, ErrnoException {
        validateZip(bytes);
        byte[] block = new byte[128 * 1024];
        long total = 0;
        Set<String> seen = new HashSet<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                String name = entry.getName();
                check(manifest.files.containsKey(name) && seen.add(name), "未知或重复的运行库");
                String path = new File(stage, name).getPath();
                FileDescriptor fd = Os.open(path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | LiteOs.O_CLOEXEC, 0500);
                try {
                    long size = 0;
                    for (int n; (n = in.read(block)) != -1;) {
                        check((total += n) <= LIMIT && (size += n) <= entry.getSize(), "运行库解压超限");
                        int done = 0;
                        while (done < n) {
                            int wrote = Os.write(fd, block, done, n - done);
                            check(wrote > 0, "运行库写入失败");
                            done += wrote;
                        }
                    }
                    check(size == entry.getSize(), "运行库不完整");
                    Os.fchmod(fd, 0500);
                    Os.fsync(fd);
                } finally { Os.close(fd); }
            }
        }
        check(seen.size() == COUNT, "运行组件缺少文件");
        Os.chmod(stage.getPath(), 0500);
        verify(stage, true);
    }

    private static void discard(File dir) {
        try {
            StructStat st = Os.lstat(dir.getPath());
            if (!S_ISDIR(st.st_mode) || st.st_uid != android.os.Process.myUid()) return;
            Os.chmod(dir.getPath(), 0700);
            for (String name : manifest.files.keySet()) new File(dir, name).delete();
            dir.delete();
        } catch (ErrnoException ignored) { /* No file outside our private stage is removed. */ }
    }

    static synchronized void install(Context c, ParcelFileDescriptor source) throws IOException {
        File stage = null;
        try {
            File dir = directory(c);
            byte[] bytes = archive(source);
            File tmp = new File(dir.getParentFile(), ".lv-" + UUID.randomUUID());
            Os.mkdir(tmp.getPath(), 0700);
            stage = tmp;
            extract(bytes, stage);
            File previous = null;
            try {
                StructStat old = Os.lstat(dir.getPath());
                check(S_ISDIR(old.st_mode) && old.st_uid == android.os.Process.myUid(), "拒绝替换非私有运行目录");
                // A valid installation is immutable. Repair only a previously invalid directory.
                if (installed(c)) return;
                previous = new File(dir.getParentFile(), ".lv-old-" + UUID.randomUUID());
                Os.rename(dir.getPath(), previous.getPath());
            } catch (ErrnoException e) { if (e.errno != ENOENT) throw e; }
            try {
                Os.rename(stage.getPath(), dir.getPath());
                stage = null;
            } catch (ErrnoException failure) {
                if (previous != null) Os.rename(previous.getPath(), dir.getPath());
                throw failure;
            }
            verified = null;
            if (previous != null) discard(previous);
        } catch (ErrnoException | SecurityException e) {
            throw new IOException("运行组件写入或执行权限不足 · " + e.getMessage(), e);
        } finally {
            if (stage != null) discard(stage);
        }
    }
}
