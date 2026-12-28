package com.jdkshen.aijspro.model.sample;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** 用同目录临时文件完成示例的同步、导入和重置。输入流由调用方关闭。 */
public final class SampleFileWriter {
    private SampleFileWriter() {
    }

    public static void write(File file, InputStream data, boolean overwrite) throws IOException {
        if (!overwrite && file.isFile()) return;
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())) {
            throw new IOException("无法创建目录：" + parent);
        }
        File temp = File.createTempFile(".sample-", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                copy(data, out);
                out.getFD().sync();
            }
            commit(temp, file, overwrite);
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }

    private static synchronized void commit(File temp, File file, boolean overwrite) throws IOException {
        // 并发导入同名示例时，先完成的文件优先。
        if (!overwrite && file.isFile()) return;
        if (file.isDirectory()) throw new IOException("目标是目录：" + file);
        if (temp.renameTo(file)) return;
        if (File.separatorChar != '\\') throw new IOException("无法替换示例文件：" + file);
        replaceOnWindows(temp, file);
    }

    // 仅 Windows JVM 测试会走到此处。Android 使用同目录 renameTo，兼容 API 21。
    @android.annotation.SuppressLint("NewApi")
    private static void replaceOnWindows(File temp, File file) throws IOException {
        java.nio.file.Files.move(temp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
