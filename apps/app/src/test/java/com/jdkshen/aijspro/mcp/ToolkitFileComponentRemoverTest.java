package com.jdkshen.aijspro.mcp;

import com.stardust.autojs.components.ComponentException;
import com.stardust.autojs.components.ComponentProvisionState;
import com.stardust.autojs.components.ComponentUseLease;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class ToolkitFileComponentRemoverTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File root() throws Exception { return temp.newFolder("components"); }
    private File put(File root, String relative, String value) throws Exception {
        File file = new File(root, relative);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        Files.write(file.toPath(), value.getBytes(StandardCharsets.UTF_8));
        return file;
    }
    private File payload(File root, String id, String version, boolean active) throws Exception {
        File file = put(root, id + "/" + version + "/assets/payload", "payload");
        if (active) put(root, id + "/active", version);
        return file;
    }
    private void code(String expected, Runnable action) {
        ComponentException error = assertThrows(ComponentException.class, action::run);
        assertEquals(error.getMessage(), expected, error.code);
    }

    @Test public void removesAllVersionsAndTemporaryEntriesButKeepsOtherComponentsAndProjects() throws Exception {
        File root = root();
        File first = payload(root, "own", "1.0", true);
        File second = payload(root, "own", "2.0", false);
        File staging = put(root, "own/.tmp-install/assets/item", "temp");
        File other = payload(root, "other", "1.0", true);
        File project = temp.newFile("main.js");
        AtomicInteger cleared = new AtomicInteger();
        JSONObject result = ToolkitFileComponentRemover.remove(root, "own", cleared::incrementAndGet);
        assertFalse(result.getBoolean("installed"));
        assertEquals(2, result.getInt("removedCount"));
        assertTrue(result.getLong("removedBytes") > 0);
        assertFalse(first.exists()); assertFalse(second.exists()); assertFalse(staging.exists());
        assertFalse(new File(root, "own/active").exists());
        assertTrue(other.isFile()); assertTrue(project.isFile()); assertEquals(1, cleared.get());
        assertTrue(new File(root, "own/.auto.lock").isFile());
        JSONObject status = ComponentProvisionState.read(root, "own");
        assertEquals("idle", status.getString("state"));
        assertFalse(status.getBoolean("installed"));
        assertTrue(ToolkitFileComponentRemover.isRemovalShell(root, "own"));
        assertFalse(ToolkitFileComponentRemover.hasLocalFiles(root, "own"));
        assertTrue(ToolkitFileComponentRemover.hasLocalFiles(root, "other"));
        assertFalse(ToolkitFileComponentRemover.isRemovalShell(root, "other"));
    }

    @Test public void removesInactiveVersionsAndRepeatRemovalIsIdempotent() throws Exception {
        File root = root(); File payload = payload(root, "own", "1.0", false);
        assertEquals(1, ToolkitFileComponentRemover.remove(root, "own", null).getInt("removedCount"));
        assertFalse(payload.exists());
        JSONObject second = ToolkitFileComponentRemover.remove(root, "own", null);
        assertFalse(second.getBoolean("removed")); assertEquals(0, second.getInt("removedCount"));
    }

    @Test public void missingRootIsCreatedAndDoesNotReportInUse() throws Exception {
        File root = new File(temp.getRoot(), "components");
        assertFalse(root.exists());
        assertEquals(0, ToolkitFileComponentRemover.remove(root, "own", null).getInt("removedCount"));
    }

    @Test public void removalShellIsNotHiddenAfterReinstallOrDownloadFailure() throws Exception {
        File root = root(); payload(root, "own", "1", true);
        ToolkitFileComponentRemover.remove(root, "own", null);
        assertTrue(ToolkitFileComponentRemover.isRemovalShell(root,"own"));
        payload(root,"own","2",true);
        assertFalse(ToolkitFileComponentRemover.isRemovalShell(root,"own"));
        ToolkitFileComponentRemover.remove(root,"own",null);
        try (ComponentProvisionState.Lease lease=ComponentProvisionState.tryAcquire(root,"own")) {
            ComponentProvisionState.write(root,"own",new JSONObject().put("state","failed").put("installed",false),lease);
        }
        assertFalse(ToolkitFileComponentRemover.isRemovalShell(root,"own"));
    }

    @Test public void invalidIdsCannotEscapeTheStore() throws Exception {
        File root = root();
        for (String id : new String[]{"../own", "", ".", ".hidden", "one/two", "own..old", "/absolute"}) {
            code("COMPONENT_BAD_ID", () -> ToolkitFileComponentRemover.remove(root, id, null));
        }
        assertEquals(0, root.listFiles().length);
    }

    @Test public void removableNamesMatchComponentDownloadRules() throws Exception {
        File root = root();
        for (String id : new String[]{"_abc", "-abc", String.format(java.util.Locale.ROOT, "%081d", 1)}) {
            File installed = payload(root, id, "1", true);
            assertTrue(ToolkitFileComponentRemover.hasLocalFiles(root, id));
            assertEquals(1, ToolkitFileComponentRemover.remove(root, id, null).getInt("removedCount"));
            assertFalse(installed.exists());
            assertTrue(ToolkitFileComponentRemover.isRemovalShell(root, id));
        }
    }

    @Test public void autoWorkerPreventsDeletionWithoutClearingActive() throws Exception {
        File root = root(); File payload = payload(root, "own", "1.0", true);
        try (ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root, "own")) {
            assertNotNull(lease);
            code("COMPONENT_BUSY", () -> ToolkitFileComponentRemover.remove(root, "own", null));
            assertTrue(payload.isFile()); assertTrue(new File(root, "own/active").isFile());
        }
    }

    @Test public void downloadAndInstallLocksReturnBusyImmediately() throws Exception {
        File root = root(); File payload = payload(root, "own", "1.0", true);
        for (String name : new String[]{".download.lock", ".install.lock"}) {
            try (RandomAccessFile handle = new RandomAccessFile(new File(root, name), "rw");
                 FileLock lock = handle.getChannel().lock()) {
                long started = System.nanoTime();
                code("COMPONENT_BUSY", () -> ToolkitFileComponentRemover.remove(root, "own", null));
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1000);
                assertTrue(payload.isFile()); assertTrue(new File(root, "own/active").isFile());
            }
        }
    }

    @Test public void loadedComponentLeasePreventsDeletion() throws Exception {
        File root = root(); File payload = payload(root, "own", "1.0", true);
        ComponentUseLease.retainForProcess(root);
        code("COMPONENT_IN_USE", () -> ToolkitFileComponentRemover.remove(root, "own", null));
        assertTrue(payload.isFile()); assertTrue(new File(root, "own/active").isFile());
    }

    @Test public void locksAreReleasedAfterSuccessfulRemovalForReinstall() throws Exception {
        File root = root(); payload(root, "own", "1.0", true);
        ToolkitFileComponentRemover.remove(root, "own", null);
        try (ComponentUseLease.Lease runtime = ComponentUseLease.tryExclusiveForGc(root);
             ComponentProvisionState.Lease auto = ComponentProvisionState.tryAcquire(root, "own");
             RandomAccessFile file = new RandomAccessFile(new File(root, ".install.lock"), "rw");
             FileLock install = file.getChannel().tryLock()) {
            assertNotNull(runtime); assertNotNull(auto); assertNotNull(install);
        }
    }

    @Test public void completeCacheOwnershipUsesManifestRatherThanAmbiguousIdPrefix() throws Exception {
        File root = root(); payload(root, "foo", "bar-1", true);
        File owned = archive(root, ".download-foo-2.zip", "foo", "2");
        File ownedPart = archive(root, ".download-foo-3.part", "foo", "3");
        File ownedIdentity = put(root, ownedPart.getName() + ".identity", "hash|size");
        File other = archive(root, ".download-foo-bar-1.zip", "foo-bar", "1");
        File incomplete = put(root, ".download-foo-4.part", "incomplete");
        File incompleteIdentity = put(root, incomplete.getName() + ".identity", "hash|size");
        JSONObject result = ToolkitFileComponentRemover.remove(root, "foo", null);
        assertFalse(owned.exists()); assertFalse(ownedPart.exists()); assertFalse(ownedIdentity.exists());
        assertTrue(other.isFile()); assertTrue(incomplete.isFile()); assertTrue(incompleteIdentity.isFile());
        assertEquals(3, result.getInt("cacheRemovedCount"));
        assertEquals(1, result.getInt("cacheRetainedCount"));
        assertEquals(1, result.getJSONArray("warnings").length());
    }

    @Test public void componentDirectorySymlinkIsRejectedAndItsTargetSurvives() throws Exception {
        File root = root(); File outside = temp.newFolder("outside");
        File victim = put(outside, "important", "keep");
        link(new File(root, "own").toPath(), outside.toPath());
        code("COMPONENT_UNSAFE_PATH", () -> ToolkitFileComponentRemover.remove(root, "own", null));
        assertEquals("keep", new String(Files.readAllBytes(victim.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void nestedSymlinkIsDeletedWithoutFollowingIt() throws Exception {
        File root = root(); payload(root, "own", "1", true);
        File outside = temp.newFolder("outside"); File victim = put(outside, "important", "keep");
        link(new File(root, "own/1/link").toPath(), outside.toPath());
        ToolkitFileComponentRemover.remove(root, "own", null);
        assertTrue(victim.isFile()); assertFalse(new File(root, "own/1").exists());
    }

    @Test public void lockSymlinkIsRejectedBeforeOpeningIt() throws Exception {
        File root = root(); payload(root, "own", "1", true);
        File outside = temp.newFile("external-lock");
        link(new File(root, ".install.lock").toPath(), outside.toPath());
        code("COMPONENT_UNSAFE_PATH", () -> ToolkitFileComponentRemover.remove(root, "own", null));
        assertTrue(new File(root, "own/active").isFile());
    }

    @Test public void rootSymlinkIsRejectedBeforeDeletingAnyPayload() throws Exception {
        File real = temp.newFolder("real"); File victim = payload(real, "own", "1", true);
        File root = new File(temp.getRoot(), "components"); link(root.toPath(), real.toPath());
        code("COMPONENT_UNSAFE_PATH", () -> ToolkitFileComponentRemover.remove(root, "own", null));
        assertTrue(victim.isFile());
    }

    @Test public void failureAfterUnpublishingIsReportedRatherThanSuccessfulRemoval() throws Exception {
        File root = root(); File payload = payload(root, "own", "1", true);
        code("COMPONENT_REMOVE_FAILED", () -> ToolkitFileComponentRemover.remove(root, "own", () -> {
            throw new IllegalStateException("fixture reset failure");
        }));
        assertFalse(new File(root, "own/active").exists()); assertTrue(payload.isFile());
        assertEquals(1, ToolkitFileComponentRemover.remove(root, "own", null).getInt("removedCount"));
    }

    @Test public void separateProcessInstallLockPreventsRemoval() throws Exception { processLock(".install.lock", false, "COMPONENT_BUSY"); }
    @Test public void separateProcessRuntimeLeasePreventsRemoval() throws Exception { processLock(".runtime.lock", true, "COMPONENT_IN_USE"); }

    private void processLock(String name, boolean shared, String error) throws Exception {
        File root = root(); File payload = payload(root, "own", "1", true);
        File ready = temp.newFile("ready"); assertTrue(ready.delete());
        String java = new File(System.getProperty("java.home"), "bin/java" + (File.separatorChar == '\\' ? ".exe" : "")).getPath();
        String classpath = new File(LockOwner.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        Process process = new ProcessBuilder(java, "-cp", classpath, LockOwner.class.getName(),
                new File(root, name).getPath(), ready.getPath(), Boolean.toString(shared)).redirectErrorStream(true).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (!ready.exists() && process.isAlive() && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue("child process did not acquire lock", ready.exists());
            code(error, () -> ToolkitFileComponentRemover.remove(root, "own", null));
            assertTrue(payload.isFile()); assertTrue(new File(root, "own/active").isFile());
        } finally {
            process.getOutputStream().close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
        }
        assertEquals(1, ToolkitFileComponentRemover.remove(root, "own", null).getInt("removedCount"));
    }

    /** Separate JVM needs only the test class directory and the JDK, not Gradle's runtime classpath. */
    public static final class LockOwner {
        public static void main(String[] args) throws Exception {
            try (RandomAccessFile file = new RandomAccessFile(args[0], "rw");
                 FileLock lock = file.getChannel().lock(0L, Long.MAX_VALUE, Boolean.parseBoolean(args[2]))) {
                Files.write(new File(args[1]).toPath(), new byte[]{1});
                System.in.read();
            }
        }
    }
    private void link(Path link, Path target) throws Exception {
        try { Files.createSymbolicLink(link, target); }
        catch (IOException | UnsupportedOperationException unavailable) { Assume.assumeNoException(unavailable); }
    }
    private File archive(File root, String name, String id, String version) throws Exception {
        File file = new File(root, name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            zip.putNextEntry(new ZipEntry("component.json"));
            zip.write(("{\"schema\":1,\"id\":\"" + id + "\",\"version\":\"" + version
                    + "\",\"entry\":{\"class\":\"test.Component\"}}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }
}
