package com.jdkshen.aijspro.ui.update;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.network.entity.VersionInfo;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Run with -e githubApk true. Uses the production updater but never hands off to the installer. */
public class GitHubApkResumeDeviceTest {
    private static final String TAG = "GitHubApkResume";
    private static final long MIB = 1024 * 1024;
    private static final long SIZE = 111614289L;

    @Test public void pauseAndResumeSignedRelease() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("githubApk")));
        VersionInfo info = new VersionInfo();
        info.downloadUrl = "https://github.com/Jdkshen/ai.js-pro/releases/download/dev-1876/AI-js-Pro-Flutter-dev-1876.apk";
        info.downloadDigest = "sha256:7d054c10c681737c40cacca225099ee831f2c46cb2630e29485f33b467c8c16a";
        info.downloadSize = SIZE;
        info.versionCode = 1876;
        assertTrue(UpdatePackageDownload.resumable(info));
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File cache = app.getCacheDir().getCanonicalFile();
        File run = new File(cache, "gh-apk-test-" + UUID.randomUUID());
        assertTrue(run.mkdir());
        Log.i(TAG, "private test directory=" + run);
        long began = SystemClock.elapsedRealtime();
        try {
            File part = UpdatePackageDownload.pending(run, info);
            Probe pause = new Probe(true);
            try {
                UpdatePackageDownload.download(app, run, info, pause);
                fail("Pause request did not stop the transfer");
            } catch (CancellationException expected) {
                assertEquals("intentional pause", expected.getMessage());
            }
            assertEquals(0, pause.first);
            assertTrue(part.isFile() || new File(part + ".ranges").isDirectory());
            assertFalse(new File(run, "AI-js-Pro-1876.apk").exists());
            Log.i(TAG, "paused at=" + pause.last + " prefix=" + part.length() + " workers=" + pause.workers);
            Probe resume = new Probe(false);
            File ready = UpdatePackageDownload.download(app, run, info, resume);
            assertTrue(resume.first > 0 && resume.first < SIZE);
            assertEquals(SIZE, resume.last);
            assertEquals(SIZE, ready.length());
            assertFalse(part.exists());
            assertFalse(new File(part + ".ranges").exists());
            int workers = Math.max(pause.workers, resume.workers);
            assertTrue("No concurrent range workers observed", workers > 1);
            Log.i(TAG, "package, version, SHA-256, signer verified. bytes=" + SIZE
                    + " resumedBytes=" + resume.first + " remaining=" + (SIZE - resume.first)
                    + " maxWorkers=" + workers + " elapsedMs=" + (SystemClock.elapsedRealtime() - began));
        } finally {
            assertEquals(run, run.getCanonicalFile());
            deleteTestFiles(run);
            Log.i(TAG, "cleaned=" + !run.exists());
        }
    }

    private static void deleteTestFiles(File file) throws Exception {
        assertFalse(Files.isSymbolicLink(file.toPath()));
        assertEquals(file, file.getCanonicalFile());
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            assertNotNull(children);
            for (File child : children) deleteTestFiles(child);
        }
        assertTrue("Failed cleaning " + file, file.delete());
    }

    private static final class Probe implements UpdatePackageDownload.Progress {
        final boolean pause;
        long first = -1;
        long last;
        int workers;
        int lastRoute;

        Probe(boolean pause) { this.pause = pause; }

        @Override public void report(int route, int routes, long bytes, long total) {
            assertEquals(SIZE, total);
            if (first == -1) first = bytes;
            if (workers < 2 && bytes > 0) {
                int count = 0;
                for (Thread t : Thread.getAllStackTraces().keySet()) {
                    if (t.isAlive() && t.getName().startsWith("aijs-range-")) count++;
                }
                workers = Math.max(workers, count);
            }
            if (route != lastRoute || last / (8 * MIB) != bytes / (8 * MIB)) {
                Log.i(TAG, "route=" + route + "/" + routes + " bytes=" + bytes + "/" + total);
            }
            last = bytes;
            lastRoute = route;
            if (pause && bytes >= 3 * MIB) throw new CancellationException("intentional pause");
        }
    }
}
