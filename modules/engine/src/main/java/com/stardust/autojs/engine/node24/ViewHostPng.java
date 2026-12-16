package com.stardust.autojs.engine.node24;

import android.graphics.Bitmap;
import android.os.Looper;

import androidx.annotation.Keep;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.function.BooleanSupplier;

/** Local and Node snapshots share one off-main commit path. Bitmap ownership stays with the caller. */
@Keep
public final class ViewHostPng {
    private ViewHostPng() {}

    interface Encoder {
        boolean encode(OutputStream out) throws IOException;
    }

    public static long write(Bitmap frame, String path, boolean replace, BooleanSupplier current)
            throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("不能在主线程编码托管截图");
        return writeFile(new File(path), replace, current,
                out -> frame.compress(Bitmap.CompressFormat.PNG, 100, out));
    }

    static long writeFile(File dest, boolean replace, BooleanSupplier current, Encoder encoder)
            throws IOException {
        if (!dest.isAbsolute() || !dest.getName().endsWith(".png") || (!replace && dest.exists()))
            throw new IOException("截图路径不可用或文件已存在");
        check(current);
        File stage = File.createTempFile(".vh-", ".tmp", dest.getParentFile());
        try {
            try (FileOutputStream stream = new FileOutputStream(stage)) {
                if (!encoder.encode(stream)) throw new IOException("PNG 编码失败");
            }
            return commit(stage, dest, replace, current);
        } finally {
            if (stage.exists()) stage.delete();
        }
    }

    // Android rename on one filesystem publishes a complete image in one step.
    // Never copy across volumes or remove an existing file on a failed rename.
    static synchronized long commit(File stage, File dest, boolean replace, BooleanSupplier current)
            throws IOException {
        long bytes = stage.length();
        if (bytes <= 0 || !stage.isFile() || !stage.getParentFile().equals(dest.getParentFile()))
            throw new IOException("临时截图不可用");
        if (!replace && dest.exists()) throw new IOException("截图文件已存在");
        check(current);
        if (!stage.renameTo(dest)) throw new IOException("截图发布失败");
        return bytes;
    }

    private static void check(BooleanSupplier current) throws IOException {
        if (Thread.currentThread().isInterrupted() || !current.getAsBoolean())
            throw new IOException("托管截图请求已过期或取消");
    }
}
