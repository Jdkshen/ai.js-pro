package com.jdkshen.aijspro.packaging;

import android.content.Context;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.stardust.autojs.components.ComponentDownloader;
import com.stardust.autojs.components.ComponentInstaller;
import com.stardust.autojs.components.ComponentStore;

import org.junit.Test;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Opt in with -e componentCatalog http://127.0.0.1:18776/components.json via adb reverse.
 * First URL stalls mid-body; the mirror serves the real FFmpeg archive with Range support. */
public final class ComponentRouteDeviceTest {
    private static final String TAG = "ComponentRouteTest";
    private static final String ID = "ffmpeg";
    private static final long SIZE = 12475595L;
    private static final String SHA = "acc5ec554532ad6484dec3ccc4a06e88b5bc3a97a53d8d978af970dbb890667a";
    private static final String RELEASE = "https://github.com/Jdkshen/ai.js-pro/releases/download/"
            + "components/ffmpeg-component-1.0.0.zip";

    /** Opt in with -e githubComponents true. This installs only under the test cache. */
    @Test public void githubResumesInterruptedArchive() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("githubComponents")));
        boolean proxy = "true".equals(InstrumentationRegistry.getArguments().getString("componentProxy"));
        String url = proxy ? "https://gh-proxy.com/" + RELEASE : RELEASE;
        Context host = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File installed = ComponentStore.root(host.getFilesDir(), null);
        String before = ComponentStore.activeVersionOrNull(installed, ID);
        Path cache = host.getCacheDir().getCanonicalFile().toPath();
        Path root = Files.createTempDirectory(cache, "component-github-");
        try {
            assertFalse(root.startsWith(installed.getCanonicalFile().toPath()));
            Progress pause = new Progress(true);
            FutureTask<ComponentDownloader.Result> first = new FutureTask<>(() ->
                    ComponentDownloader.download(root.toFile(), ffmpeg(url), pause));
            Thread worker = new Thread(first, "component-pause-test");
            worker.start();
            ComponentDownloader.Result cancelled;
            try {
                cancelled = first.get(180, TimeUnit.SECONDS);
            } finally {
                worker.interrupt();
                worker.join();
            }
            Log.i(TAG, "github=" + url + " interruptedAt=" + pause.last
                    + " parallelWorkers=" + pause.workers + " error=" + cancelled.error);
            assertEquals(cancelled.message, "COMPONENT_CANCELLED", cancelled.error);
            assertNull(ComponentStore.activeVersionOrNull(root.toFile(), ID));
            assertEquals(0, pause.first);
            Progress resume = new Progress(false);
            ComponentDownloader.Result result = ComponentDownloader.download(root.toFile(), ffmpeg(url), resume);
            String details = result.summary() + " " + result.message + " " + result.warnings;
            assertTrue(details, result.ok && !result.fromCache && result.shaVerified);
            assertTrue(details, resume.first > 0 && resume.first < SIZE);
            assertEquals(details, SIZE - resume.first, result.bytes);
            assertEquals(SIZE, resume.last);
            int workers = Math.max(pause.workers, resume.workers);
            assertTrue("Expected concurrent Range workers, got " + workers, workers > 1);
            assertEquals("1.0.0", ComponentStore.activeVersionOrNull(root.toFile(), ID));
            assertTrue(result.dir.getCanonicalFile().toPath().startsWith(root));
            assertEquals(SHA, new String(Files.readAllBytes(result.dir.toPath().resolve(
                    ComponentInstaller.ARCHIVE_SHA_MARKER)), StandardCharsets.UTF_8).trim());
            File part = ComponentDownloader.partialFile(root.toFile(), ID, "1.0.0");
            assertFalse(part.exists());
            assertFalse(new File(part.getPath() + ".ranges").exists());
            assertFalse(new File(part.getPath() + ".identity").exists());
            Log.i(TAG, "github verified SHA-256=" + SHA + " bytes=" + SIZE + " resumedBytes=" + resume.first
                    + " downloadedAfterResume=" + result.bytes + " parallelWorkers=" + workers
                    + " resumeMs=" + result.elapsedMs);
        } finally {
            cleanup(cache, root, before, installed);
        }
    }

    private static ComponentDownloader.Request ffmpeg(String url) {
        return ComponentDownloader.Request.of(ID, "1.0.0", url, SHA, SIZE).versionCode(1)
                .deviceAbi("arm64-v8a").appVersionCode(com.jdkshen.aijspro.BuildConfig.VERSION_CODE)
                .connectTimeoutMs(5000).readTimeoutMs(15000).maxAttempts(1);
    }

    private static final class Progress implements ComponentDownloader.ProgressListener {
        final boolean pause;
        long first = -1;
        long last;
        int workers;

        Progress(boolean pause) { this.pause = pause; }

        @Override public void onProgress(long bytesRead, long totalBytes) {
            if (first < 0) first = bytesRead;
            last = bytesRead;
            if (workers < 2 && last > first) {
                int count = 0;
                for (Thread thread : Thread.getAllStackTraces().keySet()) {
                    if (thread.getName().startsWith("aijs-range-") && thread.isAlive()) count++;
                }
                workers = Math.max(workers, count);
            }
            if (pause && bytesRead >= 3L * 1024 * 1024) Thread.currentThread().interrupt();
        }
    }

    @Test public void stalledPrimaryResumesOnVerifiedMirror() throws Exception {
        String catalog = InstrumentationRegistry.getArguments().getString("componentCatalog", "");
        assumeTrue(!catalog.isEmpty());
        URL url = new URL(catalog);
        assertEquals("http", url.getProtocol());
        assertEquals("127.0.0.1", url.getHost());
        assertNull(url.getUserInfo());
        Context host = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File installed = ComponentStore.root(host.getFilesDir(), null);
        String before = ComponentStore.activeVersionOrNull(installed, ID);
        Path cache = host.getCacheDir().getCanonicalFile().toPath();
        Path root = Files.createTempDirectory(cache, "component-route-");
        try {
            assertFalse(root.startsWith(installed.getCanonicalFile().toPath()));
            ComponentDownloader.Result result = ComponentDownloader.downloadFromCatalog(
                    root.toFile(), catalog, ID, "arm64-v8a", com.jdkshen.aijspro.BuildConfig.VERSION_CODE, null, false);
            String details = result.summary() + result.warnings;
            assertTrue(details, result.ok && !result.fromCache && result.shaVerified);
            assertEquals(details, catalog, result.selectedSource);
            assertTrue(details, result.warnings.toString().contains("附件镜像"));
            assertTrue(details, result.bytes > 0 && result.bytes < SIZE);
            assertEquals("1.0.0", ComponentStore.activeVersionOrNull(root.toFile(), ID));
            assertTrue(result.dir.getCanonicalFile().toPath().startsWith(root));
            Path marker = result.dir.toPath().resolve(ComponentInstaller.ARCHIVE_SHA_MARKER);
            assertEquals(SHA, new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim());
            Log.i(TAG, "verified=true mirrorBytes=" + result.bytes + " resumedBytes=" + (SIZE - result.bytes)
                    + " elapsedMs=" + result.elapsedMs);
        } finally {
            cleanup(cache, root, before, installed);
        }
    }

    private static void cleanup(Path cache, Path root, String before, File installed) throws Exception {
        assertEquals(cache, root.getParent());
        assertTrue(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS));
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                assertTrue(path.startsWith(root));
                Files.delete(path);
            }
        }
        assertFalse(Files.exists(root, LinkOption.NOFOLLOW_LINKS));
        assertEquals(before, ComponentStore.activeVersionOrNull(installed, ID));
        Log.i(TAG, "cleaned=true activeUnchanged=true");
    }
}
