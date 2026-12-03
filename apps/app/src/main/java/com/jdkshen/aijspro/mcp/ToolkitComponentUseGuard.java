package com.jdkshen.aijspro.mcp;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/** Host-wide lifetime lease shared by the UI terminal and the isolated tools process. */
public final class ToolkitComponentUseGuard {
    private static final Map<String, Gate> GATES = new HashMap<>();
    private ToolkitComponentUseGuard() { }

    private static final class Gate {
        final FileChannel channel;
        final FileLock lock;
        final boolean exclusive;
        int users = 1;
        Gate(FileChannel channel, FileLock lock, boolean exclusive) {
            this.channel = channel; this.lock = lock; this.exclusive = exclusive;
        }
    }

    public static final class BusyException extends IOException {
        BusyException() { super("组件正被 APK 工具任务、终端命令或常驻分析会话使用，请结束相关任务后再删除"); }
    }

    /** Acquisition is non-blocking, so a delete cannot freeze the component page. */
    public static Closeable acquireUse(File home) throws IOException { return acquire(home, false); }
    public static Closeable acquireRemoval(File home) throws IOException { return acquire(home, true); }

    private static Closeable acquire(File home, boolean exclusive) throws IOException {
        File canonical = home.getCanonicalFile();
        if (!canonical.isDirectory() && !canonical.mkdirs() && !canonical.isDirectory())
            throw new IOException("无法创建组件使用锁目录");
        final Path path = new File(canonical, ".mcp-component-use.lock").toPath();
        final String key = path.toString();
        final Gate gate;
        synchronized (GATES) {
            Gate existing = GATES.get(key);
            if (existing != null) {
                if (exclusive || existing.exclusive) throw new BusyException();
                existing.users++;
                gate = existing;
            } else {
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
                        (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)))
                    throw new IOException("组件使用锁不是普通文件");
                FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE,
                        StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                FileLock lock = null;
                try {
                    try { lock = channel.tryLock(0, Long.MAX_VALUE, !exclusive); }
                    catch (OverlappingFileLockException busy) { throw new BusyException(); }
                    if (lock == null) throw new BusyException();
                    gate = new Gate(channel, lock, exclusive);
                    GATES.put(key, gate);
                } catch (IOException | RuntimeException failure) {
                    if (lock != null) lock.release();
                    channel.close();
                    throw failure;
                }
            }
        }
        return new Closeable() {
            private boolean closed;
            @Override public void close() throws IOException {
                synchronized (GATES) {
                    if (closed) return;
                    closed = true;
                    if (--gate.users != 0) return;
                    try { gate.lock.release(); }
                    finally { try { gate.channel.close(); } finally { GATES.remove(key); } }
                }
            }
        };
    }
}
