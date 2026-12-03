package com.stardust.autojs.components;

import org.json.JSONObject;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.HashMap;
import java.util.Map;

/** Cross-process lease and atomic status snapshot. The lock, never the PID/timestamp, proves liveness. */
public final class ComponentProvisionState {
    public static final String STATUS_FILE = ".auto-status.json";
    private static final String LOCK_FILE = ".auto.lock";
    private static final Map<String, Lease> LOCAL_LEASES = new HashMap<String, Lease>();
    private ComponentProvisionState() { }

    public static final class Lease implements AutoCloseable {
        private final RandomAccessFile file;
        private final FileLock lock;
        private final String key;
        private boolean closed;
        private Lease(RandomAccessFile file, FileLock lock, String key) { this.file = file; this.lock = lock; this.key = key; }
        public boolean isValid() { return lock.isValid(); }
        @Override public void close() {
            synchronized (LOCAL_LEASES) {
                if (closed) return;
                closed = true;
                try { lock.release(); } catch (Exception ignored) { }
                try { file.close(); } catch (Exception ignored) { }
                LOCAL_LEASES.remove(key);
            }
        }
    }

    public static Lease tryAcquire(File root, String id) {
        if (root == null || !ComponentMetadata.isSafeName(id)) return null;
        synchronized (LOCAL_LEASES) {
          RandomAccessFile handle = null;
          try {
            File dir = ComponentStore.idDir(root, id);
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return null;
            File lockFile = new File(dir, LOCK_FILE);
            String key = lockFile.getCanonicalPath();
            // POSIX close of even an unacquired duplicate fd releases our original record lock.
            if (LOCAL_LEASES.containsKey(key)) return null;
            handle = new RandomAccessFile(lockFile, "rw");
            FileLock lock = handle.getChannel().tryLock();
            if (lock != null) {
                Lease lease = new Lease(handle, lock, key);
                LOCAL_LEASES.put(key, lease);
                return lease;
            }
          } catch (OverlappingFileLockException busy) {
            // A worker in this JVM owns it.
          } catch (Exception error) {
            ComponentLog.w("ComponentProvisionState", "Cannot acquire auto lease: " + error);
          }
          if (handle != null) try { handle.close(); } catch (Exception ignored) { }
          return null;
        }
    }

    public static boolean isBusy(File root, String id) {
        if (root == null || !ComponentMetadata.isSafeName(id)) return false;
        synchronized (LOCAL_LEASES) {
            try {
                if (LOCAL_LEASES.containsKey(new File(ComponentStore.idDir(root,id), LOCK_FILE).getCanonicalPath())) return true;
            } catch (Exception unreadable) { return true; }
        }
        if (!new File(ComponentStore.idDir(root, id), LOCK_FILE).isFile()) return false;
        Lease lease = tryAcquire(root, id);
        if (lease == null) return true; // Includes unreadable locks: conservatively do not claim stale.
        lease.close();
        return false;
    }

    public static JSONObject read(File root, String id) {
        if (root == null || !ComponentMetadata.isSafeName(id)) return null;
        File file = new File(ComponentStore.idDir(root, id), STATUS_FILE);
        if (!file.isFile()) return null;
        try { return new JSONObject(ComponentArchive.readText(file)); }
        catch (Exception error) {
            ComponentLog.w("ComponentProvisionState", "Cannot read auto status: " + error);
            return null;
        }
    }

    public static void write(File root, String id, JSONObject status, Lease lease) {
        if (lease == null || !lease.isValid()) throw new IllegalStateException("Auto status needs a live lease");
        ComponentAtomicFiles.writeText(new File(ComponentStore.idDir(root, id), STATUS_FILE), status.toString());
    }
}
