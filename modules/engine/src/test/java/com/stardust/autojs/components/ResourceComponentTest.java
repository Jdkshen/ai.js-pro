package com.stardust.autojs.components;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class ResourceComponentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String MODEL = "models/yolo26_160.onnx";
    private static final String TEMPLATE = "assets/template.apk";
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private JSONObject manifest(String id, String path) throws Exception {
        return new JSONObject().put("schema", 1).put("id", id).put("version", "1.0.0")
                .put("versionCode", 1).put("resource", path).put("files", new JSONObject().put(path, SHA));
    }
    private File zip(JSONObject manifest, String value, boolean extra) throws Exception {
        File archive = temporary.newFile();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
            out.putNextEntry(new ZipEntry("component.json"));
            out.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            out.putNextEntry(new ZipEntry(manifest.getString("resource")));
            out.write(value.getBytes(StandardCharsets.UTF_8));
            if (extra) {
                out.putNextEntry(new ZipEntry("dex/classes.dex"));
                out.write(1);
            }
        }
        return archive;
    }
    @Test public void standaloneModelUsesTemplatePinNotBusinessPackageVersion() throws Exception {
        int version = OnDemandAssets.pinnedRuntimeVersion("yolo-sample", true, 1, 1768);
        assertEquals(1768, version);
        assertEquals(1768, OnDemandAssets.pinnedRuntimeVersion("yolo-sample", true, 9999, 1768));
        assertEquals(1, OnDemandAssets.pinnedRuntimeVersion("yolo-sample", false, 1, 1768));
        assertEquals(1, OnDemandAssets.pinnedRuntimeVersion("apk-template", true, 1, 1807));
        File root = temporary.newFolder();
        File archive = zip(manifest("yolo-sample", MODEL).put("minAppVersion", 1768), "abc", false);
        ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, archive)
                .expectedId("yolo-sample").appVersionCode(version).deviceAbi("arm64-v8a"));
        assertNotNull(ComponentStore.activeOrNull(root, "yolo-sample"));
    }

    @Test public void realInstallerAndVersionLock() throws Exception {
        for (String id : new String[]{"apk-template","yolo-sample"}) {
            File root = temporary.newFolder();
            String path = id.equals("apk-template") ? TEMPLATE : MODEL;
            JSONObject json = manifest(id, path);
            ComponentInstaller.install(root, zip(json, "abc", false), id, false, "arm64-v8a");
            ComponentDescriptor active = ComponentStore.requireActive(root, id);
            assertEquals(path, ComponentMetadata.parse(active.metadata().toJsonString()).manifest().resource);
            JSONObject lock = json.put("resourceBytes", 3).put("resourceSha256", SHA);
            File payload = OnDemandAssets.resolve(active, lock, true);
            assertNotNull(payload);
            assertNull(OnDemandAssets.resolve(active, lock.put("versionCode", 2), true));
            Files.write(payload.toPath(), "xyz".getBytes(StandardCharsets.UTF_8));
            assertNull(OnDemandAssets.resolve(active, lock.put("versionCode", 1), true));
        }
    }
    @Test public void reuseOlderModelBytesOnlyAfterFullVerification() throws Exception {
        for (String id : new String[]{"yolo-sample", "apk-template"}) {
            File root = temporary.newFolder();
            String path = id.equals("yolo-sample") ? MODEL : TEMPLATE;
            JSONObject spec = manifest(id, path);
            ComponentInstaller.install(root, zip(spec, "abc", false), id, false, "arm64-v8a");
            ComponentDescriptor active = ComponentStore.requireActive(root, id);
            spec.put("version", "1.0.1").put("versionCode", 2)
                    .put("resourceBytes", 3).put("resourceSha256", SHA);
            assertNull(OnDemandAssets.resolve(active, spec, false));
            File file = OnDemandAssets.resolveForUse(active, spec);
            if (MODEL.equals(path)) {
                assertNotNull(file);
                assertEquals("1.0.0", ComponentStore.requireActive(root, id).version());
                assertNull(OnDemandAssets.resolveForUse(active, spec.put("id", "apk-template")));
                spec.put("id", id);
                assertNull(OnDemandAssets.resolveForUse(active, spec.put("resourceBytes", 4)));
                spec.put("resourceBytes", 3);
                Files.write(file.toPath(), "xyz".getBytes(StandardCharsets.UTF_8));
                assertNull(OnDemandAssets.resolveForUse(active, spec));
            } else {
                assertNull(file);
            }
        }
    }

    @Test public void rejectsUndeclaredFilesAndBadHashes() throws Exception {
        for (boolean extra : new boolean[]{false,true}) {
            File root = temporary.newFolder();
            File archive = zip(manifest("yolo-sample", MODEL), extra ? "abc" : "xyz", extra);
            try {
                ComponentInstaller.install(root, archive, "yolo-sample", false, "arm64-v8a");
                fail("unexpected activation");
            } catch (ComponentException expected) {
                assertNull(ComponentStore.activeOrNull(root, "yolo-sample"));
            }
        }
    }
    @Test public void reservesResourceIdsAndRejectsCode() throws Exception {
        for (JSONObject bad : new JSONObject[]{
                manifest("ocr", MODEL), manifest("apk-template", MODEL), manifest("yolo-sample", "../bad"),
                manifest("apk-template", TEMPLATE).put("entry", new JSONObject().put("class","example.Loader")),
                manifest("yolo-sample", MODEL).put("native", new JSONObject()),
                manifest("yolo-sample", MODEL).put("files",new JSONObject())}) {
            try { ComponentMetadata.parse(bad.toString()); fail("expected rejection: " + bad); }
            catch (ComponentManifest.InvalidManifestException expected) { assertNotNull(expected.getMessage()); }
        }
    }
}
