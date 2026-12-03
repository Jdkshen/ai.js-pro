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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

/** Real installer/download entry points: version mismatches cannot commit or downgrade active. */
public class ComponentDownloadVersionSafetyTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private File root() { return new File(temporary.getRoot(),"components"); }

    private File archive(String version,int code,String content) throws Exception {
        Map<String,byte[]> files=new LinkedHashMap<>();
        files.put("dex/classes.dex",("dex\n035\0"+content).getBytes(StandardCharsets.UTF_8));
        files.put("assets/scripts/index.js",("module.exports='"+content+"';").getBytes(StandardCharsets.UTF_8));
        JSONObject hashes=new JSONObject();
        for(Map.Entry<String,byte[]> file:files.entrySet()) {
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder hex=new StringBuilder();
            for(byte b:digest.digest(file.getValue())) hex.append(String.format("%02x",b&255));
            hashes.put(file.getKey(),hex.toString());
        }
        JSONObject manifest=new JSONObject().put("schema",1).put("id","ocr").put("version",version).put("versionCode",code)
                .put("entry",new JSONObject().put("dex","dex/classes.dex").put("class","fixture.Registry").put("method","loadDefault"))
                .put("native",new JSONObject().put("load","none").put("libraries",new JSONArray())).put("files",hashes);
        files.put("component.json",manifest.toString().getBytes(StandardCharsets.UTF_8));
        File archive=temporary.newFile("package-"+System.nanoTime()+".zip");
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(archive))) {
            for(Map.Entry<String,byte[]> file:files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));zip.write(file.getValue());zip.closeEntry();
            }
        }
        return archive;
    }

    private ComponentInstaller.InstallRequest request(File zip,String version,int code) {
        return new ComponentInstaller.InstallRequest(root(),zip).expectedId("ocr")
                .expectedVersion(version).expectedVersionCode(code).preserveNewer(true);
    }

    @Test public void wrongArchiveVersionFailsBeforeDirectoryOrActiveChanges() throws Exception {
        ComponentInstaller.install(request(archive("1.0.5",6,"old"),"1.0.5",6));
        try { ComponentInstaller.install(request(archive("1.0.6",7,"wrong"),"1.0.7",8)); fail("wrong catalog version must fail"); }
        catch(ComponentException expected) { assertEquals("INSTALL_VERSION_MISMATCH",expected.code); }
        assertEquals("1.0.5",ComponentStore.requireActive(root(),"ocr").version());
        assertFalse(new File(root(),"ocr/1.0.6").exists());
        assertFalse(new File(root(),"ocr/1.0.7").exists());
    }

    @Test public void wrongArchiveVersionCodeFailsBeforeActivation() throws Exception {
        ComponentInstaller.install(request(archive("1.0.5",6,"old"),"1.0.5",6));
        try { ComponentInstaller.install(request(archive("1.0.6",7,"wrong-code"),"1.0.6",99)); fail("wrong catalog code must fail"); }
        catch(ComponentException expected) { assertEquals("INSTALL_VERSION_CODE_MISMATCH",expected.code); }
        assertEquals("1.0.5",ComponentStore.requireActive(root(),"ocr").version());
        assertFalse(new File(root(),"ocr/1.0.6").exists());
    }

    @Test public void finalInstallLockPreservesANewerReleaseEvenWhenRepairWasRequested() throws Exception {
        ComponentInstaller.install(request(archive("1.0.7",8,"new"),"1.0.7",8));
        ComponentInstaller.Result kept=ComponentInstaller.install(request(archive("1.0.5",6,"old"),"1.0.5",6).replaceExisting(true));
        assertEquals("1.0.7",kept.descriptor.version());assertEquals(8,kept.descriptor.metadata().versionCode());
        assertEquals(0,kept.extractedFiles);assertFalse(new File(root(),"ocr/1.0.5").exists());
        assertEquals("1.0.7",ComponentStore.requireActive(root(),"ocr").version());
    }

    @Test public void sameReleaseRepairStillReplacesDamagedFiles() throws Exception {
        ComponentInstaller.Result first=ComponentInstaller.install(request(archive("1.0.7",8,"initial"),"1.0.7",8));
        Files.write(first.descriptor.dexFile().toPath(),"damaged".getBytes(StandardCharsets.UTF_8));
        ComponentInstaller.Result repaired=ComponentInstaller.install(request(archive("1.0.7",8,"repaired"),"1.0.7",8).replaceExisting(true));
        assertTrue(repaired.replaced);
        assertTrue(new String(Files.readAllBytes(repaired.descriptor.dexFile().toPath()),StandardCharsets.UTF_8).contains("repaired"));
        ComponentIntegrity.verify(repaired.descriptor.versionDir());
    }

    @Test public void staleCatalogCannotReactivateAnOlderCachedDirectoryOrClaimRemoteVersion() throws Exception {
        File old=archive("1.0.5",6,"old");
        ComponentInstaller.install(request(old,"1.0.5",6));
        ComponentInstaller.install(request(archive("1.0.7",8,"new"),"1.0.7",8));
        ComponentDownloader.Request stale=ComponentDownloader.Request.of("ocr","1.0.5","http://127.0.0.1:1/must-not-download",
                ComponentInstaller.sha256(old),old.length()).versionCode(6).deviceAbi("arm64-v8a").allowReplace(true);
        ComponentDownloader.Result result=ComponentDownloader.download(root(),stale,null);
        assertTrue(result.summary(),result.ok);assertTrue(result.fromCache);assertFalse(result.shaVerified);assertEquals(0,result.bytes);
        assertEquals("1.0.7",result.version);assertEquals(8,result.versionCode);
        assertEquals(ComponentStore.requireActive(root(),"ocr").versionDir(),result.dir);
        assertTrue(result.warnings.toString().contains("保留"));
        assertEquals(8,new JSONObject(result.toJson()).getInt("versionCode"));
    }

    @Test public void omittedCatalogVersionCodeRemainsCompatibleButExplicitZeroIsDeclared() throws Exception {
        JSONObject entry=new JSONObject().put("id","ocr").put("version","1.0.7").put("url","ocr.zip")
                .put("sha256",String.format("%064d",0)).put("sizeBytes",100);
        JSONObject catalog=new JSONObject().put("schema",1).put("components",new JSONArray().put(entry));
        assertFalse(ComponentDownloader.Catalog.parse(catalog.toString()).entryOrNull("ocr").versionCodeDeclared);
        entry.put("versionCode",0);
        assertTrue(ComponentDownloader.Catalog.parse(catalog.toString()).entryOrNull("ocr").versionCodeDeclared);
        assertNull(ComponentDownloader.Request.of("ocr","1.0.7","http://localhost/ocr.zip",String.format("%064d",0),100).versionCode);
    }
}
