package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A-03: manual ZIP installs (Flutter componentsFileInstall / MCP file_component_install) must honor
 * component.json's minAppVersion once the host supplies its appVersionCode. Omitted/zero
 * appVersionCode keeps the legacy "do not check" semantics for offline callers.
 */
public class ComponentInstallerMinAppVersionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private File root() { return new File(temporary.getRoot(), "components"); }

    private File archive(String version, int versionCode, int minAppVersion) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
        files.put("dex/classes.dex", ("dex\n035\0fixture-" + version).getBytes(StandardCharsets.UTF_8));
        files.put("assets/scripts/index.js", ("module.exports='" + version + "';").getBytes(StandardCharsets.UTF_8));
        JSONObject hashes = new JSONObject();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte value : digest.digest(file.getValue())) hex.append(String.format("%02x", value & 255));
            hashes.put(file.getKey(), hex.toString());
        }
        JSONObject manifest = new JSONObject().put("schema", 1).put("id", "ocr")
                .put("version", version).put("versionCode", versionCode)
                .put("minAppVersion", minAppVersion)
                .put("entry", new JSONObject().put("dex", "dex/classes.dex")
                        .put("class", "fixture.Registry").put("method", "loadDefault"))
                .put("native", new JSONObject().put("load", "none").put("libraries", new JSONArray()))
                .put("files", hashes);
        files.put("component.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
        File archive = temporary.newFile("ocr-" + version + "-min" + minAppVersion + "-" + System.nanoTime() + ".zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return archive;
    }

    private ComponentInstaller.InstallRequest request(File zip, int appVersionCode) {
        return new ComponentInstaller.InstallRequest(root(), zip).expectedId("ocr")
                .deviceAbi("arm64-v8a").appVersionCode(appVersionCode);
    }

    private static int componentDirectories(File root) {
        File[] children = root.listFiles();
        int count = 0;
        if (children != null) for (File child : children) if (child.isDirectory()) count++;
        return count;
    }

    @Test
    public void incompatibleMinAppVersionIsRejectedBeforeExtractionOrDirectoryCreation() throws Exception {
        File zip = archive("9.9.9", 999, 999999);
        try {
            ComponentInstaller.install(request(zip, 465));
            fail("minAppVersion=999999 must reject host appVersionCode=465");
        } catch (ComponentException expected) {
            assertEquals("COMPONENT_MIN_APP_VERSION", expected.code);
            assertTrue(expected.getMessage(), expected.getMessage().contains("999999"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("465"));
        }
        assertFalse(new File(root(), "ocr").exists());
        assertEquals(0, componentDirectories(root()));
        assertNull(ComponentStore.activeOrNull(root(), "ocr"));
    }

    @Test
    public void equalMinAppVersionIsAccepted() throws Exception {
        ComponentInstaller.Result result = ComponentInstaller.install(request(archive("9.9.9", 999, 465), 465));
        assertEquals("9.9.9", result.descriptor.version());
        assertEquals(465, result.descriptor.metadata().minAppVersion());
        assertEquals("9.9.9", ComponentStore.requireActive(root(), "ocr").version());
    }

    @Test
    public void hostNewerThanMinAppVersionIsAccepted() throws Exception {
        ComponentInstaller.Result result = ComponentInstaller.install(request(archive("9.9.9", 999, 465), 5000));
        assertEquals("9.9.9", result.descriptor.version());
    }

    @Test
    public void zeroMinAppVersionIsAcceptedRegardlessOfHostVersion() throws Exception {
        ComponentInstaller.Result result = ComponentInstaller.install(request(archive("9.9.9", 999, 0), 465));
        assertEquals(0, result.descriptor.metadata().minAppVersion());
        assertEquals("9.9.9", ComponentStore.requireActive(root(), "ocr").version());
    }

    @Test
    public void omittedHostVersionCodeKeepsLegacyInstallBehavior() throws Exception {
        File zip = archive("9.9.9", 999, 999999);
        assertEquals(0, new ComponentInstaller.InstallRequest(root(), zip).appVersionCode);
        ComponentInstaller.Result result = ComponentInstaller.install(root(), zip, "ocr", false, "arm64-v8a");
        assertEquals("9.9.9", result.descriptor.version());
    }

    @Test
    public void explicitZeroHostVersionCodeSkipsTheCheck() throws Exception {
        ComponentInstaller.Result result = ComponentInstaller.install(request(archive("9.9.9", 999, 999999), 0));
        assertEquals("9.9.9", result.descriptor.version());
    }

    @Test
    public void rejectedUpgradeKeepsExistingActiveAndCreatesNoNewDirectory() throws Exception {
        ComponentInstaller.install(request(archive("1.0.5", 6, 0), 465));
        try {
            ComponentInstaller.install(request(archive("9.9.9", 999, 999999), 465));
            fail("incompatible upgrade must be rejected");
        } catch (ComponentException expected) {
            assertEquals("COMPONENT_MIN_APP_VERSION", expected.code);
        }
        assertEquals("1.0.5", ComponentStore.requireActive(root(), "ocr").version());
        assertFalse(new File(root(), "ocr/9.9.9").exists());
        for (String name : new File(root(), "ocr").list()) {
            assertFalse("rejected install left " + name, name.startsWith(ComponentStore.TMP_PREFIX)
                    || name.startsWith(ComponentStore.TRASH_PREFIX));
        }
    }

    @Test
    public void rejectedReplacementLeavesTheExistingSameVersionIntact() throws Exception {
        ComponentInstaller.Result initial = ComponentInstaller.install(request(archive("9.9.9", 999, 0), 465));
        byte[] before = Files.readAllBytes(initial.descriptor.dexFile().toPath());
        try {
            ComponentInstaller.install(request(archive("9.9.9", 999, 999999), 465).replaceExisting(true));
            fail("incompatible replacement must be rejected");
        } catch (ComponentException expected) {
            assertEquals("COMPONENT_MIN_APP_VERSION", expected.code);
        }
        assertEquals("9.9.9", ComponentStore.requireActive(root(), "ocr").version());
        assertArrayEquals(before, Files.readAllBytes(initial.descriptor.dexFile().toPath()));
        ComponentIntegrity.verify(initial.descriptor.versionDir());
    }

    @Test
    public void existingIdentityChecksStillRunBeforeTheMinAppVersionCheck() throws Exception {
        File zip = archive("9.9.9", 999, 999999);
        try {
            ComponentInstaller.install(new ComponentInstaller.InstallRequest(root(), zip)
                    .expectedId("ocr").expectedVersion("1.0.0").appVersionCode(465));
            fail("expected version mismatch must still be reported first");
        } catch (ComponentException expected) {
            assertEquals("INSTALL_VERSION_MISMATCH", expected.code);
        }
        try {
            ComponentInstaller.install(new ComponentInstaller.InstallRequest(root(), zip)
                    .expectedId("apkbuilder").appVersionCode(465));
            fail("expected id mismatch must still be reported first");
        } catch (ComponentException expected) {
            assertEquals("INSTALL_ID_MISMATCH", expected.code);
        }
        assertEquals(0, componentDirectories(root()));
    }
}

