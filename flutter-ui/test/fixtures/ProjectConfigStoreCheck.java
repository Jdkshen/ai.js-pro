package com.jdkshen.aijspro.flutterpoc;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/** Standalone JVM regression check; uses the production transaction and real org.json. */
public final class ProjectConfigStoreCheck {
    public static void main(String[] args) throws Exception {
        File directory = Files.createTempDirectory("aijs-project-cas-").toFile();
        File config = new File(directory, "project.json");
        Files.write(config.toPath(), "{\"count\":0,\"other\":\"preserved\"}".getBytes(StandardCharsets.UTF_8));
        String original = ProjectConfigStore.read(config).revision;
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] writers = new Thread[2];
        for (int index = 0; index < writers.length; index++) {
            writers[index] = new Thread(() -> {
                try {
                    start.await();
                    for (int n = 0; n < 30; n++) {
                        ProjectConfigStore.update(config, "", value -> value.put("count", value.getInt("count") + 1));
                    }
                } catch (Throwable error) { failure.set(error); }
            });
            writers[index].start();
        }
        start.countDown();
        for (Thread writer : writers) writer.join();
        if (failure.get() != null) throw new AssertionError("concurrent writer failed", failure.get());
        ProjectConfigStore.Snapshot latest = ProjectConfigStore.read(config);
        if (latest.value.getInt("count") != 60) throw new AssertionError("lost update");
        if (!"preserved".equals(latest.value.getString("other"))) throw new AssertionError("unrelated field lost");
        try {
            ProjectConfigStore.update(config, original, value -> value.put("other", "wrong"));
            throw new AssertionError("stale revision accepted");
        } catch (java.io.IOException expected) { }
        try {
            ProjectConfigStore.update(config, latest.revision, value -> { throw new java.io.IOException("cancel"); });
        } catch (java.io.IOException expected) { }
        if (!latest.revision.equals(ProjectConfigStore.read(config).revision)) throw new AssertionError("failed update changed file");
        for (File file : directory.listFiles()) Files.delete(file.toPath());
        Files.delete(directory.toPath());
        System.out.println("PASS: concurrent merge, stale CAS rejection, unrelated fields, failed update preservation");
    }
}
