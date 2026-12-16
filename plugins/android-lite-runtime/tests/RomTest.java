// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.*;
import java.util.zip.*;

/** Standalone regression. Arguments: writable test parent, optional pinned Android 13 VROM. */
public final class RomTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private interface Action { void run() throws Exception; }

    private static void reject(Action task, String reason) throws Exception {
        try { task.run(); throw new AssertionError("Accepted " + reason); }
        catch (IOException expected) {
            check(expected.getMessage().contains(reason), expected.toString());
        }
    }

    private static InputStream zip(String name, byte[] value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(value);
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    private static void sparse(Path file, long size) throws IOException {
        try (FileChannel data = FileChannel.open(file, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.SPARSE, StandardOpenOption.WRITE)) {
            data.write(ByteBuffer.wrap(new byte[]{0}), size - 1);
        }
    }

    private static void exercise(Path root, String[] args) throws Exception {
        File base = root.toFile();
        Rom importer = new Rom();
        byte[] token = "old data".getBytes(StandardCharsets.UTF_8);
        Path old = Files.write(Files.createDirectory(root.resolve(".import")).resolve("system.img"), token);
        Path previous = Files.write(Files.createDirectory(root.resolve(".new-crashed")).resolve("vendor.img"), token);
        Path dest = Files.createDirectory(root.resolve("rom"));
        reject(() -> importer.install(zip("system.img", token), base), "已存在");
        Files.delete(dest);
        File full = new File(root.toString()) {
            @Override public long getUsableSpace() { return 0; }
        };
        reject(() -> importer.install(zip("system.img", token), full), "空闲空间");
        reject(() -> importer.install(zip("../system.img", token), base), "非官方");
        reject(() -> importer.install(zip("manifest.json", new byte[65537]), base), "清单过大");
        String manifest = "{\"kind\":\"waydroid\",\"apiLevel\":33,\"androidVersion\":\"13\"," +
                "\"supportedAbis\":[\"arm64-v8a\"],\"sha256\":{\"system.img\":\"wrong\",\"vendor.img\":\"" +
                Rom.VENDOR + "\"}}";
        reject(() -> importer.install(zip("manifest.json", manifest.getBytes(StandardCharsets.UTF_8)), base), "不匹配");
        reject(() -> importer.install(zip("system.img", token), base), "SHA-256");
        check(!Files.exists(dest), "incomplete ROM published");
        check(java.util.Arrays.equals(Files.readAllBytes(old), token), "legacy staging changed");
        check(java.util.Arrays.equals(Files.readAllBytes(previous), token), "crashed staging changed");
        if (args.length == 2) {
            importer.install(Files.newInputStream(Paths.get(args[1])), base);
            check(importer.done == Rom.TOTAL, "image size");
        } else {
            Files.createDirectory(dest);
            sparse(dest.resolve("system.img"), 1633239040L);
            reject(() -> Rom.createInstance(base, "i00000001"), "vendor.img");
            check(!Files.exists(root.resolve("i00000001")), "partial instance");
            sparse(dest.resolve("vendor.img"), 235610112L);
        }
        reject(() -> importer.install(zip("system.img", token), base), "已存在");
        reject(() -> Rom.createInstance(base, "../rom"), "编号无效");
        Path empty = Files.createDirectory(root.resolve("i11111111"));
        reject(() -> Rom.createInstance(base, "i11111111"), "已存在");
        check(Files.isDirectory(empty) && empty.toFile().list().length == 0, "empty instance replaced");
        Path dangling = Files.createSymbolicLink(root.resolve("i22222222"), Paths.get("missing"));
        reject(() -> Rom.createInstance(base, "i22222222"), "已存在");
        check(Files.isSymbolicLink(dangling), "dangling link replaced");
        Thread.currentThread().interrupt();
        try { reject(() -> Rom.createInstance(base, "i33333333"), "中断"); }
        finally { Thread.interrupted(); }
        check(!Files.exists(root.resolve("i33333333")), "cancelled instance published");
        String id = "i1234abcd";
        CountDownLatch go = new CountDownLatch(1);
        Callable<Boolean> create = () -> {
            go.await();
            try { Rom.createInstance(base, id); return true; }
            catch (IOException e) { check(e.getMessage().contains("已存在"), e.toString()); return false; }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(create), b = pool.submit(create);
            go.countDown();
            check(a.get() ^ b.get(), "concurrent writers");
        } finally { pool.shutdownNow(); }
        Path instance = root.resolve(id);
        for (String name : new String[]{"system.img", "vendor.img"}) {
            Path image = instance.resolve(name);
            check(Files.isSymbolicLink(image) && Files.isSameFile(image, dest.resolve(name)), "invalid link");
        }
        Path sentinel = Files.write(Files.createDirectories(instance.resolve("rootless/data")).resolve("test"), token);
        reject(() -> Rom.createInstance(base, id), "已存在");
        check(java.util.Arrays.equals(Files.readAllBytes(sentinel), token), "old instance data lost");
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root, ".new-*")) {
            for (Path p : dirs) check(p.equals(previous.getParent()), "staging leaked");
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Paths.get(args[0]), "rom-test-");
        try {
            exercise(root, args);
            System.out.println("ROM_TRANSACTION_OK fullImport=" + (args.length == 2));
        } finally {
            // Only the newly created test directory. Never follow instance image links.
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }
}
