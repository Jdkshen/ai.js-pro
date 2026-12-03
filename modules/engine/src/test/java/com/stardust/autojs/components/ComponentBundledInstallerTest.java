package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/** Exercises the actual installer and receipt checks without an Android Context or network. */
public class ComponentBundledInstallerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static class Assets implements ComponentBundledInstaller.Source {
        final Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
        final Map<String, AtomicInteger> reads = new ConcurrentHashMap<String, AtomicInteger>();
        @Override public InputStream open(String asset) throws IOException {
            AtomicInteger count = reads.get(asset);
            if (count == null) {
                AtomicInteger created = new AtomicInteger();
                AtomicInteger previous = reads.putIfAbsent(asset, created);
                count = previous == null ? created : previous;
            }
            count.incrementAndGet();
            byte[] value = files.get(asset);
            if (value == null) throw new FileNotFoundException(asset);
            return new ByteArrayInputStream(value);
        }
        int readCount(String asset) { return reads.containsKey(asset) ? reads.get(asset).get() : 0; }
    }

    private File root(String name) { return new File(temporary.getRoot(), name + "/files/components"); }
    private File cache(String name) { return new File(temporary.getRoot(), name + "/cache/bundled"); }
    private ComponentBundledInstaller.Core core(String name, Assets assets) {
        return new ComponentBundledInstaller.Core(root(name), cache(name), assets, "arm64-v8a");
    }

    private static byte[] component(String id, String version, int code, String payload) throws Exception {
        byte[] dex = ("dex\n035\0" + payload).getBytes(StandardCharsets.UTF_8);
        byte[] script = ("module.exports='" + payload + "';").getBytes(StandardCharsets.UTF_8);
        JSONObject manifest = new JSONObject().put("schema", 1).put("id", id).put("version", version)
                .put("versionCode", code).put("minAppVersion", 999999)
                .put("entry", new JSONObject().put("dex", "dex/classes.dex")
                        .put("class", "fixture.ComponentEntry").put("method", "loadDefault"))
                .put("native", new JSONObject().put("load", "none").put("libraries", new JSONArray()))
                .put("files", new JSONObject().put("dex/classes.dex", sha(dex))
                        .put("assets/scripts/index.js", sha(script)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            add(zip, "component.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
            add(zip, "dex/classes.dex", dex);
            add(zip, "assets/scripts/index.js", script);
        }
        return bytes.toByteArray();
    }

    private static void add(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry();
    }

    private static String sha(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        }
        return result.toString();
    }

    private static JSONObject declaration(String id, String version, int code, byte[] zip) throws Exception {
        return new JSONObject().put("id", id).put("version", version).put("versionCode", code)
                .put("asset", "aijs-components/" + id + ".zip")
                .put("sha256", sha(zip)).put("sizeBytes", zip.length);
    }

    private static Assets assets(String id, String version, int code, byte[] zip) throws Exception {
        Assets assets = new Assets();
        assets.files.put("aijs-components/" + id + ".zip", zip);
        manifest(assets, new JSONArray().put(declaration(id, version, code, zip)));
        return assets;
    }

    private static void manifest(Assets assets, JSONArray entries) throws Exception {
        assets.files.put(ComponentBundledInstaller.MANIFEST_ASSET,
                new JSONObject().put("schema", 1).put("components", entries).toString().getBytes(StandardCharsets.UTF_8));
    }

    private ComponentDescriptor install(File root, byte[] bytes) throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), bytes);
        return ComponentInstaller.install(root, file, "ocr", false, "arm64-v8a").descriptor;
    }

    private static void fails(String code, Runnable action) {
        try { action.run(); fail("Expected " + code); }
        catch (ComponentException error) { assertEquals(error.getMessage(), code, error.code); }
    }

    @Test public void absentManifestAndUndeclaredIdsDoNotCreateInstallationsOrReadZip() throws Exception {
        Assets absent = new Assets();
        ComponentBundledInstaller.Core core = core("absent", absent);
        assertNull(core.ensureDeclared("ocr")); assertNull(core.ensureDeclared("xiangqi"));
        assertEquals(1, absent.readCount(ComponentBundledInstaller.MANIFEST_ASSET));
        assertFalse(root("absent").exists()); assertFalse(cache("absent").exists());
        byte[] zip = component("ocr", "1.0", 1, "own");
        Assets assets = assets("ocr", "1.0", 1, zip);
        assertNull(core("unknown", assets).ensureDeclared("xiangqi"));
        assertEquals(0, assets.readCount("aijs-components/ocr.zip"));
        assertFalse(root("unknown").exists());
    }

    @Test public void installsOwnAssetsOnceAndIgnoresRemoteAppVersionMinimum() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "self-contained");
        Assets assets = assets("ocr", "1.0", 1, zip);
        ComponentBundledInstaller.Core core = core("first", assets);
        ComponentDescriptor first = core.ensureDeclared("ocr");
        assertEquals("1.0", first.version());
        assertEquals("source=bundled-apk", first.readySource());
        assertTrue(first.metadata().minAppVersion() > 1);
        assertEquals(first.versionDir(), core.ensureDeclared("ocr").versionDir());
        assertEquals(1, assets.readCount("aijs-components/ocr.zip"));
        assertEquals(0, cache("first").list().length);
        assertEquals(sha(zip), ComponentArchive.readText(new File(first.versionDir(), ComponentInstaller.ARCHIVE_SHA_MARKER)));
    }

    @Test public void rejectsMissingModifiedAndWrongSizedBundledArchives() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "complete");
        Assets missing = assets("ocr", "1.0", 1, zip);
        missing.files.remove("aijs-components/ocr.zip");
        fails("BUNDLED_ASSET_MISSING", () -> core("missing", missing).ensureDeclared("ocr"));
        Assets changed = assets("ocr", "1.0", 1, zip);
        byte[] altered = zip.clone(); altered[altered.length / 2] ^= 1;
        changed.files.put("aijs-components/ocr.zip", altered);
        fails("BUNDLED_SHA_MISMATCH", () -> core("changed", changed).ensureDeclared("ocr"));
        Assets truncated = assets("ocr", "1.0", 1, zip);
        truncated.files.put("aijs-components/ocr.zip", java.util.Arrays.copyOf(zip, zip.length - 1));
        fails("BUNDLED_SIZE_MISMATCH", () -> core("short", truncated).ensureDeclared("ocr"));
        assertFalse(root("missing").exists()); assertFalse(root("changed").exists()); assertFalse(root("short").exists());
        assertEquals(0, cache("changed").list().length);
    }

    @Test public void rejectsInnerIdentityVersionAndVersionCodeMismatch() throws Exception {
        byte[] wrongId = component("xiangqi", "1.0", 1, "wrong-id");
        byte[] wrongVersion = component("ocr", "2.0", 1, "wrong-version");
        byte[] wrongCode = component("ocr", "1.0", 2, "wrong-code");
        byte[][] inputs = {wrongId, wrongVersion, wrongCode};
        for (int i = 0; i < inputs.length; i++) {
            final Assets source = assets("ocr", "1.0", 1, inputs[i]);
            final String name = "identity-" + i;
            fails("BUNDLED_METADATA_MISMATCH", () -> core(name, source).ensureDeclared("ocr"));
            assertFalse(root(name).exists());
        }
    }

    @Test public void validatesManifestSchemaNamesPathsDuplicatesAndBudgetsBeforeOpeningZip() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "valid");
        JSONObject good = declaration("ocr", "1.0", 1, zip);
        JSONObject[] invalid = {
                new JSONObject(good.toString()).put("id", "../ocr"),
                new JSONObject(good.toString()).put("version", "."),
                new JSONObject(good.toString()).put("asset", "https://remote/ocr.zip"),
                new JSONObject(good.toString()).put("asset", "aijs-components/../ocr.zip"),
                new JSONObject(good.toString()).put("sha256", "broken"),
                new JSONObject(good.toString()).put("versionCode", "1"),
                new JSONObject(good.toString()).put("sizeBytes", ComponentBundledInstaller.MAX_ARCHIVE_BYTES + 1),
                new JSONObject(good.toString()).put("sizeBytes", 0),
        };
        for (int i = 0; i < invalid.length; i++) {
            final Assets source = new Assets(); manifest(source, new JSONArray().put(invalid[i]));
            final String name = "manifest-" + i;
            fails("BUNDLED_MANIFEST_INVALID", () -> core(name, source).ensureDeclared("ocr"));
            assertEquals(0, source.readCount("aijs-components/ocr.zip"));
        }
        Assets duplicate = new Assets(); manifest(duplicate, new JSONArray().put(good).put(good));
        fails("BUNDLED_MANIFEST_INVALID", () -> core("duplicate", duplicate).ensureDeclared("ocr"));
        Assets schema = assets("ocr", "1.0", 1, zip);
        JSONObject badSchema = new JSONObject(new String(schema.files.get(ComponentBundledInstaller.MANIFEST_ASSET), StandardCharsets.UTF_8));
        schema.files.put(ComponentBundledInstaller.MANIFEST_ASSET, badSchema.put("schema", 2).toString().getBytes(StandardCharsets.UTF_8));
        fails("BUNDLED_MANIFEST_INVALID", () -> core("schema", schema).ensureDeclared("ocr"));
    }

    @Test public void boundsManifestCountAndBytes() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "valid");
        JSONArray many = new JSONArray();
        for (int i = 0; i < 65; i++) many.put(declaration("c" + i, "1", 1, zip));
        Assets count = new Assets(); manifest(count, many);
        fails("BUNDLED_MANIFEST_INVALID", () -> core("many", count).ensureDeclared("ocr"));
        Assets bytes = new Assets(); bytes.files.put(ComponentBundledInstaller.MANIFEST_ASSET, new byte[65537]);
        fails("BUNDLED_MANIFEST_READ_FAILED", () -> core("large", bytes).ensureDeclared("ocr"));
    }

    @Test public void preservesSameAndNewerActiveVersionsWithoutOpeningUnusedBundledZip() throws Exception {
        byte[] installed = component("ocr", "2.0", 2, "keep-me");
        ComponentDescriptor previous = install(root("newer"), installed);
        byte[] old = component("ocr", "1.0", 1, "older");
        Assets assets = assets("ocr", "1.0", 1, old);
        ComponentDescriptor kept = core("newer", assets).ensureDeclared("ocr");
        assertEquals(previous.versionDir(), kept.versionDir());
        assertEquals(0, assets.readCount("aijs-components/ocr.zip"));
        assertFalse(new File(root("newer"), "ocr/1.0").exists());
        Assets same = assets("ocr", "2.0", 2, component("ocr", "2.0", 2, "must-not-overwrite"));
        assertEquals(previous.versionDir(), core("newer", same).ensureDeclared("ocr").versionDir());
        assertEquals(0, same.readCount("aijs-components/ocr.zip"));
    }

    @Test public void installsNewerVersionAndLeavesOlderVersionFilesIntact() throws Exception {
        ComponentDescriptor previous = install(root("upgrade"), component("ocr", "1.0", 1, "old"));
        byte[] zip = component("ocr", "2.0", 2, "new");
        ComponentDescriptor next = core("upgrade", assets("ocr", "2.0", 2, zip)).ensureDeclared("ocr");
        assertEquals("2.0", next.version());
        assertTrue(new File(previous.versionDir(), "dex/classes.dex").isFile());
        assertEquals("2.0", ComponentStore.requireActive(root("upgrade"), "ocr").version());
    }

    @Test public void restoresAnIntactInactiveVersionWithoutReplacingItsFiles() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "intact");
        ComponentDescriptor original = install(root("inactive"), zip);
        File dex = new File(original.versionDir(), "dex/classes.dex");
        long modified = dex.lastModified();
        assertTrue(ComponentStore.deactivate(root("inactive"), "ocr"));
        ComponentDescriptor restored = core("inactive", assets("ocr", "1.0", 1, zip)).ensureDeclared("ocr");
        assertEquals(original.versionDir(), restored.versionDir());
        assertEquals(modified, dex.lastModified());
        assertEquals("1.0", ComponentStore.requireActive(root("inactive"), "ocr").version());
    }

    @Test public void corruptedInstalledVersionIsNotReportedReadyOrSilentlyReplaced() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "checked");
        ComponentDescriptor installed = install(root("corrupt"), zip);
        Files.write(new File(installed.versionDir(), "dex/classes.dex").toPath(), new byte[]{1,2,3});
        fails("BUNDLED_EXISTING_INVALID", () -> core("corrupt", uncheckedAssets(zip)).ensureDeclared("ocr"));
        assertArrayEquals(new byte[]{1,2,3}, Files.readAllBytes(new File(installed.versionDir(), "dex/classes.dex").toPath()));
    }

    private static Assets uncheckedAssets(byte[] zip) {
        try { return assets("ocr", "1.0", 1, zip); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    @Test public void separatePrivateRootsNeverReuseAnotherApplicationsInstallation() throws Exception {
        byte[] a = component("ocr", "1.0", 1, "app-A");
        byte[] b = component("ocr", "1.0", 1, "app-B");
        ComponentDescriptor first = core("app-A", assets("ocr", "1.0", 1, a)).ensureDeclared("ocr");
        assertFalse(root("app-B").exists());
        ComponentDescriptor second = core("app-B", assets("ocr", "1.0", 1, b)).ensureDeclared("ocr");
        assertNotEquals(first.versionDir(), second.versionDir());
        assertNotEquals(ComponentInstaller.sha256(new File(first.versionDir(), "dex/classes.dex")),
                ComponentInstaller.sha256(new File(second.versionDir(), "dex/classes.dex")));
    }

    @Test public void aConcurrentUpgradeCannotBeDowngradedByAnAlreadyCopiedBundle() throws Exception {
        final byte[] old = component("ocr", "1.0", 1, "old");
        final byte[] newer = component("ocr", "2.0", 2, "newer");
        final CountDownLatch copied = new CountDownLatch(1), upgraded = new CountDownLatch(1);
        Assets source = new Assets() {
            @Override public InputStream open(String asset) throws IOException {
                final InputStream input = super.open(asset);
                if (!asset.endsWith(".zip")) return input;
                return new java.io.FilterInputStream(input) {
                    @Override public void close() throws IOException {
                        super.close(); copied.countDown();
                        try {
                            if (!upgraded.await(5, TimeUnit.SECONDS)) throw new IOException("upgrade did not complete");
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt(); throw new IOException(failure);
                        }
                    }
                };
            }
        };
        source.files.put("aijs-components/ocr.zip", old);
        manifest(source, new JSONArray().put(declaration("ocr", "1.0", 1, old)));
        final ComponentBundledInstaller.Core restoring = core("race", source);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<ComponentDescriptor> result = executor.submit(() -> restoring.ensureDeclared("ocr"));
            assertTrue(copied.await(5, TimeUnit.SECONDS));
            install(root("race"), newer); upgraded.countDown();
            assertEquals("2.0", result.get(5, TimeUnit.SECONDS).version());
            assertEquals("2.0", ComponentStore.requireActive(root("race"), "ocr").version());
            assertFalse(new File(root("race"), "ocr/1.0").exists());
        } finally { upgraded.countDown(); executor.shutdownNow(); }
    }

    @Test public void repeatedConcurrentFirstUseUsesOneAssetAndOneInstalledVersion() throws Exception {
        byte[] zip = component("ocr", "1.0", 1, "concurrent");
        Assets source = assets("ocr", "1.0", 1, zip);
        final ComponentBundledInstaller.Core restoring = core("parallel", source);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            java.util.List<Future<ComponentDescriptor>> jobs = new java.util.ArrayList<Future<ComponentDescriptor>>();
            for (int i = 0; i < 12; i++) jobs.add(executor.submit(() -> restoring.ensureDeclared("ocr")));
            for (Future<ComponentDescriptor> job : jobs) assertEquals("1.0", job.get(5, TimeUnit.SECONDS).version());
            assertEquals(1, source.readCount("aijs-components/ocr.zip"));
            assertEquals(1, ComponentStore.installedVersions(root("parallel"), "ocr").size());
            assertEquals(0, cache("parallel").list().length);
        } finally { executor.shutdownNow(); }
    }
}
