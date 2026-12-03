package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/** Real installer/storage/receipt checks; fixtures deliberately do not execute Android DEX code. */
public class ComponentDataDirectoryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private File root(String name) { return new File(temporary.getRoot(), name + "/files/components"); }

    private File archive(String id, String version, boolean includePayloadData) throws Exception {
        Map<String, byte[]> payload = new LinkedHashMap<>();
        payload.put("dex/classes.dex", "dex\n035\0storage-fixture".getBytes(StandardCharsets.UTF_8));
        payload.put("assets/scripts/index.js", "module.exports={};".getBytes(StandardCharsets.UTF_8));
        if (includePayloadData) payload.put("data/immutable.bin", new byte[]{1, 2, 3});
        JSONObject hashes = new JSONObject();
        for (Map.Entry<String, byte[]> item : payload.entrySet()) hashes.put(item.getKey(), sha(item.getValue()));
        JSONObject manifest = new JSONObject().put("schema", 1).put("id", id).put("version", version)
                .put("versionCode", Integer.parseInt(version)).put("files", hashes)
                .put("entry", new JSONObject().put("dex", "dex/classes.dex").put("class", "fixture.Storage"))
                .put("native", new JSONObject().put("load", "none").put("libraries", new JSONArray()));
        File zip = temporary.newFile();
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            output.putNextEntry(new ZipEntry("component.json"));
            output.write(manifest.toString().getBytes(StandardCharsets.UTF_8)); output.closeEntry();
            for (Map.Entry<String, byte[]> item : payload.entrySet()) {
                output.putNextEntry(new ZipEntry(item.getKey())); output.write(item.getValue()); output.closeEntry();
            }
        }
        return zip;
    }

    private ComponentDescriptor install(File root, String id, String version) throws Exception {
        return ComponentInstaller.install(root, archive(id, version, false), id, false, "arm64-v8a").descriptor;
    }

    private static void write(File file, String value) throws Exception {
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        }
        return hex.toString();
    }

    private ComponentBundledInstaller.Core bootstrap(File root, File zip, String version) throws Exception {
        final byte[] content = Files.readAllBytes(zip.toPath());
        final byte[] manifest = new JSONObject().put("schema", 1).put("components", new JSONArray().put(
                new JSONObject().put("id", "ocr").put("version", version).put("versionCode", Integer.parseInt(version))
                        .put("asset", "aijs-components/ocr.zip").put("sha256", sha(content)).put("sizeBytes", content.length)))
                .toString().getBytes(StandardCharsets.UTF_8);
        return new ComponentBundledInstaller.Core(root, new File(root.getParentFile(), "restore-cache"), asset -> {
            if (ComponentBundledInstaller.MANIFEST_ASSET.equals(asset)) return new ByteArrayInputStream(manifest);
            if ("aijs-components/ocr.zip".equals(asset)) return new ByteArrayInputStream(content);
            throw new FileNotFoundException(asset);
        }, "arm64-v8a");
    }

    @Test public void mutableFilesSurviveFreshBootstrapAndExportWithoutChangingTheInstallReceipt() throws Exception {
        File root = root("app");
        File zip = archive("ocr", "1", false);
        ComponentDescriptor descriptor = bootstrap(root, zip, "1").ensureDeclared("ocr");
        byte[] receipt = Files.readAllBytes(new File(descriptor.versionDir(), ".installed-files.json").toPath());
        assertEquals(new File(root, ".data/ocr/1").getCanonicalFile(), descriptor.dataDir().getCanonicalFile());
        assertFalse(descriptor.dataDir().getCanonicalPath().startsWith(descriptor.versionDir().getCanonicalPath() + File.separator));
        write(new File(descriptor.dataDir(), "settings.json"), "{\"enabled\":true}");
        write(new File(descriptor.dataDir(), "cache/model.bin"), "writable-model-cache");
        assertEquals(descriptor.versionDir(), bootstrap(root, zip, "1").ensureDeclared("ocr").versionDir());
        assertEquals(descriptor.versionDir(), ComponentExport.verifiedActive(root, "ocr").versionDir());
        assertArrayEquals(receipt, Files.readAllBytes(new File(descriptor.versionDir(), ".installed-files.json").toPath()));
        ComponentIntegrity.verify(descriptor.versionDir());
    }

    @Test public void dataIsIsolatedByApplicationComponentAndVersion() throws Exception {
        ComponentDescriptor a1 = install(root("app-a"), "ocr", "1");
        ComponentDescriptor a2 = install(root("app-a"), "ocr", "2");
        ComponentDescriptor helper = install(root("app-a"), "helper", "1");
        ComponentDescriptor b1 = install(root("app-b"), "ocr", "1");
        ComponentDescriptor[] descriptors = {a1, a2, helper, b1};
        for (int index = 0; index < descriptors.length; index++) {
            write(new File(descriptors[index].dataDir(), "value"), "owner-" + index);
        }
        for (int index = 0; index < descriptors.length; index++) {
            assertEquals("owner-" + index, new String(Files.readAllBytes(new File(descriptors[index].dataDir(), "value").toPath()), java.nio.charset.StandardCharsets.UTF_8));
            for (int other = 0; other < index; other++) assertNotEquals(descriptors[other].dataDir(), descriptors[index].dataDir());
        }
    }

    @Test public void enumerationAndOldVersionGarbageCollectionKeepRuntimeDataSeparate() throws Exception {
        File root = root("gc-app");
        ComponentDescriptor old = install(root, "ocr", "1");
        ComponentDescriptor active = install(root, "ocr", "2");
        File oldState = new File(old.dataDir(), "state");
        File currentState = new File(active.dataDir(), "cache/state");
        write(oldState, "old-state"); write(currentState, "current-state");
        assertEquals(Arrays.asList("1", "2"), ComponentStore.versionNames(root, "ocr"));
        ComponentStore.ScanResult scan = ComponentStore.scan(root);
        assertEquals(Collections.singleton("ocr"), scan.activeById.keySet());
        assertTrue(scan.problems.toString(), scan.problems.isEmpty());
        assertTrue(scan.ignored.contains(".data"));
        ComponentGc.Plan plan = ComponentGc.plan(root, () -> "1000-2000 r-xp /system/lib64/libc.so\n", Collections.emptySet());
        assertEquals(Collections.singletonList(old.versionDir()), plan.delete);
        assertTrue(ComponentGc.apply(plan).failed.isEmpty());
        assertFalse(old.versionDir().exists());
        assertTrue(active.versionDir().isDirectory());
        assertEquals("old-state", new String(Files.readAllBytes(oldState.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("current-state", new String(Files.readAllBytes(currentState.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(Collections.singletonList("2"), ComponentStore.versionNames(root, "ocr"));
        ComponentIntegrity.verify(active.versionDir());
    }

    @Test public void writingRuntimeDataDoesNotHideImmutablePayloadTampering() throws Exception {
        File root = root("tamper-app");
        File zip = archive("ocr", "1", false);
        ComponentDescriptor descriptor = bootstrap(root, zip, "1").ensureDeclared("ocr");
        write(new File(descriptor.dataDir(), "cache/value"), "legitimate");
        write(descriptor.dexFile(), "tampered");
        try { ComponentExport.verifiedActive(root, "ocr"); fail("must reject changed DEX"); }
        catch (ComponentException error) { assertEquals("COMPONENT_EXPORT_INTEGRITY", error.code); }
        try { bootstrap(root, zip, "1").ensureDeclared("ocr"); fail("must reject changed DEX after restart"); }
        catch (ComponentException error) { assertEquals("BUNDLED_EXISTING_INVALID", error.code); }
    }

    @Test public void anExistingPayloadNamedDataRemainsImmutableAndIsNeverUsedAsTheWritableDirectory() throws Exception {
        File root = root("payload-data");
        ComponentDescriptor descriptor = ComponentInstaller.install(root, archive("ocr", "1", true), "ocr", false, "arm64-v8a").descriptor;
        File payload = new File(descriptor.versionDir(), "data/immutable.bin");
        write(new File(descriptor.dataDir(), "immutable.bin"), "mutable");
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(payload.toPath()));
        ComponentIntegrity.verify(descriptor.versionDir());
        assertEquals(descriptor.versionDir(), ComponentExport.verifiedActive(root, "ocr").versionDir());
        assertNotEquals(payload.getParentFile().getCanonicalFile(), descriptor.dataDir().getCanonicalFile());
    }
}
