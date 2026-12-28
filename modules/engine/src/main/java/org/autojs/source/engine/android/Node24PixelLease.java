// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.annotation.TargetApi;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * One-entry anonymous memory transport, confined to one Node task.
 * The JS wrapper borrows a sealed, immutable memfd for synchronous readPixelsInto.
 * No timer-based revocation: closing an fd under a pread can cause fd number reuse.
 */
final class Node24PixelLease implements Closeable {
    // Linux UAPI (linux/memfd.h, linux/fcntl.h), absent from public OsConstants.
    private static final int MFD_ALLOW_SEALING = 2;
    private static final int F_ADD_SEALS = 1033;
    private static final int F_GET_SEALS = 1034;
    private static final int REQUIRED_SEALS = 1 | 2 | 4 | 8; // SEAL, SHRINK, GROW, WRITE

    final String id = UUID.randomUUID().toString();
    private final ParcelFileDescriptor reader;
    private ParcelFileDescriptor writer;

    private Node24PixelLease(ParcelFileDescriptor reader, ParcelFileDescriptor writer) {
        this.reader = reader;
        this.writer = writer;
    }

    static Node24PixelLease open() throws IOException {
        if (Build.VERSION.SDK_INT < 30) {
            throw new IOException("[PIXEL_SHARED_UNAVAILABLE] 需要 Android 11 或更高版本");
        }
        try {
            return openMemory();
        } catch (ErrnoException | IOException | SecurityException failure) {
            throw new IOException("[PIXEL_SHARED_UNAVAILABLE] 无法创建只读共享像素描述符", failure);
        }
    }

    @TargetApi(30)
    private static Node24PixelLease openMemory() throws IOException, ErrnoException {
        FileDescriptor memory = Os.memfd_create("node24-pixels",
                OsConstants.MFD_CLOEXEC | MFD_ALLOW_SEALING);
        ParcelFileDescriptor out;
        try {
            out = ParcelFileDescriptor.dup(memory);
        } finally {
            Os.close(memory);
        }
        ParcelFileDescriptor in = null;
        boolean success = false;
        try {
            // Android app domains may not reopen memfd via /proc. Keep a private
            // duplicate and never publish its number until the kernel seals are verified.
            in = ParcelFileDescriptor.dup(out.getFileDescriptor());
            Node24PixelLease result = new Node24PixelLease(in, out);
            success = true;
            return result;
        } finally {
            if (!success) {
                closeQuietly(in);
                closeQuietly(out);
            }
        }
    }

    FileOutputStream output() {
        if (writer == null) throw new IllegalStateException("共享像素仅允许写入一次");
        FileOutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(writer);
        writer = null; // AutoCloseOutputStream owns this descriptor from now on.
        return stream;
    }

    int verifiedFd(long expected) throws IOException {
        if (writer != null || expected <= 0) throw new IOException("共享像素尚未写入");
        FileDescriptor fd = reader.getFileDescriptor();
        try {
            // A dup shares the file offset with the writer. All reads use explicit offsets.
            Os.fcntlInt(fd, F_ADD_SEALS, REQUIRED_SEALS);
            if ((Os.fcntlInt(fd, F_GET_SEALS, 0) & REQUIRED_SEALS) != REQUIRED_SEALS) {
                throw new IOException("[PIXEL_SHARED_UNAVAILABLE] 共享像素只读校验失败");
            }
            if (reader.getStatSize() != expected) {
                throw new IOException("共享像素文件大小与预期不符");
            }
            if (Os.pread(fd, new byte[1], 0, 1, expected - 1) != 1) {
                throw new IOException("共享像素文件短读");
            }
        } catch (ErrnoException | SecurityException failure) {
            throw new IOException("[PIXEL_SHARED_UNAVAILABLE] 共享像素封存或读取失败", failure);
        }
        return reader.getFd();
    }

    private static void closeQuietly(ParcelFileDescriptor descriptor) {
        if (descriptor != null) {
            try { descriptor.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void close() {
        closeQuietly(reader);
        // Still owned here if validation or stream construction failed.
        closeQuietly(writer);
    }
}
