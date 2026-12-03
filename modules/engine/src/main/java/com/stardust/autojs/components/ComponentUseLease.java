package com.stardust.autojs.components;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Shared lifetime lease for loaders; GC can run only while no process is using this store. */
public final class ComponentUseLease {
    private static final Map<String, Lease> PROCESS_LEASES = new HashMap<String, Lease>();
    private static final Map<String, Lease> EXCLUSIVE_LEASES = new HashMap<String, Lease>();
    private static final Set<String> PENDING_LOADERS = new HashSet<String>();
    private static final Object MONITOR = new Object();
    private static final String LOCK_FILE = ".runtime.lock";
    private ComponentUseLease() { }

    public static final class Lease implements AutoCloseable {
        private final RandomAccessFile file;
        private final FileLock lock;
        private final String key;
        private final Thread owner = Thread.currentThread();
        private boolean closed;
        private Lease(RandomAccessFile file, FileLock lock, String key) {
            this.file = file; this.lock = lock; this.key = key;
        }
        @Override public void close() {
            synchronized (MONITOR) {
                if (closed) return;
                closed = true;
                try { lock.release(); } catch (Exception ignored) { }
                try { file.close(); } catch (Exception ignored) { }
                if (EXCLUSIVE_LEASES.get(key) == this) EXCLUSIVE_LEASES.remove(key);
                if (PROCESS_LEASES.get(key) == this) PROCESS_LEASES.remove(key);
                MONITOR.notifyAll();
            }
        }
    }

    public static void retainForProcess(File root) {
        String key = null;
        RandomAccessFile file = null;
        boolean pending = false;
        try {
            key = root.getCanonicalPath();
            if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) {
                throw new IllegalStateException("Cannot create component root");
            }
            synchronized (MONITOR) {
                // Wait without opening another fd, releasing MONITOR while GC/remove finishes.
                while (EXCLUSIVE_LEASES.containsKey(key) || PENDING_LOADERS.contains(key)) {
                    Lease exclusive = EXCLUSIVE_LEASES.get(key);
                    if (exclusive != null && exclusive.owner == Thread.currentThread()) {
                        throw new IllegalStateException("Cannot load a component while holding its exclusive runtime lease");
                    }
                    MONITOR.wait();
                }
                if (PROCESS_LEASES.containsKey(key)) return;
                PENDING_LOADERS.add(key);
                pending = true;
            }
            file = new RandomAccessFile(new File(root, LOCK_FILE), "rw");
            // Cross-process waiting must not hold MONITOR: another root may be closing.
            FileLock lock = file.getChannel().lock(0L, Long.MAX_VALUE, true);
            synchronized (MONITOR) {
                PROCESS_LEASES.put(key, new Lease(file, lock, key));
                file = null;
            }
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new ComponentException("COMPONENT_USE_LOCK_FAILED", null, key,
                    "Cannot retain component process lease: " + error, error);
        } finally {
            if (file != null) try { file.close(); } catch (Exception ignored) { }
            if (pending) synchronized (MONITOR) { PENDING_LOADERS.remove(key); MONITOR.notifyAll(); }
        }
    }

    public static Lease tryExclusiveForGc(File root) {
        synchronized (MONITOR) {
            RandomAccessFile file = null;
            try {
                String key = root.getCanonicalPath();
                // Never open/close another fd while this JVM holds a POSIX record lock.
                if (PROCESS_LEASES.containsKey(key) || EXCLUSIVE_LEASES.containsKey(key)
                        || PENDING_LOADERS.contains(key)) return null;
                file = new RandomAccessFile(new File(root, LOCK_FILE), "rw");
                FileLock lock = file.getChannel().tryLock();
                if (lock != null) {
                    Lease lease = new Lease(file, lock, key);
                    EXCLUSIVE_LEASES.put(key, lease);
                    return lease;
                }
            } catch (OverlappingFileLockException busy) {
                // A non-component caller in this JVM owns the inode.
            } catch (Exception error) {
                ComponentLog.w("ComponentUseLease", "GC lease unavailable: " + error);
            }
            if (file != null) try { file.close(); } catch (Exception ignored) { }
            return null;
        }
    }
}
