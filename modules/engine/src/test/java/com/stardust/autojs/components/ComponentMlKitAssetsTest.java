package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class ComponentMlKitAssetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private ComponentDescriptor installed(String version, boolean mlkit) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("dex/classes.dex", "dex\n035\0fixture".getBytes(StandardCharsets.UTF_8));
        files.put("lib/arm64-v8a/libppocr.so", new byte[]{1, 2});
        JSONArray libraries = new JSONArray().put("libppocr.so");
        if (mlkit) {
            files.put("lib/arm64-v8a/"+ComponentMlKitAssets.LIBRARY, new byte[]{3, 4});
            files.put("assets/"+ComponentMlKitAssets.PROBE, "actual-model-bytes".getBytes(StandardCharsets.UTF_8));
            libraries.put(ComponentMlKitAssets.LIBRARY);
        }
        JSONObject hashes = new JSONObject();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            StringBuilder hex = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-256").digest(file.getValue())) hex.append(String.format("%02x",value&255));
            hashes.put(file.getKey(), hex.toString());
        }
        JSONObject manifest = new JSONObject().put("schema",1).put("id","ocr").put("version",version)
                .put("entry",new JSONObject().put("dex","dex/classes.dex").put("class","fixture.Ocr").put("method","loadDefault"))
                .put("native",new JSONObject().put("load","host").put("abi","arm64-v8a").put("libraries",libraries))
                .put("files",hashes);
        files.put("component.json",manifest.toString().getBytes(StandardCharsets.UTF_8));
        File archive = temporary.newFile(version+".zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey())); zip.write(file.getValue()); zip.closeEntry();
            }
        }
        return ComponentInstaller.install(new File(temporary.getRoot(),"components"),archive,"ocr",false,"arm64-v8a").descriptor;
    }

    @Test public void ppOnlyComponentCannotPretendMlkitIsReady() throws Exception {
        ComponentDescriptor ppOnly = installed("1.0.1", false);
        try { ComponentMlKitAssets.requirePayload(ppOnly); fail("must reject missing actual MLKit payload"); }
        catch (ComponentException expected) { assertEquals("OCR_MLKIT_COMPONENT_UPGRADE_REQUIRED", expected.code); }
    }

    @Test public void verifiedMlkitAssetsBecomeARealReadableUncompressedAssetArchive() throws Exception {
        ComponentDescriptor complete = installed("1.0.2", true);
        ComponentMlKitAssets.requirePayload(complete);
        File archive = ComponentMlKitAssets.legacyAssetArchive(complete, temporary.newFolder("code-cache"));
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry model = zip.getEntry("assets/"+ComponentMlKitAssets.PROBE);
            assertNotNull(model); assertEquals(ZipEntry.STORED, model.getMethod());
            try (java.io.InputStream input = zip.getInputStream(model)) {
                assertEquals("actual-model-bytes",new String(input.readAllBytes(),StandardCharsets.UTF_8));
            }
            assertNull("data archive must not contain an SDK DEX",zip.getEntry("dex/classes.dex"));
        }
    }
}
