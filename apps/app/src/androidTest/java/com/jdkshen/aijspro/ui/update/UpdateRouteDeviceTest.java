package com.jdkshen.aijspro.ui.update;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.network.GitHubUpdateProxy;
import com.jdkshen.aijspro.network.download.DownloadManager;
import com.jdkshen.aijspro.network.entity.VersionInfo;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.reactivex.Observable;
import io.reactivex.schedulers.Schedulers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Opt-in: serve a stalled response and a real, identically pinned APK. Never installs it. */
public class UpdateRouteDeviceTest {
    /** The first endpoint drops mid-range. Only the mirror may finish the signed package. */
    @Test public void interruptedRangesContinueOnSecondRoute() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String length = args.getString("apkBytes");
        assumeTrue(length != null);
        VersionInfo info = new VersionInfo();
        info.downloadUrl = args.getString("stallUrl");
        info.fallbackDownloadUrls.add(args.getString("realUrl"));
        info.downloadSize = Long.parseLong(length);
        info.downloadDigest = args.getString("sha256");
        info.versionCode = Integer.parseInt(args.getString("expectedCode"));
        assertTrue(UpdatePackageDownload.resumable(info));
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File cache = app.getCacheDir().getCanonicalFile();
        File run = new File(cache, "range-route-" + UUID.randomUUID());
        assertTrue(run.mkdir());
        try {
            long[] counts = {-1, -1};
            File complete = UpdatePackageDownload.download(app, run, info, (route, routes, bytes, total) -> {
                assertEquals(2, routes);
                assertEquals(info.downloadSize, total);
                if (route == 2 && counts[0] < 0) counts[0] = bytes;
                if (route == 2) counts[1] = bytes;
            });
            assertTrue(counts[0] > 0 && counts[0] < info.downloadSize);
            assertEquals(info.downloadSize, counts[1]);
            assertEquals(info.downloadSize, complete.length());
            File part = UpdatePackageDownload.pending(run, info);
            assertTrue(!part.exists() && !new File(part + ".ranges").exists());
            Log.i("UpdateRouteTest", "segmented=true verified=true resumedBytes=" + counts[0]
                    + " total=" + counts[1]);
        } finally {
            assertEquals(run, run.getCanonicalFile());
            try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(run.toPath())) {
                for (java.nio.file.Path file : paths.sorted(java.util.Comparator.reverseOrder())
                        .toArray(java.nio.file.Path[]::new)) {
                    assertTrue(file.startsWith(run.toPath()));
                    java.nio.file.Files.delete(file);
                }
            }
        }
    }

    @Test public void stalledFirstRouteSwitchesAndChecksSignedApk() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String stall = args.getString("stallUrl");
        String live = args.getString("realUrl");
        String sha = args.getString("sha256");
        String version = args.getString("expectedCode");
        assumeTrue(stall != null && live != null && sha != null && version != null);
        int code = Integer.parseInt(version);
        assertTrue(code > 0 && UpdatePackageVerifier.normalizeSha256(sha) != null);
        assertTrue(!stall.equals(live));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File cache = context.getCacheDir().getCanonicalFile();
        File run = new File(cache, "update-route-" + UUID.randomUUID());
        assertTrue(run.mkdir());
        File pending = new File(run, "main.part.apk");
        try {
            DownloadManager manager = DownloadManager.forUpdates();
            List<String> attempts = new ArrayList<>();
            long start = SystemClock.elapsedRealtime();
            File verified = GitHubUpdateProxy.downloadFromSources(Arrays.asList(stall, live), url -> {
                attempts.add(url);
                Log.i("UpdateRouteTest", "attempt=" + attempts.size() + " elapsedMs="
                        + (SystemClock.elapsedRealtime() - start));
                return manager.download(url, pending.getPath(), url.equals(stall))
                        .ignoreElements()
                        .andThen(Observable.fromCallable(() -> UpdatePackageVerifier.verify(
                                context, pending, code, sha)).subscribeOn(Schedulers.io()));
            }).timeout(5, TimeUnit.MINUTES).blockingFirst();
            assertEquals(Arrays.asList(stall, live), attempts);
            assertEquals(pending, verified);
            assertTrue(verified.isFile() && verified.length() > 0);
            Log.i("UpdateRouteTest", "signature and digest verified, bytes=" + verified.length()
                    + " elapsedMs=" + (SystemClock.elapsedRealtime() - start));
        } finally {
            assertEquals(run, run.getCanonicalFile());
            assertEquals(pending, pending.getCanonicalFile());
            assertTrue(!pending.exists() || pending.delete());
            assertTrue(run.delete());
        }
    }
}
