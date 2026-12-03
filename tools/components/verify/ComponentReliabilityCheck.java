import android.content.Context;
import com.stardust.autojs.components.*;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Pure JVM regression checks. Compile against the existing task-156 fake Android Context. */
public final class ComponentReliabilityCheck {
    private static int passed;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        passed++;
        System.out.println("PASS " + name);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].startsWith("child-")) { child(args); return; }
        File work = new File(args[0]);
        work.mkdirs();
        atomic(new File(work, "atomic"));
        crossProcess(new File(work, "cross"));
        gc(new File(work, "gc"), new File(args[1]));
        System.out.println("RELIABILITY_OK checks=" + passed);
    }

    private static void atomic(File root) throws Exception {
        root.mkdirs();
        final File marker = new File(root, "active");
        ComponentAtomicFiles.writeText(marker, "1.0.1");
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger bad = new AtomicInteger();
        Thread reader = new Thread(() -> {
            while (running.get()) {
                try {
                    String text = ComponentArchive.readText(marker);
                    if (!"1.0.1".equals(text) && !"1.0.2".equals(text)) bad.incrementAndGet();
                } catch (Exception error) {
                    // Windows can deny an open/attribute query while a replacement is in flight.
                    if (!System.getProperty("os.name", "").startsWith("Windows")) bad.incrementAndGet();
                }
            }
        });
        reader.start();
        try {
            for (int i = 0; i < 100; i++) {
                try { ComponentAtomicFiles.writeText(marker, i % 2 == 0 ? "1.0.2" : "1.0.1"); }
                catch (ComponentException sharingViolation) {
                    // Windows refuses replacement while the reader has the file open. The old
                    // marker must stay intact; Android/Linux completes the atomic rename instead.
                    if (!System.getProperty("os.name", "").startsWith("Windows")) throw sharingViolation;
                }
            }
        } finally { running.set(false); reader.join(5000); }
        check("atomic replacement never exposes partial reader contents", bad.get() == 0);
        File directory = new File(root, "blocked");
        directory.mkdirs();
        File previous = new File(directory, "previous");
        ComponentArchive.writeText(previous, "keep");
        boolean rejected = false;
        try { ComponentAtomicFiles.writeText(directory, "replace"); }
        catch (ComponentException expected) { rejected = true; }
        check("failed atomic replacement preserves previous target", rejected && previous.isFile());
    }

    private static Process childProcess(String mode, File root) throws Exception {
        return new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-cp", System.getProperty("java.class.path"), ComponentReliabilityCheck.class.getName(),
                mode, root.getAbsolutePath()).redirectErrorStream(true).start();
    }

    private static void crossProcess(File files) throws Exception {
        Context host = new Context(files);
        File root = ComponentRegistry.root(host);
        ComponentAutoProvisioner.reset();
        Process process = childProcess("child-status", root);
        try {
            BufferedReader lines = new BufferedReader(new InputStreamReader(process.getInputStream()));
            check("child published progress", "READY".equals(lines.readLine()));
            ComponentAutoProvisioner.Status progress = ComponentAutoProvisioner.status(host, "ocr");
            check("another process sees stage and progress", progress.isBusy() && progress.percent == 50
                    && "download".equals(progress.stage));
            AtomicInteger attempts = new AtomicInteger();
            ComponentAutoProvisioner.setAttemptOverride((context, id, catalog, version, listener) -> {
                attempts.incrementAndGet();
                return ComponentAutoProvisioner.Outcome.failure("DOWNLOAD_SHA_MISMATCH", "bad sha", "replace package");
            });
            ComponentAutoProvisioner.ensureAsync(host, "ocr", ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            check("live task is single flight across JVMs", attempts.get() == 0);
            process.getOutputStream().write('f'); process.getOutputStream().flush();
            check("child published permanent failure", "FAILED".equals(lines.readLine()));
            ComponentAutoProvisioner.Status failed = ComponentAutoProvisioner.status(host, "ocr");
            check("another process sees permanent failure details", "failed".equals(failed.state)
                    && "DOWNLOAD_SHA_MISMATCH".equals(failed.code) && !failed.retriable);
            process.getOutputStream().write('q'); process.getOutputStream().flush();
            check("child exited", process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0);
            ComponentAutoProvisioner.ensureAsync(host, "ocr", ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            check("automatic use respects persisted permanent failure", attempts.get() == 0);
            ComponentAutoProvisioner.ensureAsync(host, "ocr", ComponentAutoProvisioner.TRIGGER_UI_RETRY);
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end && (attempts.get() == 0
                    || ComponentAutoProvisioner.status(host, "ocr").isBusy())) Thread.sleep(10);
            check("explicit retry clears permanent failure gate", attempts.get() == 1);
            ComponentAutoProvisioner.onDeactivated(host, "ocr");
            check("deactivation clears persisted state", "idle".equals(ComponentAutoProvisioner.status(host, "ocr").state));
        } finally { process.destroyForcibly(); }

        Process stale = childProcess("child-status", root);
        try {
            BufferedReader lines = new BufferedReader(new InputStreamReader(stale.getInputStream()));
            check("stale producer started", "READY".equals(lines.readLine()));
            stale.destroyForcibly(); stale.waitFor(10, TimeUnit.SECONDS);
            ComponentAutoProvisioner.Status status = ComponentAutoProvisioner.status(host, "ocr");
            long end = System.currentTimeMillis() + 2000;
            while (status.isBusy() && System.currentTimeMillis() < end) {
                Thread.sleep(10);
                status = ComponentAutoProvisioner.status(host, "ocr");
            }
            check("dead producer cannot leave permanent downloading state", "idle".equals(status.state)
                    && "COMPONENT_AUTO_INTERRUPTED".equals(status.code));
        } finally { stale.destroyForcibly(); }
        ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root, "ocr");
        try {
            ComponentProvisionState.write(root, "ocr", new JSONObject().put("state", "ready")
                    .put("version", "1.0.1"), lease);
        } finally { lease.close(); }
        check("stale ready never survives a missing active marker",
                "idle".equals(ComponentAutoProvisioner.status(host, "ocr").state)
                        && !ComponentAutoProvisioner.status(host, "ocr").installed);
        ComponentAutoProvisioner.setAttemptOverride(null);
        ComponentAutoProvisioner.reset();
    }

    private static void gc(File root, File zip) throws Exception {
        ComponentInstaller.install(root, zip, "ocr", false, "arm64-v8a");
        File old = new File(ComponentStore.idDir(root, "ocr"), "0.0.1");
        old.mkdirs();
        ComponentArchive.writeText(new File(old, "payload"), "old");
        Process holder = childProcess("child-use", root);
        try {
            BufferedReader lines = new BufferedReader(new InputStreamReader(holder.getInputStream()));
            check("peer retained native lifetime lease", "READY".equals(lines.readLine()));
            ComponentGc.Result result = ComponentGc.run(root, () -> "nonempty maps", null);
            check("GC preserves directories used by another process", old.isDirectory() && result.deleted.isEmpty());
            holder.getOutputStream().write('q'); holder.getOutputStream().flush();
            check("use lease released with process", holder.waitFor(10, TimeUnit.SECONDS));
        } finally { holder.destroyForcibly(); }
        ComponentGc.Result result = ComponentGc.run(root, () -> "nonempty maps", null);
        check("GC can reclaim old version after peer exits", !old.exists() && !result.deleted.isEmpty());
        old.mkdirs();
        ComponentGc.Plan plan = ComponentGc.plan(root, () -> "", null);
        check("unavailable maps retain old versions", !plan.delete.contains(old));
    }

    private static void child(String[] args) throws Exception {
        File root = new File(args[1]);
        if ("child-use".equals(args[0])) {
            ComponentUseLease.retainForProcess(root);
            System.out.println("READY"); System.out.flush(); System.in.read(); return;
        }
        ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root, "ocr");
        if (lease == null) throw new AssertionError("child lease");
        try {
            JSONObject json = new JSONObject().put("id", "ocr").put("state", "downloading")
                    .put("stage", "download").put("progressBytes", 5).put("totalBytes", 10)
                    .put("catalogUrl", ComponentAutoProvisioner.catalogUrl()).put("updatedAt", System.currentTimeMillis());
            ComponentProvisionState.write(root, "ocr", json, lease);
            System.out.println("READY"); System.out.flush();
            if (System.in.read() == 'f') {
                json.put("state", "failed").put("stage", "").put("code", "DOWNLOAD_SHA_MISMATCH")
                        .put("error", "bad sha").put("hint", "replace package");
                ComponentProvisionState.write(root, "ocr", json, lease);
                System.out.println("FAILED"); System.out.flush(); System.in.read();
            }
        } finally { lease.close(); }
    }
}
