// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validate the v5 helper's managed file against the pinned Android 13 ROM.
 * Never write the file here. Only the helper knows the guest's socket policy. */
final class GuestUevent {
    private static final String ORIGINAL = "85b38f6ba8ab92b866e0138dbd2c8f99ba8f3e935ee55155b610c10f983e8f2e";
    private static final String KEY = "uevent_socket_rcvbuf_size ";
    private static final String STOCK = KEY + "16M";
    private static final String MARKER = "# Android Lite: original " + STOCK + "\n";
    private static final Pattern DIRECTIVE = Pattern.compile(
            "(?m)^[ \\t]*uevent_socket_rcvbuf_size[ \\t]+([^\\r\\n#]+)");
    private static final int STOCK_BYTES = 16 << 20;
    private GuestUevent() {}

    // Returns the configured bytes, never the measured SO_RCVBUF. A custom, unmanaged
    // directive (e.g. a manual 8M) is left alone and has no verified value here.
    static Integer inspect(File instance) throws IOException {
        File rc = new File(instance.getCanonicalFile(), "rootless/rootfs/system/etc/ueventd.rc");
        if (!rc.equals(rc.getCanonicalFile())) throw new IOException("UEVENT_CONFIG: 设备配置路径含链接");
        if (Files.notExists(rc.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(rc.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("UEVENT_CONFIG: 无效的设备配置");
        ByteBuffer buf = ByteBuffer.allocate(16384);
        try (FileChannel file = FileChannel.open(rc.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            while (buf.hasRemaining() && file.read(buf) > 0) { /* bounded */ }
            if (!buf.hasRemaining()) throw new IOException("UEVENT_CONFIG: 设备配置异常，已保留实例");
        } catch (NoSuchFileException firstBoot) { return null; }
        return configured(new String(buf.array(), 0, buf.position(), StandardCharsets.ISO_8859_1));
    }

    static Integer configured(String text) throws IOException {
        Matcher line = DIRECTIVE.matcher(text);
        boolean marked = text.contains(MARKER);
        if (!line.find()) {
            if (marked) throw conflict();
            return null;
        }
        int at = line.start();
        String value = line.group(1);
        if (line.find()) throw conflict();
        String original = text;
        int bytes = STOCK_BYTES;
        if (marked) {
            if (!value.matches("[1-9][0-9]{3,7}") || at != text.indexOf(MARKER) + MARKER.length()
                    || !text.startsWith(KEY + value, at)) throw conflict();
            bytes = Integer.parseInt(value);
            if (bytes < 4096 || bytes > STOCK_BYTES) throw conflict();
            original = text.substring(0, at - MARKER.length()) + STOCK + text.substring(at + KEY.length() + value.length());
        } else if (!text.startsWith(STOCK, at)) {
            return null;
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(original.getBytes(StandardCharsets.ISO_8859_1));
            if (!new java.math.BigInteger(1, hash).toString(16).equals(ORIGINAL)) throw conflict();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        return bytes;
    }

    private static IOException conflict() {
        return new IOException("UEVENT_CONFIG: 设备配置已修改或存在重复项，已保留实例，请核对镜像");
    }
}
