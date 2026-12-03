package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Shared transaction for packaging saves and component switches. */
final class ProjectConfigStore {
    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    interface Update {
        JSONObject apply(JSONObject current) throws Exception;
    }

    static final class Snapshot {
        final JSONObject value;
        final String revision;

        Snapshot(byte[] bytes) throws Exception {
            value = bytes == null ? null : new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            revision = bytes == null ? "" : digest(bytes);
        }
    }

    private ProjectConfigStore() { }

    /** Revision and JSON always describe the same immutable byte snapshot. */
    static Snapshot read(File file) throws Exception {
        return new Snapshot(file.isFile() ? Files.readAllBytes(file.toPath()) : null);
    }

    static String update(File rawFile, String expected, Update update) throws Exception {
        File file = rawFile.getCanonicalFile();
        Object monitor = LOCKS.computeIfAbsent(file.getPath(), ignored -> new Object());
        // FileLock coordinates app processes; the monitor prevents overlapping locks in this JVM.
        synchronized (monitor) {
            File lock = new File(file.getParentFile(), "." + file.getName() + ".lock");
            try (FileChannel channel = FileChannel.open(lock.toPath(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock held = channel.lock()) {
                Snapshot current = read(file);
                if (expected != null && !expected.trim().isEmpty()
                        && !expected.trim().equals(current.revision)) {
                    throw new IOException("项目配置已在别处修改，请刷新后再试");
                }
                JSONObject next = update.apply(current.value);
                if (next == null) throw new IOException("没有收到项目配置");
                byte[] bytes = next.toString(2).getBytes(StandardCharsets.UTF_8);
                File staging = new File(file.getParentFile(), "." + file.getName()
                        + "." + UUID.randomUUID() + ".tmp");
                try {
                    Files.write(staging.toPath(), bytes);
                    try (FileChannel output = FileChannel.open(staging.toPath(), StandardOpenOption.WRITE)) {
                        output.force(true);
                    }
                    try {
                        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException error) {
                        // Same-directory rename remains atomic on Android's local filesystems.
                        if (!staging.renameTo(file)) throw new IOException("项目配置保存失败", error);
                    }
                } finally {
                    Files.deleteIfExists(staging.toPath());
                }
                return current.revision;
            }
        }
    }

    private static String digest(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("MD5").digest(bytes);
        StringBuilder text = new StringBuilder(hash.length * 2);
        for (byte value : hash) text.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        return text.toString();
    }
}
