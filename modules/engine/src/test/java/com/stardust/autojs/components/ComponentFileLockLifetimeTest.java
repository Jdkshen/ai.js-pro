package com.stardust.autojs.components;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Independent JVMs test kernel locks, rather than trusting FileLock.isValid or local JVM tables. */
public class ComponentFileLockLifetimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private File root() throws Exception { return temporary.newFolder("components"); }

    @Test public void linuxControlReproducesDuplicateFdCloseDroppingAStillValidLock() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").toLowerCase().contains("linux"));
        File lockFile = new File(root(), "control.lock");
        try (RandomAccessFile first = new RandomAccessFile(lockFile,"rw"); FileLock original = first.getChannel().lock()) {
            assertFalse(externallyAvailable(lockFile));
            try (RandomAccessFile duplicate = new RandomAccessFile(lockFile,"rw")) {
                expectThrows(OverlappingFileLockException.class, () -> duplicate.getChannel().tryLock());
            }
            assertTrue("Java object remains valid after kernel lock loss", original.isValid());
            assertTrue("POSIX close of duplicate fd released the first fd's lock", externallyAvailable(lockFile));
            System.out.println("POSIX_CONTROL: duplicate_fd_close_released_lock=true java_lock_valid=true");
        }
    }

    @Test public void autoReentryAndBusyStatusNeverReleaseTheOriginalKernelLease() throws Exception {
        File root = root(); File lockFile = new File(root,"own/.auto.lock");
        try (ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root,"own")) {
            assertNotNull(lease); assertFalse(externallyAvailable(lockFile));
            assertNull(ComponentProvisionState.tryAcquire(root,"own"));
            assertTrue(ComponentProvisionState.isBusy(root,"own"));
            assertNull(ComponentProvisionState.tryAcquire(root.getCanonicalFile(),"own"));
            assertTrue(lease.isValid()); assertFalse(externallyAvailable(lockFile));
        }
        assertTrue(externallyAvailable(lockFile));
    }

    @Test public void autoLeaseCanBeReleasedByItsWorkerThread() throws Exception {
        File root = root();
        ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root,"own"); assertNotNull(lease);
        Thread worker = new Thread(lease::close); worker.start(); worker.join(3000);
        assertFalse(worker.isAlive()); assertFalse(ComponentProvisionState.isBusy(root,"own"));
        try (ComponentProvisionState.Lease next = ComponentProvisionState.tryAcquire(root,"own")) { assertNotNull(next); }
        assertTrue(externallyAvailable(new File(root,"own/.auto.lock")));
    }

    @Test public void rejectedConcurrentExclusiveGcNeverReleasesTheOriginalKernelLease() throws Exception {
        File root = root(); File lockFile = new File(root,".runtime.lock");
        try (ComponentUseLease.Lease original = ComponentUseLease.tryExclusiveForGc(root)) {
            assertNotNull(original); assertFalse(externallyAvailable(lockFile));
            assertNull(ComponentUseLease.tryExclusiveForGc(root.getCanonicalFile()));
            AtomicReference<ComponentUseLease.Lease> nested = new AtomicReference<>();
            Thread thread = new Thread(() -> nested.set(ComponentUseLease.tryExclusiveForGc(root)));
            thread.start(); thread.join(3000); assertFalse(thread.isAlive()); assertNull(nested.get());
            assertFalse(externallyAvailable(lockFile));
        }
        assertTrue(externallyAvailable(lockFile));
    }

    @Test public void loaderWaitsWithoutOpeningAnotherFdAndResumesAfterExclusiveClose() throws Exception {
        File root = root(); File lockFile = new File(root,".runtime.lock");
        AtomicReference<Throwable> failure = new AtomicReference<>(); CountDownLatch entered = new CountDownLatch(1);
        Thread loader = new Thread(() -> { entered.countDown(); try { ComponentUseLease.retainForProcess(root); } catch(Throwable error) { failure.set(error); } });
        try (ComponentUseLease.Lease original = ComponentUseLease.tryExclusiveForGc(root)) {
            assertNotNull(original); loader.start(); assertTrue(entered.await(3,TimeUnit.SECONDS));
            loader.join(100); assertTrue("loader should wait for GC/removal",loader.isAlive());
            assertFalse(externallyAvailable(lockFile));
        }
        loader.join(3000); assertFalse("closing exclusive lease must not deadlock",loader.isAlive()); assertNull(failure.get());
        assertNull(ComponentUseLease.tryExclusiveForGc(root));
        assertFalse("process lifetime shared lease now protects the loader",externallyAvailable(lockFile));
    }

    @Test public void sameThreadLoaderRejectsItsOwnExclusiveLeaseWithoutUnlockingIt() throws Exception {
        File root = root();
        try (ComponentUseLease.Lease original = ComponentUseLease.tryExclusiveForGc(root)) {
            assertNotNull(original);
            expectThrows(ComponentException.class, () -> ComponentUseLease.retainForProcess(root));
            assertFalse(externallyAvailable(new File(root,".runtime.lock")));
        }
    }

    @Test public void sameThreadInstallerReentryNeverClosesAnExtraFd() throws Exception {
        File root = root(); File lockFile = new File(root,".install.lock");
        ComponentInstaller.withInstallLock(root, () -> {
            assertNull(ComponentInstaller.acquireRemovalLock(root));
            expectThrows(ComponentException.class, () -> ComponentInstaller.withInstallLock(root, () -> null));
            try { assertFalse(externallyAvailable(lockFile)); } catch (Exception error) { throw new RuntimeException(error); }
            return null;
        });
        assertTrue(externallyAvailable(lockFile));
    }

    @Test public void busyRemovalNeverUnpublishesAnotherThreadsInstallLock() throws Exception {
        File root = root(); File lockFile = new File(root,".install.lock");
        CountDownLatch entered = new CountDownLatch(1); CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread installer = new Thread(() -> { try {
            ComponentInstaller.withInstallLock(root, () -> { entered.countDown(); try { release.await(); } catch(InterruptedException error) { throw new RuntimeException(error); } return null; });
        } catch(Throwable error) { failure.set(error); } });
        installer.start();
        try {
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            long start = System.nanoTime(); assertNull(ComponentInstaller.acquireRemovalLock(root));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);
            assertFalse(externallyAvailable(lockFile));
        } finally { release.countDown(); installer.join(3000); }
        assertNull(failure.get()); assertFalse(installer.isAlive()); assertTrue(externallyAvailable(lockFile));
    }

    @Test public void downloaderRemovalUsesTheSameGateAndCannotBeReentered() throws Exception {
        File root = root(); File lockFile = new File(root,".download.lock");
        try (ComponentInstaller.RemovalLock original = ComponentDownloader.acquireRemovalLock(root)) {
            assertNotNull(original); assertNull(ComponentDownloader.acquireRemovalLock(root));
            AtomicReference<ComponentInstaller.RemovalLock> nested = new AtomicReference<>();
            Thread thread = new Thread(() -> nested.set(ComponentDownloader.acquireRemovalLock(root)));
            thread.start(); thread.join(3000); assertFalse(thread.isAlive()); assertNull(nested.get());
            assertFalse(externallyAvailable(lockFile));
        }
        assertTrue(externallyAvailable(lockFile));
    }

    @Test public void ordinaryInstallerWaitsForRemovalAndThenResumes() throws Exception {
        File root = root(); CountDownLatch entered = new CountDownLatch(1); AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread installer = new Thread(() -> { try { ComponentInstaller.withInstallLock(root, () -> { entered.countDown(); return null; }); } catch(Throwable error) { failure.set(error); } });
        try (ComponentInstaller.RemovalLock removal = ComponentInstaller.acquireRemovalLock(root)) {
            assertNotNull(removal); installer.start(); assertFalse(entered.await(100,TimeUnit.MILLISECONDS));
            assertFalse(externallyAvailable(new File(root,".install.lock")));
        }
        installer.join(3000); assertFalse(installer.isAlive()); assertNull(failure.get()); assertEquals(0,entered.getCount());
    }

    private interface ThrowingAction { void run() throws Exception; }
    private static <T extends Throwable> T expectThrows(Class<T> type, ThrowingAction action) {
        try { action.run(); }
        catch (Throwable failure) {
            if (type.isInstance(failure)) return type.cast(failure);
            throw new AssertionError("Expected " + type.getName() + " but got " + failure, failure);
        }
        throw new AssertionError("Expected " + type.getName());
    }

    private boolean externallyAvailable(File file) throws Exception {
        String java = new File(System.getProperty("java.home"),"bin/java"+(File.separatorChar=='\\'?".exe":"")).getPath();
        String classpath = new File(LockProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        Process child = new ProcessBuilder(java,"-cp",classpath,LockProbe.class.getName(),file.getPath()).redirectErrorStream(true).start();
        try {
            assertTrue("lock probe child timed out",child.waitFor(8,TimeUnit.SECONDS));
            String output = new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
            assertEquals(output,0,child.exitValue());
            assertTrue(output,output.equals("AVAILABLE")||output.equals("BUSY"));
            return output.equals("AVAILABLE");
        } finally { if(child.isAlive()) child.destroyForcibly(); }
    }
    public static final class LockProbe {
        public static void main(String[] args) throws Exception {
            try (RandomAccessFile file = new RandomAccessFile(args[0],"rw"); FileLock lock = file.getChannel().tryLock()) {
                System.out.println(lock==null?"BUSY":"AVAILABLE");
            }
        }
    }
}
