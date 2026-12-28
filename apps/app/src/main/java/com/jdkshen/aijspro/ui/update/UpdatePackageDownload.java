package com.jdkshen.aijspro.ui.update;

import android.content.Context;

import com.jdkshen.aijspro.network.GitHubUpdateProxy;
import com.jdkshen.aijspro.network.entity.VersionInfo;
import com.stardust.autojs.components.ComponentTransfer;
import com.stardust.autojs.components.SegmentedTransfer;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** The verified updater and its device tests share this blocking, off-main-thread entry point. */
final class UpdatePackageDownload {
    private static final AtomicBoolean IN_PROGRESS = new AtomicBoolean();

    interface Progress {
        void report(int route, int routes, long bytes, long total);
    }

    private UpdatePackageDownload() {}

    static boolean resumable(VersionInfo info) {
        try {
            String digest = UpdatePackageVerifier.normalizeSha256(info.downloadDigest);
            return digest != null && SegmentedTransfer.eligible(info.downloadSize, digest);
        } catch (IOException invalid) {
            return false;
        }
    }

    // Never share checkpoints between two different builds of one version (e.g. LAN and public).
    static File pending(File directory, VersionInfo info) throws IOException {
        String digest = UpdatePackageVerifier.normalizeSha256(info.downloadDigest);
        if (digest == null || !SegmentedTransfer.eligible(info.downloadSize, digest)) {
            throw new IOException("分段下载需要更新包长度和 SHA-256");
        }
        return new File(directory, digest + "-" + info.downloadSize + ".part.apk");
    }

    static File download(Context context, File directory, VersionInfo info, Progress progress)
            throws Exception {
        if (!IN_PROGRESS.compareAndSet(false, true)) throw busy();
        try {
            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                throw new IOException("无法创建更新缓存目录");
            }
            // Don't open a second descriptor to a locked inode within this process.
            try (RandomAccessFile guard = new RandomAccessFile(new File(directory, ".update.lock"), "rw");
                 FileLock lock = guard.getChannel().tryLock()) {
                if (lock == null) throw busy();
                return downloadLocked(context, directory, info, progress);
            }
        } finally {
            IN_PROGRESS.set(false);
        }
    }

    private static IOException busy() {
        return new IOException("上次下载仍在处理中，请稍后重试");
    }

    private static File downloadLocked(Context context, File directory, VersionInfo info, Progress progress)
            throws Exception {
        File part = pending(directory, info);
        File ready = new File(directory, "AI-js-Pro-" + info.versionCode + ".apk");
        String digest = UpdatePackageVerifier.normalizeSha256(info.downloadDigest);
        List<String> routes = GitHubUpdateProxy.routes(info.downloadCandidates());
        IOException last = new IOException("没有可用的更新下载地址");
        for (int i = 0; i < routes.size(); ++i) {
            final int attempt = i + 1;
            checkCancelled();
            try {
                SegmentedTransfer.download(part, routes.get(i), info.downloadSize, digest,
                        ComponentTransfer.CONNECT_MS, ComponentTransfer.READ_MS, attempt < routes.size(),
                        (bytes, total) -> {
                            checkCancelled();
                            progress.report(attempt, routes.size(), bytes, total);
                        });
                checkCancelled();
                try {
                    if (part.length() != info.downloadSize) throw new IOException("更新包长度不符");
                    UpdatePackageVerifier.verify(context, part, info.versionCode, digest);
                } catch (IOException invalid) {
                    // Never let a bad payload poison future attempts on a different route.
                    SegmentedTransfer.clear(part);
                    if (part.exists() && !part.delete()) throw new IOException("无法清除未通过校验的更新包", invalid);
                    throw invalid;
                }
            } catch (IOException failure) {
                checkCancelled();
                last = failure;
                continue;
            }
            checkCancelled();
            if (!part.renameTo(ready)) throw new IOException("无法保存已校验的更新包");
            return ready;
        }
        throw last;
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("下载已暂停");
    }
}
