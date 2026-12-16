package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.jdkshen.aijspro.model.script.ProjectSharing;
import com.jdkshen.aijspro.vm.AndroidGuestVm;
import com.jdkshen.aijspro.vm.LiteGuestFiles;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only the local UI may offer a guest file to the phone's share sheet. */
final class GuestPhoneShare {
    interface Callback { void finish(JSONObject result, Throwable error); }

    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "guest-phone-share"));
    private static final long TTL = TimeUnit.HOURS.toMillis(24);

    private GuestPhoneShare() {}

    static void share(Activity activity, JSONObject args, Callback cb) {
        final AndroidGuestVm.Target pin;
        final String name;
        try {
            if (!"internal".equals(args.optString("backend", "internal")) || args.has("directory")) {
                throw new IllegalArgumentException("仅支持内置虚拟机共享目录内的单个文件");
            }
            pin = new AndroidGuestVm.Target(required(args, "instanceId"), required(args, "sessionId"));
            name = required(args, "fileName");
        } catch (Exception e) {
            cb.finish(null, e);
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            cb.finish(null, new IllegalStateException("正在准备另一份分享文件"));
            return;
        }

        Handler main = new Handler(Looper.getMainLooper());
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            Path staging = null;
            try {
                Path root = cacheRoot(app);
                sweep(root);
                staging = Files.createTempDirectory(root, "out-");
                Path temp = staging.resolve(".partial");
                try (FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE)) {
                    // pull validates the leaf and the pinned guest, enforces the
                    // transfer limit, and requires an exact-length stream.
                    new LiteGuestFiles(app, pin).pull(name, Channels.newOutputStream(out));
                    out.force(true);
                }
                Map<String, Object> current = AndroidGuestVm.status(app);
                if (!pin.getInstanceId().equals(current.get("instanceId"))
                        || !pin.getSessionId().equals(current.get("sessionId"))
                        || !"RUNNING".equals(current.get("state"))) {
                    throw new IOException("虚拟机已切换或停止，请重新选择文件");
                }
                Path file = Files.move(temp, staging.resolve(name), StandardCopyOption.ATOMIC_MOVE);
                // Shared code builds ACTION_SEND with a read-only FileProvider URI
                // in both EXTRA_STREAM and ClipData, never the private file path.
                Intent send = ProjectSharing.createSendIntent(app, file.toFile());
                Intent chooser = Intent.createChooser(send, "分享虚拟机文件");
                final Path ready = staging;
                main.post(() -> open(activity, chooser, ready, cb));
            } catch (Exception e) {
                if (staging != null) remove(staging);
                main.post(() -> {
                    BUSY.set(false);
                    cb.finish(null, e);
                });
            }
        });
    }

    private static String required(JSONObject args, String key) {
        Object value = args.opt(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalArgumentException("缺少虚拟机分享参数 " + key);
        }
        return (String) value;
    }

    private static void open(Activity activity, Intent chooser, Path dir, Callback cb) {
        BUSY.set(false);
        JSONObject result;
        try {
            if (activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) {
                throw new IllegalStateException("请返回应用后重新分享");
            }
            result = new JSONObject().put("opened", true);
            activity.startActivity(chooser);
        } catch (Exception e) {
            IO.execute(() -> remove(dir));
            cb.finish(null, e);
            return;
        }
        // The receiver may still be streaming after we regain focus.
        IO.schedule(() -> remove(dir), TTL, TimeUnit.MILLISECONDS);
        cb.finish(result, null);
    }

    private static Path cacheRoot(Context app) throws IOException {
        Path cache = app.getCacheDir().getCanonicalFile().toPath();
        Path root = cache.resolve("updates").resolve("guest-share");
        if (!root.equals(root.toFile().getCanonicalFile().toPath())) {
            throw new IOException("分享缓存目录异常");
        }
        return Files.createDirectories(root);
    }

    // Also prune expired copies after process restarts. Never follow a link
    // or recursively remove any other app cache or guest data.
    private static void sweep(Path root) throws IOException {
        long before = System.currentTimeMillis() - TTL;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root, "out-*")) {
            for (Path dir : entries) {
                if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                        && Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toMillis() < before) {
                    remove(dir);
                }
            }
        }
    }

    private static void remove(Path dir) {
        try {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                    || !dir.equals(dir.toFile().getCanonicalFile().toPath())) return;
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path file : files) {
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(dir);
        } catch (IOException | SecurityException ignored) {
            // Retry in the next sweep.
        }
    }
}
