// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Run with the original system/etc/ueventd.rc of the pinned v1 ROM. */
public final class GuestUeventTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void reject(String text) throws IOException {
        try {
            GuestUevent.configured(text);
            throw new AssertionError("unexpectedly accepted a conflicting file");
        } catch (IOException conflict) {
            check(conflict.getMessage().startsWith("UEVENT_CONFIG:"));
        }
    }

    public static void main(String[] args) throws Exception {
        String key = "uevent_socket_rcvbuf_size ";
        String stock = key + "16M";
        Path original = new java.io.File(args[0]).toPath().toAbsolutePath();
        String source = new String(Files.readAllBytes(original), StandardCharsets.ISO_8859_1);
        String marker = "# Android Lite: original " + stock + "\n";
        String managed = source.replace(stock, marker + key + "8388608");
        check(GuestUevent.configured(source) == 16777216);
        check(GuestUevent.configured(managed) == 8388608);
        check(GuestUevent.configured(managed.replace("8388608", "262144")) == 262144);
        check(GuestUevent.configured(source.replace(stock, key + "8M")) == null);
        check(GuestUevent.configured("# " + stock + "\n") == null);
        reject(source + "\n" + stock + "\n");
        reject(source + "modified");
        reject(managed + "modified");
        reject(managed.replace("8388608", "0"));
        reject(managed.replace("8388608", "16777217"));
        reject(managed.replace("8388608", "8M"));
        reject(managed.replace(key + "8388608", ""));
        Path dir = Files.createTempDirectory(original.getParent(), "uevent-test");
        Path rc = dir.resolve("rootless/rootfs/system/etc/ueventd.rc");
        try {
            check(GuestUevent.inspect(dir.toFile()) == null);
            Files.createDirectories(rc.getParent());
            Files.write(rc, managed.getBytes(StandardCharsets.ISO_8859_1));
            check(GuestUevent.inspect(dir.toFile()) == 8388608);
            check(new String(Files.readAllBytes(rc), StandardCharsets.ISO_8859_1).equals(managed));
        } finally {
            for (Path cur = rc; cur != null && cur.startsWith(dir); cur = cur.getParent())
                Files.deleteIfExists(cur);
        }
        System.out.println("GuestUeventTest PASS");
    }
}
