package com.stardust.autojs.components;

import com.stardust.autojs.components.ComponentRelease.Trust;
import com.stardust.autojs.components.ComponentMultiSourceDownloadTest.Reply;
import com.stardust.autojs.components.ComponentMultiSourceDownloadTest.Server;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class ComponentTransactionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    static KeyPair first, second;
    Trust trust;
    File root;
    private static final String ABI = "arm64-v8a";

    @BeforeClass public static void ephemeralKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        first = generator.generateKeyPair();
        second = generator.generateKeyPair();
    }

    @Before public void setup() throws Exception {
        root = temporary.newFolder("store");
        trust = new Trust().authorize("qa","first",hex(first.getPublic().getEncoded()),"camera","vision","extra")
                .authorize("qa","second",hex(second.getPublic().getEncoded()),"camera","vision","extra");
    }

    private static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder();
        for (byte x : bytes) b.append(String.format("%02x", x & 255));
        return b.toString();
    }

    private File zip(String id, int code) throws Exception {
        File file = new File(temporary.getRoot(), id + code + ".zip");
        if (file.exists()) return file;
        byte[] payload = (id + "-" + code).getBytes(StandardCharsets.UTF_8);
        JSONObject metadata = new JSONObject().put("schema",1).put("id",id).put("version","v"+code)
                .put("versionCode",code).put("minAppVersion",42)
                .put("entry",new JSONObject().put("dex","dex/classes.dex").put("class","fixture.Registry"))
                .put("files",new JSONObject().put("dex/classes.dex",hex(MessageDigest.getInstance("SHA-256").digest(payload))));
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            out.putNextEntry(new ZipEntry("component.json"));
            out.write(metadata.toString().getBytes(StandardCharsets.UTF_8)); out.closeEntry();
            out.putNextEntry(new ZipEntry("dex/classes.dex")); out.write(payload); out.closeEntry();
        }
        return file;
    }

    private JSONObject sign(JSONObject item) throws Exception {
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(("first".equals(item.getString("keyId")) ? first : second).getPrivate());
        signer.update(new ComponentRelease(item).canonical());
        return item.put("signature", hex(signer.sign()));
    }

    private JSONObject row(String id, int code, String... deps) throws Exception {
        File file = zip(id, code);
        JSONArray list = new JSONArray();
        for (String dep : deps) list.put(new JSONObject().put("id",dep).put("minCode",code).put("maxCode",code));
        return sign(new JSONObject().put("id",id).put("version","v"+code).put("versionCode",code)
                .put("url",file.getName()).put("sha256",ComponentInstaller.sha256(file)).put("sizeBytes",file.length())
                .put("minAppVersion",42).put("dataSchema",1).put("abi",ABI)
                .put("keyId",code == 1 ? "first" : "second").put("publisher","qa")
                .put("dependencies",list).put("signature",""));
    }

    private ComponentCatalogSources.Candidate candidate(String base, JSONObject... entries) throws Exception {
        JSONObject doc = new JSONObject().put("schema",1).put("components",new JSONArray(Arrays.asList(entries)));
        ComponentDownloader.Catalog c = ComponentDownloader.Catalog.parse(doc.toString());
        return new ComponentCatalogSources.Candidate(base,base,c.components.get(0),0,c);
    }

    private JSONObject unsigned(String id, int code) throws Exception {
        JSONObject item = row(id,code);
        for (String key : new String[]{"publisher","keyId","signature","dependencies","dataSchema"}) item.remove(key);
        return item;
    }

    private ComponentDownloader.Result download(Server server, JSONObject... rows) throws Exception {
        byte[] catalog = new JSONObject().put("schema",1).put("components",new JSONArray(Arrays.asList(rows)))
                .toString().getBytes(StandardCharsets.UTF_8);
        server.handler.set(request -> {
            if ("/components.json".equals(request.path)) return new Reply(catalog);
            if (!request.path.matches("/(camera|vision)[12][.]zip")) throw new AssertionError(request.path);
            try {
                return new Reply(Files.readAllBytes(new File(temporary.getRoot(),request.path.substring(1)).toPath()));
            } catch (IOException e) { throw new AssertionError(e); }
        });
        String url = server.url("/components.json");
        ComponentDownloader.setDefaultCatalogUrlForTests(url);
        try {
            return ComponentDownloader.downloadFromCatalog(root,url,"camera",ABI,60,null,false,trust);
        } finally { ComponentDownloader.setDefaultCatalogUrlForTests(null); }
    }

    private void expect(String reason, Runnable action) {
        try { action.run(); fail("expected " + reason); }
        catch (ComponentException e) { assertEquals(e.getMessage(),"COMPONENT_"+reason,e.code); }
    }

    private File stage(int version) throws Exception {
        File work = temporary.newFolder();
        for (String id : new String[]{"vision","camera"}) {
            ComponentInstaller.install(work, zip(id,version), id, false, ABI);
        }
        return work;
    }

    private List<ComponentRelease> releases(int version) throws Exception {
        return Arrays.asList(new ComponentRelease(row("vision",version)),
                new ComponentRelease(row("camera",version,"vision")));
    }

    private void update(int version) throws Exception {
        ComponentTransaction.activate(root,stage(version),"camera",releases(version),
                ComponentTransaction.snapshot(root).revision,ABI,60,trust,point -> { });
    }

    private void assertGroup(String version) {
        ComponentStore.ScanResult scan = ComponentStore.scan(root);
        assertEquals(2,scan.size());
        for (String id : new String[]{"camera","vision"}) {
            assertEquals(version,ComponentStore.requireActive(root,id).version());
            assertEquals(version,scan.activeById.get(id).version());
        }
    }

    @Test public void offlineUpgradeLegacyCatalogSameVersionTakeoverAndRemovalStaySafe() throws Exception {
        ComponentInstaller.install(root,zip("camera",1),"camera",false,ABI);
        assertFalse(trust.required("camera"));
        ComponentTransaction.checkPublisher(root,"camera","v1",trust);
        ComponentTransaction.requireLegacy(root,"camera",trust);
        try (Server server = new Server()) {
            assertTrue(download(server,unsigned("camera",2)).ok);
            assertEquals("v2",ComponentStore.requireActive(root,"camera").version());
            assertTrue(ComponentTransaction.snapshot(root).managed.isEmpty());
            assertEquals("COMPONENT_GROUP_DOWNGRADE",download(server,row("camera",1)).error);
            assertEquals("COMPONENT_SIGNATURE_INVALID",
                    download(server,unsigned("camera",2),row("camera",2).put("dataSchema",2)).error);
            assertTrue(ComponentTransaction.snapshot(root).managed.isEmpty());
            assertTrue(download(server,unsigned("camera",2),row("camera",2)).ok);
            ComponentTransaction.checkPublisher(root,"camera","v2",trust);
            assertTrue(ComponentTransaction.snapshot(root).managed.contains("camera"));
            assertEquals("COMPONENT_SIGNATURE_REQUIRED",download(server,unsigned("camera",1)).error);
            assertEquals("COMPONENT_SIGNATURE_REQUIRED",ComponentDownloader.download(root,"camera","v1",
                    server.url("/camera1.zip"),ComponentInstaller.sha256(zip("camera",1)),
                    zip("camera",1).length(),ABI,null).error);
            assertTrue(ComponentStore.deactivate(root,"camera"));
            File legacy = zip("camera",2);
            expect("SIGNATURE_REQUIRED", () -> ComponentInstaller.install(root,legacy,"camera",true,ABI));
            expect("SIGNATURE_REQUIRED", () -> ComponentTransaction.checkPublisher(root,"camera","v2",trust));
            assertEquals("COMPONENT_SIGNATURE_REQUIRED",download(server,unsigned("camera",2)).error);
            assertTrue(download(server,row("camera",2)).ok);
        }
    }

    @Test public void explicitEnforcementRejectsUnmigratedCacheAndCatalogForThisIdOnly() throws Exception {
        ComponentInstaller.install(root,zip("camera",1),"camera",false,ABI);
        trust.enforce("camera");
        expect("SIGNATURE_REQUIRED", () -> ComponentTransaction.checkPublisher(root,"camera","v1",trust));
        expect("SIGNATURE_REQUIRED", () -> ComponentTransaction.requireLegacy(root,"camera",trust));
        ComponentTransaction.requireLegacy(root,"vision",trust);
        try (Server server = new Server()) {
            assertEquals("COMPONENT_SIGNATURE_REQUIRED",download(server,unsigned("camera",1)).error);
            assertTrue(download(server,row("camera",1)).ok);
            ComponentTransaction.checkPublisher(root,"camera","v1",trust);
        }
    }

    @Test public void registeringAnotherKeyForOneIdDoesNotExpandEitherKeysScope() throws Exception {
        Trust scoped = new Trust().authorize("qa","first",hex(first.getPublic().getEncoded()),"camera")
                .authorize("qa","second",hex(second.getPublic().getEncoded()),"vision");
        scoped.verify(new ComponentRelease(row("camera",1)));
        scoped.verify(new ComponentRelease(row("vision",2)));
        ComponentRelease wrongKey = new ComponentRelease(row("vision",1));
        expect("UNTRUSTED", () -> scoped.verify(wrongKey));
        try { scoped.enforce("camera","unregistered"); fail("unregistered ID"); }
        catch (IllegalArgumentException expected) { assertFalse(scoped.required("camera")); }
    }

    private ComponentTransaction.RollbackPlan dependencyOnlyUpdate() throws Exception {
        JSONObject camera = row("camera",1,"vision");
        camera.getJSONArray("dependencies").getJSONObject(0).put("maxCode",2);
        sign(camera);
        try (Server server = new Server()) {
            assertTrue(download(server,camera,row("vision",1)).ok);
            String previous = ComponentTransaction.snapshot(root).revision;
            assertTrue(download(server,camera,row("vision",1),row("vision",2)).ok);
            ComponentTransaction.RollbackPlan plan = ComponentTransaction.rollbackPlan(root,"camera");
            assertEquals(previous,plan.targetRevision);
            assertEquals("v1",plan.currentVersions.get("camera"));
            assertEquals("v1",plan.targetVersions.get("camera"));
            assertEquals("v2",plan.currentVersions.get("vision"));
            assertEquals("v1",plan.targetVersions.get("vision"));
            return plan;
        }
    }

    @Test public void dependencyOnlyRollbackNeedsBothObservedSnapshotsAndRejectsReplay() throws Exception {
        ComponentTransaction.RollbackPlan plan = dependencyOnlyUpdate();
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollbackPlan(root,"vision"));
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,"camera","v1","v1",ABI,60,trust));
        ComponentGc.run(root,() -> "/system/lib.so",Collections.emptySet());
        ComponentTransaction.rollback(root,plan,ABI,60,trust);
        assertGroup("v1");
        expect("SIGNATURE_REQUIRED", () -> ComponentRuntime.requireRestartOnlyIfForeignVersionsMapped(
                root,"vision",ComponentStore.versionDir(root,"vision","v2")));
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        ComponentTransaction.RollbackPlan reverse = ComponentTransaction.rollbackPlan(root,"camera");
        assertEquals(plan.currentRevision,reverse.targetRevision);
        ComponentTransaction.rollback(root,reverse,ABI,60,trust);
        assertNotEquals(plan.currentRevision,ComponentTransaction.snapshot(root).revision);
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        assertEquals("v2",ComponentStore.requireActive(root,"vision").version());
    }

    @Test public void rollbackCannotSubstituteAnotherRevisionOrAnotherValidSignedRecord() throws Exception {
        ComponentTransaction.RollbackPlan plan = dependencyOnlyUpdate();
        File file = new File(root,".releases.json");
        JSONObject snapshot = new JSONObject(ComponentArchive.readText(file));
        snapshot.put("previousRevision","another-revision");
        ComponentAtomicFiles.writeText(file,snapshot.toString());
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        snapshot.put("previousRevision",plan.targetRevision);
        JSONArray previous = snapshot.getJSONArray("previous");
        for (int i = 0; i < previous.length(); ++i) {
            JSONObject release = previous.getJSONObject(i);
            if ("vision".equals(release.getString("id"))) sign(release.put("keyId","second"));
        }
        ComponentAtomicFiles.writeText(file,snapshot.toString());
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        assertEquals("v2",ComponentStore.requireActive(root,"vision").version());
    }

    @Test public void rollbackRefusesLiveLeasesAndRevokedDependencies() throws Exception {
        ComponentTransaction.RollbackPlan plan = dependencyOnlyUpdate();
        try (ComponentUseLease.Lease lease = ComponentUseLease.tryExclusiveForGc(root)) {
            assertNotNull(lease);
            expect("GROUP_BUSY", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        }
        try (ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root,"vision")) {
            assertNotNull(lease);
            expect("GROUP_BUSY", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        }
        trust.revokeArchive(ComponentInstaller.sha256(zip("vision",1)));
        expect("REVOKED", () -> ComponentTransaction.rollback(root,plan,ABI,60,trust));
        assertEquals(plan.currentRevision,ComponentTransaction.snapshot(root).revision);
    }

    @Test public void originalSnapshotWithoutManagedOrPreviousRevisionCanStillRollBack() throws Exception {
        dependencyOnlyUpdate();
        File file = new File(root,".releases.json");
        JSONObject state = new JSONObject(ComponentArchive.readText(file));
        state.remove("managed");
        state.remove("previousRevision");
        ComponentAtomicFiles.writeText(file,state.toString());
        expect("SIGNATURE_REQUIRED", () -> ComponentTransaction.requireLegacy(root,"vision",trust));
        ComponentTransaction.RollbackPlan plan = ComponentTransaction.rollbackPlan(root,"camera");
        ComponentTransaction.rollback(root,plan,ABI,60,trust);
        assertGroup("v1");
    }

    @Test public void changingMirrorAllowedButTamperPublisherScopeKeyRotationAndRevocationChecked() throws Exception {
        JSONObject item = row("camera",1,"vision");
        trust.verify(new ComponentRelease(item.put("url","https://mirror.invalid/other")));
        ComponentRelease forged = new ComponentRelease(item.put("minAppVersion",0));
        expect("SIGNATURE_INVALID", () -> trust.verify(forged));
        ComponentRelease wrongOwner = new ComponentRelease(row("unrelated",1));
        expect("UNTRUSTED", () -> trust.verify(wrongOwner));
        ComponentRelease next = new ComponentRelease(row("camera",2));
        ComponentRelease old = new ComponentRelease(row("camera",1));
        trust.revokeKey("qa","first");
        trust.verify(next);
        expect("REVOKED", () -> trust.verify(old));
        trust.revokeArchive(next.sha256);
        expect("REVOKED", () -> trust.verify(next));
    }

    @Test public void dependenciesSortedAndVersionConflictsRejectedBeforeIO() throws Exception {
        JSONObject release = row("camera",1,"vision");
        ComponentCatalogSources.Candidate planned = candidate("unused",release,row("vision",1));
        assertEquals("vision", ComponentRelease.plan(planned,trust,ABI,60).get(0).id);
        ComponentCatalogSources.Candidate cycle = candidate("unused",release,row("vision",1,"camera"));
        expect("DEPENDENCY_CYCLE", () -> ComponentRelease.plan(cycle,trust,ABI,60));
        ComponentCatalogSources.Candidate missing = candidate("unused",release,row("vision",2));
        expect("DEPENDENCY_MISSING", () -> ComponentRelease.plan(missing,trust,ABI,60));
        expect("HOST_INCOMPATIBLE", () -> ComponentRelease.plan(planned,trust,ABI,41));
        expect("ABI_INCOMPATIBLE", () -> ComponentRelease.plan(planned,trust,"x86",60));
        JSONObject extra = row("extra",1,"vision");
        extra.getJSONArray("dependencies").getJSONObject(0).put("minCode",2).put("maxCode",2);
        ComponentCatalogSources.Candidate conflict = candidate("unused",row("camera",1,"vision","extra"),
                sign(extra),row("vision",1),row("vision",2));
        expect("DEPENDENCY_CONFLICT", () -> ComponentRelease.plan(conflict,trust,ABI,60));
    }

    @Test public void loopbackCatalogInstallsGroupAndHttpFailureKeepsEveryOldVersion() throws Exception {
        try (Server server = new Server()) {
            server.handler.set(request -> {
                if (request.path.matches("/(camera|vision)[12][.]zip") && !request.path.equals("/camera2.zip")) {
                    try {
                        return new Reply(Files.readAllBytes(new File(temporary.getRoot(), request.path.substring(1)).toPath()));
                    } catch (java.io.IOException ex) { throw new AssertionError(ex); }
                }
                Reply unavailable = new Reply(new byte[0]);
                unavailable.status = 503;
                return unavailable;
            });
            String base = server.url("/components.json");
            ComponentDownloader.Result ok = ComponentTransaction.download(root,
                    candidate(base,row("camera",1,"vision"),row("vision",1)),ABI,60,null,trust);
            assertTrue(ok.message,ok.ok);
            assertTrue(ok.shaVerified);
            assertGroup("v1");
            ComponentDownloader.Result fail = ComponentTransaction.download(root,
                    candidate(base,row("camera",2,"vision"),row("vision",2)),ABI,60,null,trust);
            assertFalse(fail.ok);
            assertGroup("v1");
            File saved = ComponentDownloader.verifiedZipFile(root, "vision", "v2");
            assertTrue(saved.isFile());
            byte[] camera = Files.readAllBytes(zip("camera", 2).toPath());
            server.handler.set(request -> new Reply("/camera2.zip".equals(request.path) ? camera : new byte[0]));
            ComponentDownloader.Result retry = ComponentTransaction.download(root,
                    candidate(base,row("camera",2,"vision"),row("vision",2)),ABI,60,null,trust);
            assertTrue(retry.message, retry.ok);
            assertEquals(camera.length, retry.bytes);
            assertFalse(saved.exists());
            assertGroup("v2");
        }
    }

    @Test public void retryUsesTheSignedArchivePrefixFromAnAbandonedStagingArea() throws Exception {
        byte[] archive = Files.readAllBytes(zip("camera", 1).toPath());
        int prefix = archive.length / 2;
        try (Server server = new Server()) {
            String base = server.url("/components.json");
            ComponentCatalogSources.Candidate group = candidate(base, row("camera", 1));
            server.handler.set(request -> {
                Reply truncated = new Reply(Arrays.copyOf(archive, prefix));
                truncated.declared = archive.length;
                return truncated;
            });
            ComponentDownloader.Result interrupted = ComponentTransaction.download(root, group, ABI, 60, null, trust);
            assertFalse(interrupted.ok);
            assertNull(ComponentStore.activeVersionOrNull(root, "camera"));
            assertEquals(0, root.list((dir, name) -> name.startsWith(".prepare-")).length);
            File partial = ComponentDownloader.partialFile(root, "camera", "v1");
            assertEquals(prefix, partial.length());
            server.handler.set(request -> {
                if (!("bytes=" + prefix + "-").equals(request.range)) return new Reply(new byte[0]);
                Reply resumed = new Reply(Arrays.copyOfRange(archive, prefix, archive.length));
                resumed.status = 206;
                resumed.contentRange = "bytes " + prefix + "-" + (archive.length - 1) + "/" + archive.length;
                return resumed;
            });
            ComponentDownloader.Result result = ComponentTransaction.download(root, group, ABI, 60, null, trust);
            assertTrue(result.message, result.ok && result.shaVerified);
            assertEquals(archive.length - prefix, result.bytes);
            assertEquals("v1", ComponentStore.activeVersionOrNull(root, "camera"));
            assertFalse(partial.exists());
        }
    }

    @Test public void everyCrashPointResolvesToOneWholeGroupAndRebuildsMirrors() throws Exception {
        for (String stage : new String[]{"verified", "moved:vision", "moved:camera", "committed"}) {
            root = temporary.newFolder();
            update(1);
            String expected = stage.equals("committed") ? "v2" : "v1";
            try {
                ComponentTransaction.activate(root,stage(2),"camera",releases(2),
                        ComponentTransaction.snapshot(root).revision,ABI,60,trust,
                        point -> { if (stage.equals(point)) throw new IllegalStateException("kill"); });
                fail();
            } catch (IllegalStateException e) { assertEquals("kill",e.getMessage()); }
            assertGroup(expected);
            ComponentGc.run(root,() -> "/system/lib.so",Collections.emptySet());
            assertGroup(expected);
            assertEquals(expected,ComponentStore.markerVersion(root,"vision",null));
            assertEquals(expected,ComponentStore.markerVersion(root,"camera",null));
        }
    }

    @Test public void insufficientDiskSpaceKeepsOldSetAndNoPreparationLease() throws Exception {
        update(1);
        File tiny = new File(root.getPath()) {
            @Override public long getUsableSpace() { return 0; }
        };
        ComponentCatalogSources.Candidate next = candidate("unused",row("camera",2,"vision"),row("vision",2));
        ComponentDownloader.Result result = ComponentTransaction.download(tiny,next,ABI,60,null,trust);
        assertFalse(result.ok);
        assertEquals(ComponentDownloader.CODE_DISK_FULL,result.error);
        assertGroup("v1");
        assertEquals(0,root.list((dir,name) -> name.startsWith(".prepare-")).length);
    }

    @Test public void rollbackRevalidatesExpectedVersionSchemaSignaturesAndPayload() throws Exception {
        update(1);
        update(2);
        assertGroup("v2");
        ComponentGc.run(root,() -> "/system/lib.so",Collections.emptySet());
        expect("ROLLBACK_CONFLICT", () -> ComponentTransaction.rollback(root,"camera","v3","v1",ABI,60,trust));
        expect("DEPENDENCY_IN_USE", () -> ComponentStore.deactivate(root,"vision"));
        ComponentTransaction.rollback(root,"camera","v2","v1",ABI,60,trust);
        assertGroup("v1");
        ComponentTransaction.rollback(root,"camera","v1","v2",ABI,60,trust);
        Files.write(new File(root,"vision/v1/dex/classes.dex").toPath(),new byte[]{0});
        expect("GROUP_INTEGRITY", () -> ComponentTransaction.rollback(root,"camera","v2","v1",ABI,60,trust));
        trust.revokeKey("qa","first");
        expect("REVOKED", () -> ComponentTransaction.rollback(root,"camera","v2","v1",ABI,60,trust));
        assertGroup("v2");
    }

    @Test public void staleConcurrentCommitAndUnsignedOverwriteCannotWin() throws Exception {
        update(1);
        File work = stage(2);
        List<ComponentRelease> group = releases(2);
        String old = ComponentTransaction.snapshot(root).revision;
        update(3);
        expect("GROUP_CONFLICT", () -> ComponentTransaction.activate(root,work,"camera",group,old,
                ABI,60,trust,p -> { }));
        File unsigned = zip("camera",4);
        expect("SIGNATURE_REQUIRED", () -> ComponentInstaller.install(root,unsigned,"camera",true,ABI));
        assertGroup("v3");
    }

    @Test public void rollbackStopsAtDataMigrationAndCorruptRecordNeverFallsBackToMirror() throws Exception {
        update(1);
        JSONObject changed = row("camera",2,"vision").put("dataSchema",2);
        List<ComponentRelease> batch = Arrays.asList(new ComponentRelease(row("vision",2)),new ComponentRelease(sign(changed)));
        ComponentTransaction.activate(root,stage(2),"camera",batch,ComponentTransaction.snapshot(root).revision,
                ABI,60,trust,p -> { });
        expect("ROLLBACK_SCHEMA", () -> ComponentTransaction.rollback(root,"camera","v2","v1",ABI,60,trust));
        assertGroup("v2");
        Files.write(new File(root,".releases.json").toPath(),new byte[]{0});
        expect("GROUP_CORRUPT", () -> ComponentStore.requireActive(root,"camera"));
    }
}
