// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.zip.*;

final class Rom {
    private static final long SYSTEM_SIZE = 1633239040L, VENDOR_SIZE = 235610112L;
    static final long TOTAL = SYSTEM_SIZE + VENDOR_SIZE;
    static final String SYSTEM = "890bb709c06c68e95f7d35809996f3142bac67db741fc824b5f8617b0f5c13dd";
    static final String VENDOR = "629befa189a36fc82d35723efcc00b01e01cfee08e9f3d09872c063855863ad1";
    volatile long done;

    // A stale import from a crashed process is never ours to reuse or delete. Only a
    // completed directory gets a name visible to LiteProvider.valid()/installed().
    private static final class Staging implements Closeable {
        final Path target, dir;
        private final StructStat owner;
        private boolean committed;

        Staging(File base, String name) throws IOException {
            Path root = base.toPath();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("实例根目录无效");
            target = root.resolve(name);
            checkAbsent();
            dir = Files.createTempDirectory(root, ".new-");
            owner = attributes();
        }

        private StructStat attributes() throws IOException {
            try { return Os.lstat(dir.toString()); }
            catch (ErrnoException e) { throw new IOException("无法检查临时目录", e); }
        }

        private void checkOwner() throws IOException {
            StructStat current = attributes();
            if (!OsConstants.S_ISDIR(current.st_mode)
                    || owner.st_dev != current.st_dev || owner.st_ino != current.st_ino)
                throw new IOException("临时目录已变化，保留现场");
        }

        private void checkAbsent() throws IOException {
            if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("镜像或实例已存在，保留原目录");
        }

        void commit() throws IOException {
            // Both entry points are private to the LiteProvider process. Serialize
            // the final recheck as ATOMIC_MOVE alone can replace an empty directory.
            synchronized (Staging.class) {
                checkOwner();
                checkAbsent();
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("提交已中断");
                Files.move(dir, target, StandardCopyOption.ATOMIC_MOVE);
                committed = true;
            }
        }

        @Override public void close() throws IOException {
            if (committed) return;
            checkOwner();
            Files.deleteIfExists(dir.resolve("system.img"));
            Files.deleteIfExists(dir.resolve("vendor.img"));
            Files.delete(dir);
        }
    }

    static void createInstance(File base, String id) throws IOException {
        if (!id.matches("i[0-9a-f]{8}")) throw new IOException("实例编号无效");
        try (Staging stage = new Staging(base, id)) {
            Path rom = base.toPath().resolve("rom");
            if (!Files.isDirectory(rom, LinkOption.NOFOLLOW_LINKS)) throw new IOException("镜像目录无效");
            for (String name : new String[]{"system.img", "vendor.img"}) {
                Path image = rom.resolve(name);
                if (!Files.isRegularFile(image, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(image) != (name.equals("system.img") ? SYSTEM_SIZE : VENDOR_SIZE))
                    throw new IOException(name + " 缺失或大小错误");
                Files.createSymbolicLink(stage.dir.resolve(name), Paths.get("..", "rom", name));
            }
            stage.commit();
        }
    }

    private static void verifyManifest(ZipInputStream in, byte[] buffer) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int n; (n = in.read(buffer)) != -1;) {
            if (data.size() + n > 65536) throw new IOException("镜像清单过大");
            data.write(buffer, 0, n);
        }
        JSONObject manifest = new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
        JSONArray abis = manifest.getJSONArray("supportedAbis");
        JSONObject hashes = manifest.getJSONObject("sha256");
        if (!"waydroid".equals(manifest.getString("kind")) || manifest.getInt("apiLevel") != 33
                || !"13".equals(manifest.getString("androidVersion"))
                || abis.length() != 1 || !"arm64-v8a".equals(abis.getString(0))
                || !SYSTEM.equals(hashes.getString("system.img")) || !VENDOR.equals(hashes.getString("vendor.img")))
            throw new IOException("镜像清单与内置 Android 13 ARM64 不匹配");
    }

    File install(ParcelFileDescriptor descriptor, File base) throws Exception {
        return install(new ParcelFileDescriptor.AutoCloseInputStream(descriptor), base);
    }

    File install(InputStream source, File base) throws Exception {
        done = 0;
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(source, 262144));
             Staging stage = new Staging(base, "rom")) {
            if (base.getUsableSpace() < TOTAL + 3500000000L) throw new IOException("需要约 5.4 GB 空闲空间");
            int mask = 0;
            byte[] buffer = new byte[262144];
            for (ZipEntry e; (e = in.getNextEntry()) != null;) {
                String name = e.getName();
                int bit;
                long size;
                switch (name) {
                    case "system.img": bit = 1; size = SYSTEM_SIZE; break;
                    case "vendor.img": bit = 2; size = VENDOR_SIZE; break;
                    case "manifest.json": bit = 4; size = 65536L; break;
                    default: throw new IOException("非官方镜像文件");
                }
                if ((mask & bit) != 0) throw new IOException("镜像内文件重复");
                mask |= bit;
                if (bit == 4) { verifyManifest(in, buffer); continue; }
                Path target = stage.dir.resolve(name);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (FileChannel fd = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    OutputStream out = Channels.newOutputStream(fd);
                    for (int n; (n = in.read(buffer)) != -1;) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("镜像导入已中断");
                        if ((size -= n) < 0) throw new IOException("镜像过大");
                        out.write(buffer, 0, n);
                        digest.update(buffer, 0, n);
                        done += n;
                    }
                    fd.force(true);
                }
                String expected = bit == 1 ? SYSTEM : VENDOR;
                if (size != 0 || !new java.math.BigInteger(1, digest.digest()).toString(16).equals(expected))
                    throw new IOException(name + " SHA-256 不匹配，仅支持内置版本的 Android 13 ARM64");
                Os.chmod(target.toString(), 0400);
            }
            if (mask != 7) throw new IOException("镜像不完整");
            stage.commit();
            return stage.target.toFile();
        }
    }
}
