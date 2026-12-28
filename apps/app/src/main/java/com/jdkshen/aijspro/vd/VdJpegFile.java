package com.jdkshen.aijspro.vd;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.function.BooleanSupplier;

/** Publish a complete JPEG only while the display source that produced it is still active. */
final class VdJpegFile {
    private VdJpegFile() {}

    static String write(String path, byte[] jpeg, Object commitLock, BooleanSupplier sourceActive)
            throws IOException {
        if (path == null || !new File(path).isAbsolute()) {
            throw new IOException("absolute screenshot output path required");
        }
        File target = new File(path);
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())) {
            throw new IOException("cannot create screenshot output directory");
        }
        File temporary = File.createTempFile(".vd-shot-", ".jpg.part", parent);
        boolean moved = false;
        try {
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                out.write(jpeg);
            }
            verify(temporary, jpeg.length);
            // On emulated storage chmod can be ignored. Check the actual mode before failing.
            if (!temporary.setReadable(true, false) && !temporary.canRead()) {
                throw new IOException("screenshot is not readable");
            }
            synchronized (commitLock) {
                if (!sourceActive.getAsBoolean()) throw new IOException("VD_FRAME_SOURCE_CHANGED");
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                moved = true;
                verify(target, jpeg.length);
            }
            return target.getAbsolutePath();
        } finally {
            if (!moved) Files.deleteIfExists(temporary.toPath());
        }
    }

    private static void verify(File file, int expected) throws IOException {
        if (!file.isFile() || expected <= 0 || file.length() != expected) {
            throw new IOException("screenshot not written completely: " + file);
        }
    }
}
