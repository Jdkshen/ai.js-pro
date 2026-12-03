package com.stardust.autojs.components;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Array;

/** Small, durable metadata commits. A failed replacement always leaves the previous file in place. */
public final class ComponentAtomicFiles {
    private ComponentAtomicFiles() { }

    public static void writeText(File target, String text) {
        File temporary = null;
        try {
            File parent = target.getAbsoluteFile().getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                throw new IOException("Cannot create " + parent);
            }
            temporary = File.createTempFile(".atomic-", ".tmp", parent);
            FileOutputStream output = new FileOutputStream(temporary);
            try {
                output.write(text.getBytes("UTF-8"));
                output.getFD().sync();
            } finally {
                output.close();
            }
            replace(temporary, target);
        } catch (Exception error) {
            throw new ComponentException("COMPONENT_ATOMIC_WRITE_FAILED", null,
                    target.getAbsolutePath(), "Cannot atomically replace metadata: " + error, error);
        } finally {
            if (temporary != null && temporary.exists()) temporary.delete();
        }
    }

    private static void replace(File source, File target) throws Exception {
        // Android/Linux rename replaces an existing file atomically. Never unlink the target first.
        if (source.renameTo(target)) return;
        // The Windows JVM does not replace through File.renameTo. Reflective NIO keeps this class
        // usable on Android <26, where java.nio.file is absent and the POSIX branch above is used.
        Class<?> path = Class.forName("java.nio.file.Path");
        Class<?> option = Class.forName("java.nio.file.CopyOption");
        Class<?> standard = Class.forName("java.nio.file.StandardCopyOption");
        Object options = Array.newInstance(option, 2);
        Array.set(options, 0, standard.getField("ATOMIC_MOVE").get(null));
        Array.set(options, 1, standard.getField("REPLACE_EXISTING").get(null));
        Object from = File.class.getMethod("toPath").invoke(source);
        Object to = File.class.getMethod("toPath").invoke(target);
        Class.forName("java.nio.file.Files").getMethod("move", path, path, options.getClass())
                .invoke(null, from, to, options);
    }
}
