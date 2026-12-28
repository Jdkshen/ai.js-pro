package com.jdkshen.aijspro.network;

import com.jdkshen.aijspro.network.entity.VersionInfo;
import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import io.reactivex.Observable;
import static org.junit.Assert.*;

public class VersionSourceChecksTest {
    private VersionInfo release(int code, String url, String digest) {
        VersionInfo info = new VersionInfo();
        info.versionCode = code; info.versionName = "dev-" + code;
        info.downloadUrl = url; info.downloadDigest = digest;
        return info;
    }

    @Test public void brokenCustomSourceCannotSuppressPublicRelease() {
        VersionInfo result = VersionSourceChecks.combine(200, new String[]{"custom", "public"},
                Observable.error(new IOException("offline")),
                Observable.just(release(1621, "https://github.com/app.apk", "abc")))
                .blockingFirst();
        assertEquals(1621, result.versionCode);
        assertEquals("public", result.updateSource);
        assertEquals(1, result.sourceWarnings.size());
    }

    @Test public void bothSourcesStartBeforeEitherCompletesAndNewestWins() {
        CountDownLatch started = new CountDownLatch(2);
        Observable<VersionInfo> custom = Observable.fromCallable(() -> {
            started.countDown(); assertTrue(started.await(1, TimeUnit.SECONDS));
            return release(1620, "http://lan/old.apk", "old");
        });
        Observable<VersionInfo> online = Observable.fromCallable(() -> {
            started.countDown(); assertTrue(started.await(1, TimeUnit.SECONDS));
            return release(1621, "https://public/new.apk", "new");
        });
        assertEquals(1621, VersionSourceChecks.combine(1500, new String[]{"lan", "public"},
                custom, online).blockingFirst().versionCode);
    }

    @Test public void unreachablePublicSourceCannotBlockLocalReleaseIndefinitely() {
        VersionSourceChecks.combine(60, new String[]{"custom", "public"},
                Observable.just(release(1622, "http://lan/new.apk", "new")), Observable.never())
                .test().awaitDone(1, TimeUnit.SECONDS)
                .assertValue(value -> value.versionCode == 1622 && value.sourceWarnings.size() == 1)
                .assertComplete();
    }

    @Test public void equalReleasePrefersLanAndRetainsOnlyMatchingHashMirrors() {
        VersionInfo result = VersionSourceChecks.combine(500, new String[]{"lan", "public"},
                Observable.just(release(1621, "http://lan/app.apk", "sha256:ABCD")),
                Observable.just(release(1621, "https://public/app.apk", "abcd"))).blockingFirst();
        assertEquals(Arrays.asList("http://lan/app.apk", "https://public/app.apk"), result.downloadCandidates());
    }

    @Test public void equalCodeWithDifferentPayloadNeverBecomesDownloadFallback() {
        VersionInfo result = VersionSourceChecks.combine(500, new String[]{"lan", "public"},
                Observable.just(release(1621, "http://lan/private.apk", "private")),
                Observable.just(release(1621, "https://public/app.apk", "other"))).blockingFirst();
        assertEquals(Arrays.asList("http://lan/private.apk"), result.downloadCandidates());
    }

    @Test public void parallelChecksPreserveSizeAndOnlyFillItFromTheSameArtifact() {
        String hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        VersionInfo legacy = release(1876, "https://custom/app.apk", hash);
        VersionInfo direct = release(1876, "https://public/app.apk", "sha256:" + hash);
        direct.downloadSize = 111614289L;
        assertEquals(111614289L, VersionSourceChecks.combine(500, new String[]{"custom", "public"},
                Observable.just(legacy), Observable.just(direct)).blockingFirst().downloadSize);
        assertEquals(0L, legacy.downloadSize);
        legacy.downloadDigest = null;
        assertEquals(0L, VersionSourceChecks.combine(500, new String[]{"custom", "public"},
                Observable.just(legacy), Observable.just(direct)).blockingFirst().downloadSize);
        assertEquals(111614289L, VersionSourceChecks.combine(500, new String[]{"public", "custom"},
                Observable.just(direct), Observable.just(legacy)).blockingFirst().downloadSize);
    }

    @Test public void missingHashDoesNotAuthorizeCrossSourcePayloadSwitch() {
        VersionInfo result = VersionSourceChecks.combine(500, new String[]{"lan", "public"},
                Observable.just(release(1621, "http://lan/app.apk", null)),
                Observable.just(release(1621, "https://public/app.apk", null))).blockingFirst();
        assertEquals(1, result.downloadCandidates().size());
    }

    @Test public void twoFailuresReportBothCauses() {
        VersionSourceChecks.combine(100, new String[]{"lan", "public"},
                Observable.error(new IOException("LAN offline")),
                Observable.error(new IOException("public offline")))
                .test().awaitDone(1, TimeUnit.SECONDS)
                .assertError(error -> error instanceof IOException && error.getSuppressed().length == 2);
    }

    @Test public void nestedPublicChecksRetainActualSourceAndDiagnostics() {
        VersionInfo publicResult = release(1621, "https://direct/app.apk", "abc");
        publicResult.updateSource = "direct";
        publicResult.sourceWarnings.add("proxy unavailable");
        VersionInfo result = VersionSourceChecks.combine(100, new String[]{"lan", "public"},
                Observable.error(new IOException("offline")), Observable.just(publicResult)).blockingFirst();
        assertEquals("direct", result.updateSource);
        assertEquals(2, result.sourceWarnings.size());
    }
}
