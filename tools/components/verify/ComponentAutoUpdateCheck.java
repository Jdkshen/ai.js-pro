package com.stardust.autojs.components;

import android.content.Context;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Real installed-active/update state machine regression, using the production catalogue downloader,
 * installer, registry and receipt verification over loopback HTTP. No Android device or native/Dex
 * execution is claimed: the small hashed Dex payload is an installer fixture, not an executable SDK.
 * Run through verify-auto-update.py (fresh isolated root and JVM-only Android boundary fixtures).
 */
public final class ComponentAutoUpdateCheck {
    private static final String ID = "apkbuilder";
    private static int passed;
    private static final AtomicInteger catalogRequests = new AtomicInteger();
    private static final AtomicInteger zipRequests = new AtomicInteger();
    private static final AtomicReference<byte[]> catalog = new AtomicReference<>();
    private static final AtomicInteger catalogHttpStatus = new AtomicInteger(200);
    private static final AtomicReference<CountDownLatch> holdCatalog = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> enteredCatalog = new AtomicReference<>();

    private static void check(String name, boolean result) {
        if (!result) throw new AssertionError(name);
        System.out.println("PASS " + (++passed) + " " + name);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("isolated work directory required");
        File work = new File(args[0]);
        if (!work.mkdirs()) throw new IllegalStateException("work directory must be fresh: " + work);
        Context host = new Context(new File(work, "files"));
        File root = ComponentRegistry.root(host);
        byte[] oldZip = component("1.0.5", 6);
        byte[] newZip = component("1.0.6", 7);
        byte[] badZip = component("1.0.7", 8);
        File initial = new File(work, "initial.zip");
        Files.write(initial.toPath(), oldZip);
        ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, initial)
                .expectedId(ID).deviceAbi("arm64-v8a").archiveSha256(sha(oldZip)));
        check("fixture is actually installed with a valid receipt", "1.0.5".equals(active(root).version()));
        ComponentIntegrity.verify(active(root).versionDir());
        File oldPayload = new File(active(root).versionDir(), "dex/classes.dex");
        byte[] oldPayloadBytes = Files.readAllBytes(oldPayload.toPath());

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/components.json", exchange -> {
            catalogRequests.incrementAndGet();
            CountDownLatch entered = enteredCatalog.getAndSet(null);
            if (entered != null) entered.countDown();
            CountDownLatch hold = holdCatalog.getAndSet(null);
            try {
                if (hold != null && !hold.await(5, TimeUnit.SECONDS)) throw new AssertionError("catalog gate timed out");
                byte[] bytes = catalog.get();
                exchange.sendResponseHeaders(catalogHttpStatus.get(), bytes.length);
                try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally { exchange.close(); }
        });
        server.createContext("/new.zip", exchange -> {
            zipRequests.incrementAndGet();
            byte[] bytes = newZip;
            exchange.sendResponseHeaders(200, bytes.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
            finally { exchange.close(); }
        });
        server.createContext("/old.zip", exchange -> {
            zipRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, oldZip.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(oldZip); }
            finally { exchange.close(); }
        });
        server.createContext("/bad.zip", exchange -> {
            zipRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, badZip.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(badZip); }
            finally { exchange.close(); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        ComponentAutoProvisioner.reset();
        ComponentAutoProvisioner.setAttemptOverride(null);
        ComponentDownloader.setDefaultCatalogUrlForTests(base + "/components.json");
        ComponentAutoProvisioner.setCatalogUrl(base + "/components.json");
        try {
            catalog.set(catalog(base + "/new.zip", "1.0.6", 7, sha(newZip), newZip.length));
            for (String trigger : new String[]{ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE,
                    ComponentAutoProvisioner.TRIGGER_MANUAL}) {
                ComponentAutoProvisioner.ensureAsync(host, ID, trigger);
                check("ordinary active use stays ready without a worker: " + trigger,
                        !ComponentProvisionState.isBusy(root, ID)
                                && "1.0.5".equals(ComponentAutoProvisioner.status(host, ID).version));
            }
            check("ordinary active use never fetches the catalogue", catalogRequests.get() == 0 && zipRequests.get() == 0);

            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            enteredCatalog.set(entered); holdCatalog.set(release);
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            try {
                check("explicit update actually reaches the catalogue", entered.await(5, TimeUnit.SECONDS));
                ComponentAutoProvisioner.Status busy = ComponentAutoProvisioner.status(host, ID);
                check("updating keeps the old active usable and reports busy", busy.isBusy() && busy.installed
                        && "1.0.5".equals(busy.version) && "1.0.5".equals(active(root).version()));
                ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
                check("duplicate explicit update stays single flight", catalogRequests.get() == 1);
            } finally { release.countDown(); }
            ComponentAutoProvisioner.Status upgraded = await(host, root, status -> status.code.isEmpty()
                    && "1.0.6".equals(status.version));
            check("explicit update downloads and installs the new version", upgraded.installed
                    && "ready".equals(upgraded.state) && !upgraded.fromCache && upgraded.shaVerified
                    && upgraded.bytes == newZip.length && zipRequests.get() == 1);
            ComponentIntegrity.verify(active(root).versionDir());
            check("new version installation preserves old immutable payload", java.util.Arrays.equals(
                    oldPayloadBytes, Files.readAllBytes(oldPayload.toPath())));

            int count = catalogRequests.get();
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status same = await(host, root, status -> status.fromCache);
            check("same-version update re-fetches catalogue but reuses verified payload", same.installed
                    && "1.0.6".equals(same.version) && same.bytes == 0 && !same.shaVerified
                    && catalogRequests.get() == count + 1 && zipRequests.get() == 1);

            catalog.set(catalog(base + "/bad.zip", "1.0.7", 8, String.join("", Collections.nCopies(64, "0")), badZip.length));
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status failed = await(host, root, status -> "DOWNLOAD_SHA_MISMATCH".equals(status.code));
            check("failed update truthfully exposes error while old version stays usable", failed.installed
                    && "ready".equals(failed.state) && "1.0.6".equals(failed.version)
                    && !failed.error.isEmpty() && !failed.hint.isEmpty() && !failed.retriable
                    && "1.0.6".equals(active(root).version()));
            ComponentIntegrity.verify(active(root).versionDir());
            check("failed new version is not activated or committed", !ComponentStore.versionDir(root, ID, "1.0.7").exists());
            ComponentAutoProvisioner.reset(); // Prove status comes from durable evidence, not a surviving Session.
            count = catalogRequests.get();
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            ComponentAutoProvisioner.Status retained = ComponentAutoProvisioner.status(host, ID);
            check("ordinary use after a process-state reset preserves the update error without retrying",
                    "DOWNLOAD_SHA_MISMATCH".equals(retained.code) && retained.installed
                            && "1.0.6".equals(retained.version) && catalogRequests.get() == count
                            && retained.updatedAt == failed.updatedAt);
            ComponentAutoProvisioner.Status reread = ComponentAutoProvisioner.status(host, ID);
            check("repeated read-only status does not erase the last failure", reread.code.equals(failed.code)
                    && reread.error.equals(failed.error) && reread.hint.equals(failed.hint));

            catalog.set(catalog(base + "/new.zip", "1.0.6", 7, sha(newZip), newZip.length));
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status recovered = await(host, root, status -> status.code.isEmpty());
            check("only a successful explicit recheck clears the previous error", recovered.installed
                    && recovered.fromCache && recovered.error.isEmpty() && recovered.hint.isEmpty());

            catalog.set(catalog(base + "/bad.zip", "1.0.8", 9, sha(badZip), badZip.length));
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status wrongVersion = await(host, root,
                    status -> "INSTALL_VERSION_MISMATCH".equals(status.code));
            check("catalogue/ZIP version mismatch never commits or activates the wrong payload",
                    wrongVersion.installed && "1.0.6".equals(wrongVersion.version)
                            && "1.0.6".equals(active(root).version())
                            && !ComponentStore.versionDir(root, ID, "1.0.7").exists()
                            && !ComponentStore.versionDir(root, ID, "1.0.8").exists());
            ComponentIntegrity.verify(active(root).versionDir());

            catalog.set(catalog(base + "/bad.zip", "1.0.7", 99, sha(badZip), badZip.length));
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status wrongCode = await(host, root,
                    status -> "INSTALL_VERSION_CODE_MISMATCH".equals(status.code));
            check("catalogue/ZIP versionCode mismatch cannot replace the working component",
                    wrongCode.installed && "1.0.6".equals(active(root).version())
                            && !ComponentStore.versionDir(root, ID, "1.0.7").exists());

            catalog.set(catalog(base + "/old.zip", "1.0.5", 6, sha(oldZip), oldZip.length));
            int zipCount = zipRequests.get();
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status stale = await(host, root, status -> status.code.isEmpty());
            check("stale catalogue keeps the newer active without a downgrade or new download",
                    stale.installed && "1.0.6".equals(stale.version) && stale.fromCache
                            && "1.0.6".equals(active(root).version()) && zipRequests.get() == zipCount);
            ComponentIntegrity.verify(active(root).versionDir());

            catalog.set(catalog(base + "/new.zip", "1.0.6", 7, sha(newZip), newZip.length));
            catalogHttpStatus.set(503);
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status offline = await(host, root, status -> "CATALOG_FETCH_FAILED".equals(status.code));
            check("catalogue outage retains active and a visible transient failure/backoff", offline.installed
                    && "1.0.6".equals(offline.version) && !offline.error.isEmpty() && offline.retriable
                    && offline.nextRetryAt > offline.updatedAt);
            catalogHttpStatus.set(200);
            count = catalogRequests.get();
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            await(host, root, status -> status.code.isEmpty());
            check("explicit recheck bypasses transient retry delay", catalogRequests.get() == count + 1);

            ComponentAutoProvisioner.setAttemptOverride((context, id, url, version, listener) ->
                    ComponentAutoProvisioner.Outcome.success("9.0.0", null, 0, true, false, null));
            ComponentAutoProvisioner.ensureAsync(host, ID, ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            ComponentAutoProvisioner.Status dishonest = await(host, root,
                    status -> "COMPONENT_NOT_ACTIVE_AFTER_INSTALL".equals(status.code));
            check("an old active cannot make an uninstalled target version look successful", dishonest.installed
                    && "1.0.6".equals(dishonest.version) && dishonest.error.contains("9.0.0"));
        } finally {
            ComponentAutoProvisioner.setAttemptOverride(null);
            ComponentAutoProvisioner.setCatalogUrl(null);
            ComponentDownloader.setDefaultCatalogUrlForTests(null);
            ComponentAutoProvisioner.reset();
            server.stop(0);
        }
        System.out.println("AUTO_UPDATE_OK checks=" + passed);
    }

    private static ComponentDescriptor active(File root) { return ComponentStore.requireActive(root, ID); }

    private static ComponentAutoProvisioner.Status await(Context host, File root,
            Predicate<ComponentAutoProvisioner.Status> done) throws Exception {
        long deadline = System.currentTimeMillis() + 8000;
        ComponentAutoProvisioner.Status status;
        do {
            status = ComponentAutoProvisioner.status(host, ID);
            if (!ComponentProvisionState.isBusy(root, ID) && !status.isBusy() && done.test(status)) return status;
            Thread.sleep(10);
        } while (System.currentTimeMillis() < deadline);
        throw new AssertionError("worker did not finish: " + status.toJson());
    }

    private static byte[] catalog(String url, String version, int code, String hash, long size) {
        return new JSONObject().put("schema", 1).put("components", new JSONArray().put(new JSONObject()
                .put("id", ID).put("name", "Fixture builder").put("version", version).put("versionCode", code)
                .put("url", url).put("sha256", hash).put("sizeBytes", size).put("minAppVersion", 0)))
                .toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] component(String version, int code) throws Exception {
        byte[] dex = ("dex\n035\0update-fixture-" + version).getBytes(StandardCharsets.UTF_8);
        JSONObject metadata = new JSONObject().put("schema", 1).put("id", ID).put("version", version)
                .put("versionCode", code).put("entry", new JSONObject().put("dex", "dex/classes.dex")
                        .put("class", "fixture.ComponentEntry").put("method", "loadDefault"))
                .put("native", new JSONObject().put("load", "none").put("libraries", new JSONArray()))
                .put("files", new JSONObject().put("dex/classes.dex", sha(dex)));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("component.json"));
            zip.write(metadata.toString().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry("dex/classes.dex")); zip.write(dex); zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static String sha(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte value : java.security.MessageDigest.getInstance("SHA-256").digest(bytes)) {
            text.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        }
        return text.toString();
    }
}
