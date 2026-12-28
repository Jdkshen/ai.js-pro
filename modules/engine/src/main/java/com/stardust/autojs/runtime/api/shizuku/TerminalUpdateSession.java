package com.stardust.autojs.runtime.api.shizuku;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * Serialised by the provider lock. A record identifies a single live terminal
 * process, never a command or authority to start one. Kept out of backups.
 */
final class TerminalUpdateSession {
    static final long WINDOW_MS = 10_000;
    private final File file;
    private final String apk;
    private int previousPid;
    private String previousSession;
    private long openedAt = -1;

    TerminalUpdateSession(File directory, String apk) {
        file = new File(directory, "adb-terminal-session");
        this.apk = apk;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            int pid = in.readInt();
            String session = in.readUTF();
            String oldApk = in.readUTF();
            if (pid > 0 && !oldApk.isEmpty() && !apk.equals(oldApk)
                    && ShizukuCompatPolicy.validToken(session) && in.read() < 0) {
                previousPid = pid;
                previousSession = session;
            }
        } catch (IOException ignored) { /* No complete session from an earlier build. */ }
        // Starting a new owner on the same APK cannot be an update. Do not let
        // this stale marker delay an unrelated wireless recovery on a later install.
        if (!candidate() && file.exists()) clear();
    }

    String remember(int pid) {
        return remember(pid, UUID.randomUUID().toString());
    }

    String remember(int pid, String id) {
        clear();
        if (pid <= 0 || !ShizukuCompatPolicy.validToken(id)) return null;
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
            out.writeInt(pid);
            out.writeUTF(id);
            out.writeUTF(apk);
            return id;
        } catch (IOException error) {
            clear();
            return null;
        }
    }

    void clear() {
        previousSession = null;
        openedAt = -1;
        file.delete();
    }

    boolean candidate() { return previousSession != null; }

    boolean open(long now) {
        if (!candidate() || openedAt >= 0) return false;
        openedAt = now;
        // Another provider instance must not be able to use the same record.
        if (!file.delete()) {
            clear();
            return false;
        }
        return true;
    }

    boolean waiting(long now) {
        return candidate() && openedAt >= 0 && now >= openedAt && now - openedAt < WINDOW_MS;
    }

    boolean matches(int pid, String id) {
        return candidate() && previousPid == pid && previousSession.equals(id);
    }

    boolean take(int pid, String id, long now) {
        if (!waiting(now) || !matches(pid, id)) return false;
        clear();
        return true;
    }
}
